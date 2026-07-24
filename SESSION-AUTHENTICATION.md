# Session & Cookie Authentication — Implementation Documentation

## 1. Overview

Authentication is built on an `httpOnly` cookie the browser attaches
automatically and JavaScript can never read. `gateway-service` is the
only service that knows about authentication — it mints the cookie,
validates it, and is the only service with a SecurityConfig. Every
downstream service (`transaction-service`, `budget-service` ,
`alert-service`, `insight-service`) trusts the `X-User-Id` and
`X-User-Type` headers `JwtAuthFilter` injects rather than validating a
token itself.

Because the cookie is attached automatically to every request to the
backend's domain, CSRF protection is a hard requirement, not an optional
hardening step — this document covers that alongside the cookie
mechanics themselves, since the two are inseparable in this design.

---

## 2. The Two Cookies

| Cookie       | Set by                                              | httpOnly | Purpose                                                                              |
|--------------|-----------------------------------------------------|----------|--------------------------------------------------------------------------------------|
| `fa_token`   | `AuthController.addAuthCookie`                      | Yes      | The JWT itself. Never readable by JS.                                                |
| `XSRF-TOKEN` | `CookieServerCsrfTokenRepository` (Spring Security) | No       | A random value the browser auto-attaches on every request, used for CSRF validation. |

Both cookies are configured identically for cross-origin use in
production:`Secure; SameSite=None; Path=/`

(`fa_token` additionally sets `HttpOnly`.) In local dev, `SameSite=Lax`
and `Secure=false` are used instead, since `localhost:5173` →
`localhost:8080` is same-site and doesn't need the cross-site relaxation.
This is driven by `app.cookie.secure`/`app.cookie.same-site`, read
identically by both `AuthController` and `SecurityConfig` so the two
cookies never drift out of sync with each other.

---

## 3. Login Flow

```
Client                          gateway-service (AuthController)
  |                                        |
  |-- POST /auth/login {email, password} ->|
  |                                        |-- validate credentials
  |                                        |-- jwtUtil.generate(...) -> JWT
  |                                        |-- addAuthCookie(): Set-Cookie fa_token
  |                                        |-- read CsrfToken from exchange attrs
  |                                        |     (CookieServerCsrfTokenRepository
  |                                        |      has already generated + saved
  |                                        |      it via csrfCookieWebFilter,
  |                                        |      so Set-Cookie: XSRF-TOKEN is
  |                                        |      also on this same response)
  |<-- 200 { userId, email, fullName, ---- |-- Why the CSRF Token lives in the
  |         userType, csrfToken }          |   response body - See Section 7 below.
  |                                        |
  |-- dispatch(login.fulfilled) ---------->|
  |     Redux: isAuthenticated=true,
  |     csrfToken stored in state
```

`/auth/login` is the one endpoint deliberately exempted from CSRF
protection (`loginExemptMatcher` in `SecurityConfig`) — there's no prior
session to have gotten a token from at this point.

---

## 4. Session Check Flow (Refresh Persistence)

This is what replaces `localStorage` persistence — instead of reading a
token back out of client storage, the frontend asks the backend "who am
I" fresh, using whatever cookie the browser already attached.

```
Client (App.tsx, on mount)         gateway-service (AuthController)
  |                                        |
  |-- GET /auth/session ------------------>|  (fa_token cookie auto-attached
  |                                        |   by browser — no JS involved,
  |                                        |   GET requests aren't CSRF-checked)
  |                                        |-- read fa_token cookie directly
  |                                        |  
  |                                        |    
  |                                        |-- jwtUtil.validate(token)
  |<-- 200 SessionResponse ----------------|   (or 401 if missing/invalid)
  |     (includes fresh csrfToken)         |
  |-- dispatch(checkSession.fulfilled) --->|
  |     Redux repopulated, sessionChecked=true
```

**Why `/auth/session` reads the cookie directly instead of trusting
`JwtAuthFilter`'s injected headers:** `JwtAuthFilter` is a Spring Cloud
Gateway `GlobalFilter` — it only runs for requests matched to a
configured *route* (i.e., something being proxied to another service).
`/auth/session`, `/auth/login`, and `/auth/logout` are handled **locally**
by `AuthController`, inside `gateway-service` itself — they never enter
Gateway's routing filter chain at all, so `X-User-Id` is never injected
for them.

`ProtectedRoute.tsx` blocks rendering (`return null`) until
`sessionChecked` is true, avoiding a premature redirect to `/login`
before this check has actually resolved.

---

## 5. Authenticated Request Flow (e.g., adding a transaction)

```
Client                    gateway-service              transaction-service
  |                              |                               |
  |-- POST /api/transactions --->|                               |
  |   Cookie: fa_token=...,      |-- JwtAuthFilter:              |
  |   XSRF-TOKEN=...             |     validate fa_token         |
  |   X-XSRF-TOKEN: <from Redux> |     inject X-User-Id,         |
  |                              |     X-User-Type headers       |
  |                              |-- CSRF filter:                |
  |                              |     compare XSRF-TOKEN cookie |
  |                              |     vs X-XSRF-TOKEN header    |
  |                              |-- route to transaction-service|
  |                              |------------------------------>|
  |                              |                    trusts X-User-Id
  |                              |                    (no JWT parsing here)
  |<-------------------------- 201 Created ----------------------|
```

---

## 6. Logout Flow

```
Client (explicit "Log out" click)   gateway-service
  |                                        |
  |-- POST /auth/logout ------------------>|
  |   (Cookie + X-XSRF-TOKEN attached,     |-- CSRF validated
  |    same as any other mutating call)    |-- clearAuthCookie():
  |                                        |     Set-Cookie: fa_token=; Max-Age=0
  |<-- 204 No Content -------------------- |
  |                                        |
  |-- dispatch(logout.fulfilled) --------->|
  |     Redux cleared, redirect to /login  |
```

**A `401` from any *other* request does NOT trigger this flow.**
`axiosClient`'s response interceptor dispatches a separate,
**local-only** action (`clearAuthState`) on `401` — it never calls the
real `/auth/logout` endpoint.

This distinction matters: a `401` means the session is *already* invalid
server-side (expired token, never logged in, etc.) — there's nothing left
to log out of, and firing a real `POST /auth/logout` in that situation
was a genuine bug found in production: with no valid `fa_token`/`csrfToken`
to send, that auto-triggered logout call itself failed, surfacing as a
confusing cascading error on top of the original `401` (most visibly for
a first-time visitor whose very first `GET /auth/session` 401s, which
used to auto-fire a doomed logout call before this fix).

---
## 7. Why the CSRF Token Lives in the Response Body, Not Just the Cookie

**The naive double-submit-cookie pattern** — read `XSRF-TOKEN` from
`document.cookie` in JavaScript, echo it back as an `X-XSRF-TOKEN`
header — is what most CSRF tutorials describe, and it's what this
project's first implementation did. **It is fundamentally broken for
this architecture**, because the frontend (`financial-advisor-aipowered.
vercel.app`) and backend (`*.cloudfront.net`) are on
unrelated registrable domains. `document.cookie` can only ever see
cookies belonging to the page's own origin — a cookie set by a different
domain is invisible to page JavaScript regardless of `SameSite`,
`Secure`, or any other attribute. This is a same-origin browser rule, not
a CSRF-specific setting, and no amount of cookie configuration fixes it.

This was masked in local development, where `localhost:5173` and
`localhost:8080` share a hostname and are therefore same-site — the
naive approach worked there by accident, which is why the bug shipped to
production undetected.

**The fix:** the CSRF token is generated and validated exactly the same
way (still backed by the `XSRF-TOKEN` cookie server-side, still a real
double-submit comparison) — but the frontend gets its copy of the token
value from the **JSON response body** of `/auth/login` and
`/auth/session`, not by reading the cookie itself. The `XSRF-TOKEN`
cookie still exists and is still what the browser auto-attaches on every
request (cookie *attachment* to a request doesn't require JS to read it
— only *echoing* it into a custom header does) — the backend compares
the cookie's value against the `X-XSRF-TOKEN` header on every mutating
request exactly as before, it's just that the frontend now sources the
header value from Redux state instead of `document.cookie`.

This is now the permanent
design, not a workaround to eventually revert: it's strictly more
portable than the cookie-read approach, since it works identically
whether the two origins are related or not.

---
## 8. CSRF Configuration Details Worth Knowing

Two Spring Security 7.0.5-specific behaviors, both discovered by direct
investigation rather than documentation, since neither is obvious:

**`XorServerCsrfTokenRequestAttributeHandler` (the framework default
since Security 6.0) is incompatible with a plain cookie-echo pattern.**
It masks the token for BREACH-attack protection, meaning the raw cookie
value and what the header comparison expects are no longer the same raw
string. This project explicitly opts back into the older, unmasked
handler:

```
.csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler())
```

**The reactive `Mono<CsrfToken>` is never subscribed to on its own,**
which means `CookieServerCsrfTokenRepository` never actually writes the
`Set-Cookie: XSRF-TOKEN` header unless something forces that
subscription. A dedicated `WebFilter` does this on every response.

Without this filter, the `XSRF-TOKEN` cookie simply never gets set at
all — no error, just silently absent, which was the first symptom
investigated in this whole migration.

**`Secure`/`SameSite` on the `XSRF-TOKEN` cookie** are applied via
`CookieServerCsrfTokenRepository.setCookieCustomizer(...)`, using the
same `app.cookie.secure`/`app.cookie.same-site` properties `fa_token`
reads, so the two cookies can never drift out of sync.

---

## 9. Known Limitation — Third-Party Cookie Blocking

Because the frontend and backend are on unrelated domains
(`vercel.app`, `cloudfront.net`), `fa_token` and `XSRF-TOKEN` are both
**third-party cookies** from the browser's perspective, even with
`SameSite=None; Secure` correctly set. As of this project's current
state, that's necessary but no longer sufficient in every browser
context:

| Context                                                       | Behavior                                                                                                                             |
|---------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------|
| Regular Chrome, Edge                                          | Works — third-party cookies are not blocked by default in standard browsing mode (Google reversed its full deprecation plan in 2024) |
| Chrome/Edge **Incognito**                                     | **Broken** — third-party cookies blocked by default, always has been, regardless of the 2024 policy reversal for regular mode        |
| Safari, Firefox                                               | **Broken** — both block third-party cookies by default in all modes                                                                  |
| Any browser with "Block third-party cookies" manually enabled | **Broken**                                                                                                                           |

The failure mode when this happens: `fa_token` itself never gets
attached to any request (not a CSRF-specific failure — the cookie is
withheld entirely), so every authenticated call returns `401`, including
the initial `/auth/session` check on page load.

**The durable fix** — not yet implemented — is putting the frontend and
backend under a shared registrable domain (e.g., `app.example.com` /
`api.example.com`), which makes both cookies genuinely first-party and
resolves this uniformly across every browser and mode. This requires
purchasing/configuring a custom domain with DNS records pointed at both
Vercel and CloudFront, plus certificate coverage for both subdomains —
scoped as a deliberate follow-up rather than done as part of this
migration, since the primary demo path (in
regular Chrome) is unaffected.

---
