# AI-Powered Financial Advisor

A personal finance platform built to demonstrate production-grade backend
engineering, not just to be a finished app. Six independently deployable
Spring Boot microservices and a React frontend communicate through a
JWT-authenticated API gateway and an event-driven backbone of AWS SQS/SNS
queues.

Claude AI handles real-time transaction categorization and spending
insight, tips & anomalies generation; Plaid Sandbox provides live bank-account sync;
budget goals are tracked against spend in real time, with threshold
alerts delivered over email/SMS via SNS/SES. The entire system runs
on AWS ECS Fargate, fully defined as CloudFormation
infrastructure-as-code, with authentication built on `httpOnly` cookies
and CSRF protection.

This project exists to show how those pieces actually get built and
debugged under real conditions — including genuine production incidents,
their root causes, and the fixes. Every major
design choice is documented with its real tradeoffs, not just the
decision itself.

[**Live Demo**](#try-it-live) | [Architecture](./ARCHITECTURE.md) |
[Design Decisions](./ARCHITECTURE-DECISIONS.md) |
[Cloud Infrastructure](./CLOUD-INFRASTRUCTURE.md) |
[Auth Deep-Dive](./SESSION-AUTHENTICATION.md)

---

## What it does

Add a transaction — manually, via CSV import, or from a live bank feed
(Plaid Sandbox) — and watch it flow through the system in real time:

```
Transaction added
  → appears instantly with a "Categorizing..." spinner
  → Claude AI categorizes it
  → a WebSocket push flips the badge to its real category, live, no refresh
  → AI Insight page updates to reflect new AI-generated spending insights, tips and anomolies
  → Budget progress updates for each "Budget per Category" goal that was set
  → if the transaction pushes a category past its warning or limit threshold, 
    an alert fires and fans out to email/SMS in real-time
  
```
No client-side polling anywhere in that chain. Every step is event-driven.

---
## Tech stack

|                       | Core Stack                                                                                                                                              |
|-----------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|
| Backend               | Java 21 · Six Spring Boot 4.x microservices (WebFlux or MVC) · Spring Cloud Gateway · Reactive WebSocket (Spring WebFlux)                               |
| Frontend              | React 19 · TypeScript · Redux Toolkit · Axios · Recharts · Vite 8 · Vercel                                                                              |
| Data                  | PostgreSQL, Redis, R2DBC, JPA/Hibernate, Flyway 11.x                                                                                                    |
| Messaging             | AWS SQS FIFO, SNS                                                                                                                                       |
| External Integrations | Plaid Sandbox API (bank data), Anthropic Claude AI API, AWS SES via SNS (production email)                                                              |
| Auth                  | JJWT, Spring Security                                                                                                                                   |
| AWS Infrastructure    | ECS Fargate, CloudFormation for IaC, RDS PostgreSQL, ElastiCache Redis, SQS FIFO, SNS, ECR, CloudFront, ALB, SSM Parameter Store, CloudWatch, Cloud Map |
| CI/CD                 | GitHub Actions with reusable workflow_call pattern; two-repo model (public app repo + private deploy repo)                                              |
| Build                 | Gradle; multi-stage Dockerfiles (eclipse-temurin:21-jdk-alpine build, eclipse-temurin:21-jre-alpine runtime)                                            |
| Local Dev             | LocalStack (SQS/SNS), Mailhog (email), Docker Compose                                                                                                   |

---

## Architecture at a glance

<img src="./diagrams/01-system-architecture.svg" alt="System architecture diagram" style="height: 100%;width: 100%">


Six built services, one gateway, an event-driven backbone connecting them:

| Service                            | Stack                         | Responsibility                                                                                                                                            |
|------------------------------------|-------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------|
| `gateway-service`                  | WebFlux, R2DBC                | Auth, routing, CORS, rate limiting, CSRF                                                                                                                  |
| `transaction-service`              | WebFlux, R2DBC                | Transaction CRUD, CSV import, Plaid sync, live WebSocket updates                                                                                          |
| `categorization-service`           | MVC, AWS SDK v2               | AI categorization via Claude, SQS-driven                                                                                                                  |
| `budget-service`                   | MVC, JPA                      | Budget goals, spend aggregation, threshold detection                                                                                                      |
| `alert-service`                    | MVC, JPA                      | Alert dedup, SNS fan-out to email/SMS                                                                                                                     |
| `insight-service` *(private repo)* | WebFlux                       | AI-generated real-time spending insights, Redis-cached                                                                                                    |
| `report-service`                   | **Designed, not implemented** | Monthly AI-enriched PDF reports, Spring Batch + Lambda + SES — see [`ARCHITECTURE.md` §12](./ARCHITECTURE.md#12-report-service--designed-not-implemented) |

Full breakdown — data flow, database schema, event topology, deployment
topology — in [`ARCHITECTURE.md`](./ARCHITECTURE.md) and the diagrams in
[`/diagrams`](./diagrams).

---

## Engineering highlights

Some of the important design decisions, each with its real tradeoffs and alternatives considered:

1. WebFlux vs. MVC — chosen per service, not uniformly   [§1](./ARCHITECTURE-DECISIONS.md#1-webflux-vs-mvc--chosen-per-service-not-uniformly)
2. R2DBC vs. JPA — follows directly from the WebFlux/MVC split  [§2](./ARCHITECTURE-DECISIONS.md#2-r2dbc-vs-jpa--follows-directly-from-the-webfluxmvc-split)
3. SQS vs. Internal HTTP API Calls — a consistent rule, not case-by-case guessing  [§3](./ARCHITECTURE-DECISIONS.md#3-sqs-vs-internal-http-api-calls--a-consistent-rule-not-case-by-case-guessing)
4. SNS vs. plain SQS — for `alert-service`'s downstream delivery specifically  [§4](./ARCHITECTURE-DECISIONS.md#4-sns-vs-plain-sqs--for-alert-services-downstream-delivery-specifically)
5. Service-owned tables, enforced even when it's inconvenient  [§5](./ARCHITECTURE-DECISIONS.md#5-service-owned-tables-enforced-even-when-its-inconvenient)
6. `spend_summary` and `spend_events` — Pre-Aggregated Local State over Cross-Service Queries and HTTP Calls  [§6](./ARCHITECTURE-DECISIONS.md#6-spend_summary-and-spend_events--pre-aggregated-local-state-over-cross-service-queries-and-http-calls)
7. DLQ Strategy and Recovery Design — Tailored Per Queue, Not Uniform  [§7](./ARCHITECTURE-DECISIONS.md#7-dlq-strategy-and-recovery-design--tailored-per-queue-not-uniform)
8. Idempotency — closing the gap at the front door, not just inside the pipeline  [§8](./ARCHITECTURE-DECISIONS.md#8-idempotency--closing-the-gap-at-the-front-door-not-just-inside-the-pipeline)
9. Source-Aware Batching in `categorization-service`  [§9](./ARCHITECTURE-DECISIONS.md#9-source-aware-batching-in-categorization-service)
10. Lazy vs. eager cache invalidation (`insight-service`)  [§10](./ARCHITECTURE-DECISIONS.md#10-lazy-vs-eager-cache-invalidation-insight-service)
11. WebSocket for live category updates, not client-side polling  [§11](./ARCHITECTURE-DECISIONS.md#11-websocket-for-live-category-updates-not-client-side-polling)
12. Plaid connection lifecycle — pause/resume, repair, and initial connection are three distinct operations  [§12](./ARCHITECTURE-DECISIONS.md#12-plaid-connection-lifecycle--pauseresume-repair-and-initial-connection-are-three-distinct-operations)
13. Use of `CompletableFuture`  [§13](./ARCHITECTURE-DECISIONS.md#13-use-of-completablefuture)
14. Optimistic locking on `transactions` — fetch-then-save() over a manually-versioned raw query [§14](./ARCHITECTURE-DECISIONS.md#14-optimistic-locking-on-transactions--fetch-then-save-over-a-manually-versioned-raw-query)
15. `alert-service` consumer concurrency — parallel across groups, serial within them [§15](./ARCHITECTURE-DECISIONS.md#15-alert-service-consumer-concurrency--parallel-across-groups-serial-within-them)
16. SNS message attribute type `String.Array` for multi-channel fan-out  [§16](./ARCHITECTURE-DECISIONS.md#16-sns-message-attribute-type-stringarray-for-multi-channel-fan-out)
17. Gateway-centralized authentication & authorization, not per-service checks  [§17](./ARCHITECTURE-DECISIONS.md#17-gateway-centralized-authentication--authorization-not-per-service-checks)
18. `httpOnly` Cookie Authentication over `localStorage` + Bearer Header  [§18](./ARCHITECTURE-DECISIONS.md#18-httponly-cookie-authentication-over-localstorage--bearer-header)

---

## Real incidents, not just decisions

Few of the incidents worth noting that broke in
production or mid-development in ways nobody planned for, and the
debugging that tracked down why:


- **A budget total that doubled on every retry.** SQS delivers at-least-once —
a message can be redelivered if the consumer crashes before deleting it, if
the visibility timeout expires mid-processing, or if a failed message is
manually replayed from the DLQ. In all three cases, the same transaction
amount was being added to `spend_summary` twice. The fix wasn't retry
suppression; it was introducing `spend_events` as an idempotency ledger keyed
by `transactionId`, so a redelivered message is a no-op rather than a
double-count. A side effect of the fix: `spend_events` also made exact spend
reversal on transaction delete possible without any cross-service query.
→ [`ARCHITECTURE-DECISIONS.md` §6](./ARCHITECTURE-DECISIONS.md#6-spend_summary-and-spend_events--pre-aggregated-local-state-over-cross-service-queries-and-http-calls)



- **Truncated batch responses, fixed at the root by `idx` correlation.** Claude's response can be truncated by `max_tokens`,
  and `categorization-service`'s production logs confirmed exactly that on real 9- and 10-item batches — the original formula budgeted roughly
  half the actual per-entry cost. Two fixes addressed two different problems: capping background batches at 30 closed a
  structural gap since an unbounded batch makes `max_tokens` impossible to size with real confidence, and a truncated
  80-item batch has a far larger blast radius than a truncated 10-item one. The real production fix, though, was switching
  the Claude correlation key from each transaction's UUID to a per-batch integer (`idx`) — UUIDs tokenize into many small pieces,
  an index costs almost nothing, and re-measuring in production afterward confirmed real per-entry
  cost dropped from ~40 tokens to a consistent ~15, cutting the actual driver of the original
  truncation by more than half. → [`ARCHITECTURE.md` §4.1.1](./ARCHITECTURE.md#411-a-real-incident-batch-responses-truncated-by-max_tokens-fixed-at-the-root-by-idx-correlation)


- **Lazy, not eager, cache invalidation.** `insight-service`'s AI-generated
summaries are cached and invalidated via a cheap "data changed at time
T" signal, checked only when someone actually opens the Insights page —
not the moment the underlying data changes, since nothing should call
Claude until someone's actually about to look at the result, no matter
how many writes happened first. An automated Plaid sync this morning,
another one tonight and a "manual add" in between — each just flips a cheap
timestamp and moves on, with zero coordination between them and zero
Claude calls. Only when someone actually opens the Insights page does
that accumulated change matter — one check, one regeneration, reflecting
everything since the last read, computed fresh against current state.
Full eager-vs-lazy and batching-vs-lazy tradeoffs in
[`ARCHITECTURE-DECISIONS.md` §10](./ARCHITECTURE-DECISIONS.md#10-lazy-vs-eager-cache-invalidation-insight-service).


- **Silent message loss, diagnosed with zero application code.** A
LocalStack SQS queue entered a state where sends succeeded and receives
returned empty. No error on either side — this is a fundamentally
different failure mode than a DLQ is designed to catch. Diagnosed
entirely with the AWS CLI before touching a single line of Java — which
is what proved it wasn't a consumer bug. Led directly to a
reconciliation endpoint capable of recomputing `spend_summary` and
`spend_events` aggregate from source-of-truth transaction data. This
became the data recovery mechanism for this service, independent of the
queue's state.
→ [`ARCHITECTURE.md` §3.3](./ARCHITECTURE.md#33-a-real-incident-silent-sqs-message-loss)


- **A CSRF token that worked locally and broke in production.** The
standard double-submit-cookie pattern assumes the frontend can read
its own CSRF cookie via `document.cookie`. That assumption silently
holds on `localhost` (accidentally same-site) and silently fails when
frontend and backend are on different registrable domains — which
Vercel and CloudFront are. Took systematic elimination across WAF,
CloudFront cache behaviors, and Spring Security filter ordering before
the root cause surfaced as a browser same-origin rule, not a config
issue. Fixed by delivering the CSRF token in the response body instead
of relying on a cookie read — strictly more portable, and now the
permanent design.
→ [`SESSION-AUTHENTICATION.md`](./SESSION-AUTHENTICATION.md)

---

## Path to production

This is deliberately scoped as a portfolio project, not a production
system serving real users — a few things worth naming explicitly as
what would come next:

- **Distributed tracing.** OpenTelemetry or X-Ray, correlating one
  transaction under a single trace ID across every async hop
  (`transaction-service` → `categorization-service` → `budget-service` →
  `alert-service`) instead of piecing the story together from four
  separate services' logs.

- **Automated DLQ replay.** A Lambda triggered by the CloudWatch alarms
  already watching DLQ depth — closing the manual-replay gap that
  currently requires a human to notice and act.

- **Schema-per-service with per-service database roles.** All services
  share one Postgres database today, with table ownership by convention
  and no cross-service queries. A schema and a dedicated role per service
  would turn that convention into an enforced `permission denied`
  boundary, and the move is mechanical since no cross-service joins or
  foreign keys exist.

- **DynamoDB for static lookup data.** Alert preferences and the
  category list are both simple per-user key-value data with no real
  relational structure; both are already isolated behind a clean
  migration seam (`useCategories()` on the frontend) for exactly this
  move.

- **Real Plaid, not Sandbox — and multi-institution linking.** This project's 
  sync already pulls from multiple accounts under one Item (Institution) 
  as Plaid's data model is Item-scoped (not account-scoped). What's actually
  capped is one linked Item per user (`plaid_items.user_id UNIQUE`) — a
  production version would need multiple Items per user, so someone
  could link a checking account at one bank *and* a credit card at
  another — real schema work, not a config flag.

- **Resilience4j.** Circuit breakers, a consistent timeout policy, and
  standardized fallback behavior applied uniformly across every
  inter-service call, replacing the current ad hoc, per-call-site
  handling.

- **A shared parent domain.** Putting the frontend and backend under
  `app.`/`api.` subdomains of one registered domain would make the auth
  cookies genuinely first-party — resolving the Safari/Firefox/Incognito
  gap below uniformly, instead of only working correctly in regular
  Chrome.

Full detail on each of these — including why they weren't built now —
is in [`ARCHITECTURE.md` §11](./ARCHITECTURE.md#11-known-limitations--explicit-roadmap-items).

---

## Try it live

Live Demo Link: https://financial-advisor-aipowered.vercel.app

Three seeded accounts, each demonstrating a different tier of access —
no signup needed:

| Account          | Tier           | What it shows                                                                                        |
|------------------|----------------|------------------------------------------------------------------------------------------------------|
| Read-only        | `VIEW_ONLY`    | Browse a fully-populated demo — transactions, budgets, alerts, AI insights — with zero mutation risk |
| Interactive demo | `DEMO_USER`    | Add transactions, import a CSV, create budget goals — rate-limited to bound AI request cost          |
| Full access      | `PREMIUM_USER` | Live Plaid Sandbox bank sync, full CRUD, real-time alerts via email/SMS                              |

> **Note:** Credentials for the read-only and interactive-demo accounts are in the
> live demo link / pinned repo description. Full-access is a personal
> account used for live demos and isn't publicly shared — kept out of
> source control deliberately.

---

## Local development

**Prerequisites:** Docker, Docker Compose, Java 21, Node 20+

```bash
git clone https://github.com/<your-username>/financial-advisor.git
cd financial-advisor
cp .env.example .env  
docker-compose up -d --build
```

This starts all five public services, Postgres, Redis, and LocalStack
(emulating SQS/SNS) on a shared Docker network. LocalStack's queues and
topics bootstrap automatically via `localstack/init/`.

```bash
cd financial-advisor-ui
npm install
npm run dev
```

Frontend runs at `http://localhost:5173`, proxying to the gateway at
`http://localhost:8080`.

**Required environment variables** (`.env`):

```bash
ANTHROPIC_API_KEY=       # required — transaction categorization + insights
# DB connection variables — required, see .env.example for exact names
JWT_SECRET=              # openssl rand -base64 64, local dev only
INTERNAL_SECRET=         # shared secret for service-to-service internal calls
PLAID_CLIENT_ID=         # optional — only needed to test bank-sync locally
PLAID_SECRET=            # optional — Plaid Sandbox secret

```

`insight-service` lives in a private companion repository (see
[Repository split](#repository-split) below) — the public repo runs
standalone without it; `GET /api/insights` will simply be unavailable.

---

## Repository split

This repo contains five of six services plus the frontend. One service —
`insight-service` — and all deployment/infrastructure code
(CloudFormation, CI/CD, production Docker Compose) live in a private
companion repository. This is a deliberate choice, not an oversight. See
[`ARCHITECTURE.md` §9](./ARCHITECTURE.md#9-repository--deployment-topology) for the full repository structure.

---

## Project structure

```
financial-advisor/
├── gateway-service/          # Auth, routing, rate limiting
├── transaction-service/      # Transaction CRUD, Plaid, WebSocket
├── categorization-service/   # AI categorization consumer
├── budget-service/           # Budget goals, spend aggregation
├── alert-service/            # Alert dedup, SNS fan-out
├── financial-advisor-ui/     # React frontend
├── diagrams/                 # Architecture/sequence/ER/deployment SVGs
├── docker-compose.yml        # Local dev stack
├── localstack/init/          # SQS/SNS bootstrap for local dev
├── ARCHITECTURE.md
├── ARCHITECTURE-DECISIONS.md
├── CLOUD-INFRASTRUCTURE.md
└── SESSION-AUTHENTICATION.md
```

---

## Documentation

| Doc                                                        | Covers                                                                                                                  |
|------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------|
| [`ARCHITECTURE.md`](./ARCHITECTURE.md)                     | System structure, event pipeline, data model, external integrations, known limitations                                  |
| [`ARCHITECTURE-DECISIONS.md`](./ARCHITECTURE-DECISIONS.md) | *Why*, not just what — WebFlux vs. MVC, SQS vs. HTTP, SNS vs. SQS, and fifteen more decisions with their real tradeoffs |
| [`CLOUD-INFRASTRUCTURE.md`](./CLOUD-INFRASTRUCTURE.md)     | AWS Cloud infrastructure, Deployment Topology, Network/Security Architecture, CI/CD                                     |
| [`SESSION-AUTHENTICATION.md`](./SESSION-AUTHENTICATION.md) | The full `httpOnly` cookie + CSRF, login, session check, authenticated request and logout flow                          |

---

## License

MIT
