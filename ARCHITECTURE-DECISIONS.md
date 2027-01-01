# Architecture & Design Decisions

This document explains *why* each major technology and pattern choice was
made. Companion to `ARCHITECTURE.md`, which covers
the system's structure; this covers the reasoning behind it.

---

## 1. WebFlux vs. MVC — chosen per service, not uniformly

| Service                | Stack     | Why                                                                                                                                                                                                                                                                                                                                                                                                                       |
|------------------------|-----------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| gateway-service        | WebFlux   | **Hard constraint:** Spring Cloud Gateway is WebFlux-native. Fits well anyway — a proxy is almost entirely I/O-bound, exactly what a small fixed thread pool handles well without a thread parked per in-flight request. Rate limiting reads/writes Redis on every request (`ReactiveRedisTemplate`), which stays non-blocking for the same reason, once already on WebFlux.                                              |
| transaction-service    | WebFlux   | **Hard constraint:** `CategoryUpdateWebSocketHandler`'s per-user push model (`Sinks.Many`, triggered by a *different* request's completion — categorization finishing, not this connection's own I/O) has no clean equivalent in MVC's thread-per-session WebSocket model. That's the actual driver. CSV/Plaid's `Flux` pipeline (with per-row `onErrorResume`) is a natural fit *given* the service is already reactive. |
| categorization-service | MVC       | A consume → batch-categorize via Claude → write-back loop, bounded by Claude's own pace either way — nothing here benefits from holding open thousands of concurrent requests, whether processing one message or a batch of 30. Reactive would only add complexity (wrapping the blocking Claude call) for no throughput gain.                                                                                            |
| budget-service         | MVC + JPA | Straightforward CRUD and aggregate math at a request rate JPA handles fine — no long-lived connection, no reactive-only dependency anywhere. MVC's simpler synchronous model was the default here, not a tradeoff against something reactive would have won.                                                                                                                                                              |
| alert-service          | MVC + JPA | Same reasoning as budget-service — SQS consume, DB write, SNS publish, in a straight line, at queue-poll pace. No long-lived connection, no reactive-only dependency.                                                                                                                                                                                                                                                     |
| insight-service        | WebFlux   | Not a hard constraint — a maintainability choice. Reuses gateway-service's reactive Redis pattern (`ReactiveRedisTemplate`) for one Redis idiom across the codebase. The `CompletableFuture` fan-out to three services only exists in reactive form *because* the service was already WebFlux — not a justification on its own. Reactive here is consistency, not necessity.                                              |

**The general rule applied:** WebFlux only where something *forces*
it — a WebFlux-native framework dependency (Spring Cloud Gateway's
routing) or a workload shape with no clean blocking equivalent (a
per-user WebSocket push triggered by another request's completion, not
this connection's own I/O). Everywhere a service's I/O pattern is a
straight line — consume, process, write, publish — MVC costs nothing,
since nothing in that shape benefits from non-blocking I/O in the first
place.

Three things that sound like reactive justifications but explicitly
aren't, on their own: a reactive-only client like `ReactiveRedisTemplate`
(synchronous Redis clients work fine in MVC — see insight-service, where
this was a consistency choice), concurrent orchestration of independent
calls (`CompletableFuture` handles that equally well in MVC), and
stream-style per-item processing with error isolation (a plain loop with
`try/catch` does the same thing — see transaction-service). All three
are natural *once* already reactive for a real reason — none is a
reason on its own.

MVC everywhere else, since reactive's complexity cost (mandatory
non-blocking discipline throughout the call stack,
`Schedulers.boundedElastic()` wrapping for any blocking dependency)
isn't repaid by a throughput benefit the workload doesn't need.


---

## 2. R2DBC vs. JPA — follows directly from the WebFlux/MVC split

| Service             | Data Layer          | Why                                                                                                                                                                                                                                                                                                                                                                                   |
|---------------------|---------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| gateway-service     | R2DBC               | WebFlux app — using a blocking JDBC-based JPA repository here would mean every user lookup during login or every `/internal/users/{id}` call blocks a reactor thread, defeating the entire purpose of running WebFlux in the first place.                                                                                                                                             |
| transaction-service | R2DBC               | Same reasoning — a WebFlux service with a blocking data layer is a contradiction; any blocking DB call inside a reactive pipeline stalls the shared event-loop thread pool for every other concurrent request being served at that moment.                                                                                                                                            |
| budget-service      | JPA                 | MVC app — JPA's blocking model matches MVC's thread-per-request model exactly, no mismatch to manage. JPA also has more mature tooling for this service's actual query shape: complex native SQL for aggregate math, and full `Pageable` support built in natively — R2DBC's native-`@Query`-plus-`Pageable` friction, encountered directly on the R2DBC services, is detailed below. |
| alert-service       | JPA                 | Same reasoning as budget-service.                                                                                                                                                                                                                                                                                                                                                     |
| insight-service     | Neither (stateless) | No database at all — Redis is the only persistence layer, used purely as a cache with a TTL, not a system of record. This was a deliberate design choice: `insight-service` should be rebuildable from zero with no data loss, since everything it produces is derived from other services' source-of-truth data.                                                                     |

**A concrete cost of the R2DBC choice, encountered directly:**
`Pageable.unpaged()` throws `UnsupportedOperationException` when a native
`@Query` template reads `#pageable.offset`/`#pageable.pageSize` off it —
worked around initially with `PageRequest.of(0, 10_000)`, later replaced
with a genuinely Pageable-free repository method once the workaround's
silent-truncation risk was recognized.

---

## 3. SQS vs. Internal HTTP API Calls — a consistent rule, not case-by-case guessing

**The rule:** HTTP when the caller cannot proceed to its next step without
this specific answer right now (either a "write" that must durably complete
before the next write is safe, or a "read" that's a hard input to the very
next computation). SQS when the producer's own work is complete once the
message is handed off, and what happens to that message next has no
bearing on the producer's own success or timing.

**Following the actual transaction-creation pipeline, in order:**

| Call                                                                               | Mechanism                 | Why                                                                                                                                                                                                                                                                        |
|------------------------------------------------------------------------------------|---------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `transaction-service` → `categorization-service` (transaction created)             | SQS                       | The user-facing `POST /api/transactions` should return the instant the row is saved as `PENDING` — waiting on an AI categorization call inline would make transaction creation as slow and as fragile as the Claude API call itself, for no reason the user benefits from. |
| `categorization-service` → `transaction-service` (`PUT /internal/category-update`) | HTTP, blocking            | The next step — publishing to `budget-events-queue` — must not fire until the category is durably persisted, or a race could publish a budget event referencing a category that was never actually saved.                                                                  |
| `categorization-service` → `budget-service` (budget event)                         | SQS                       | Categorization finishing doesn't need to wait for `budget-service` to finish updating its own, independently-owned aggregate — two services with two separate concerns and no reason to be synchronously coupled.                                                          |
| `budget-service` → `insight-service` (cache touch)                                 | SQS (standard, non-FIFO)  | The producer genuinely doesn't care whether or when the touch gets processed — a pure "FYI, don't trust stale data" signal with no return value the producer needs.                                                                                                        |
| `budget-service` → `alert-service` (budget breach)                                 | SQS → SNS (see Section 4) | Crossing a threshold shouldn't block `budget-service`'s write path on whether a notification actually sends.                                                                                                                                                               |

**Two calls that belong to separate flows, not this pipeline:**

| Call                                                                                                 | Mechanism                                                       | Why                                                                                                                                                                           |
|------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `insight-service` → `transaction-service`/ `budget-service`/ `gateway-service` (`GET /api/insights`) | HTTP (3 concurrent calls via `CompletableFuture`)               | Direct, hard inputs to the very next computation (the AI prompt) — there's no meaningful "next step" to defer to; the orchestration cannot proceed without this data in hand. |
| `transaction-service` → `budget-service` (`DELETE /internal/spend/{id}`)                             | HTTP, reactively chained (not blocking a thread, but sequenced) | A user deleting a transaction shouldn't see success until the budget total is actually reversed — otherwise the UI shows a stale progress bar for an unpredictable window.    |

---

## 4. SNS vs. plain SQS — for alert-service's downstream delivery specifically

Every other producer/consumer pair in this system uses plain,
point-to-point SQS. `budget-service` → `alert-service` → subscribers
uses SQS-then-SNS instead: `budget-service` delivers to `alert-service`
via a standard SQS hop (`budget-breach-queue`), but `alert-service`'s
own downstream delivery is a topic, `budget-alerts-topic`, with EMAIL
and SMS subscribers rather than a single point-to-point queue.

**Why this one hop is different:** every other queue in this system has
exactly one logical consumer type. A budget breach conceptually has
*multiple* consumer types — an email notification and an SMS notification
are two independent things that both need to happen off the same event,
and that set of channels is user-configurable and may grow (push
notifications, Slack, a future webhook feature). Point-to-point SQS would
force a choice between publishing the same event multiple times (once per
channel, with `alert-service` needing to know about every channel that
exists) or funneling all channel-branching logic into a single consumer's
own code. SNS's subscription filter policies push that branching
decision to the infrastructure layer instead: `alert-service` publishes
one event with a `notificationTypes` message attribute, and each
channel-specific SNS subscription decides independently whether it
matches. Adding a new channel later is a new SNS subscription, not a code
change to any service that already exists.

**The general principle, stated once:** reach for SNS-over-SQS
specifically when one event needs to reach multiple independent consumer
*types* (fan-out), not merely when multiple recipients need the same
kind of handling (which plain SQS with multiple consumer instances
already handles fine via competing-consumer semantics).

---

## 5. Service-owned tables, enforced even when it's inconvenient

This is one of the more widely-cited principles of proper microservice
design — often stated as "each service's data is private to that service"
— precisely because it's also one of the easiest to quietly violate under
deadline pressure.

All services share a single Postgres database, a deliberate
cost/operations tradeoff at this project's scale (one instance to run,
patch and pay for rather than several). Ownership is logical, not
physical: every table belongs to exactly one service, and each service
runs its own Flyway migrations against its own history table
(`flyway_schema_history_budget`, `_transaction`, `_alert`, `_gateway`), so
one service's migrations can never touch or block another's. Treating
table ownership as a hard rule is what preserves
the benefit: services that can be deployed, tested, and scaled
independently only stay independent if nothing outside a service reads or
writes its tables, since that hidden coupling is invisible in code review
the moment it's disguised as "just a join."

No service queries another service's tables directly, without exception,
even though sharing a database would make that technically trivial. The
clearest instance is `budget-service`'s `spend_summary`/`spend_events`
pair — maintained locally rather than computed via a cross-service query
or an HTTP call to `transaction-service` on every check, both of which
were prototyped and rejected. See §6 for the full reasoning.

The principle generalizes beyond that one write-heavy aggregate case,
though — `insight-service` is the other clear example, on the read side.
Building an AI-generated summary genuinely requires data that lives in
three other services' tables (transactions, budget goals, user profile).
`InsightDataAggregationService` calls each service's HTTP API
concurrently, even though it's a purely read-heavy aggregator with no
write path at all. It doesn't query the tables directly because the same
coupling risk applies regardless of direction — a column rename in
`transaction-service` would break `insight-service`'s query just as
silently as it would `budget-service`'s — so the rule holds without a
read/write carve-out. `insight-service` never touches another service's
tables directly; it only ever sees data another service has explicitly
chosen to expose through an endpoint.

**What the shared database costs:** the boundary is enforced by
convention and code review, not by Postgres. Services share one database
instance and one schema, so they also share a failure and resource domain
(one service's heavy query or an instance outage affects all of them),
and nothing at the database level stops a service from reading another's
table. No cross-service foreign keys or joins exist, so splitting a
service's tables onto its own database or schema later is mechanical. The
production step would be per-service schemas with per-service database
roles, which turn the convention into an enforced permission boundary.

---

## 6. `spend_summary` and `spend_events` — Pre-Aggregated Local State over Cross-Service Queries and HTTP Calls

`budget-service` maintains its own `spend_summary`
table (`user_id + category + month → total_spent`), updated via an atomic
Postgres `INSERT ... ON CONFLICT DO UPDATE` on every consumed event. The
upsert is atomic at the engine level — no read-then-write gap where
concurrent messages could race. Budget-check reads are always a single-row
primary-key lookup: O(1) regardless of transaction volume.

Both rejected alternatives share the same fundamental problem — they degrade
linearly with transaction volume:

- **Direct cross-service query** (`SELECT SUM(amount) FROM transactions ...`):
  technically possible since all services share the same Postgres database,
  but scans every transaction row for that user+category+month on every budget
  check, and couples `budget-service` to `transaction-service`'s table
  structure — a column rename or index change breaks `budget-service`
  silently, with no compile-time signal and no visible boundary violation in
  code review.

- **HTTP call to `transaction-service`**:
  avoids table-structure coupling but still runs the same `SUM` scan under
  the hood, adds a network hop, and introduces a runtime dependency — every
  budget check fails or slows whenever `transaction-service` is under load or
  briefly down.

Two independent justifications — architectural correctness (service-owned tables)
and read performance (pre-aggregated vs. on-demand scan) — converge on the same
answer.

**`spend_events`** is a secondary table keyed by `transactionId`, serving
two purposes: (1) idempotency — SQS delivers at-least-once, so before
touching `spend_summary`, `budget-service` checks whether this
`transactionId` was already processed; a redelivered message is a no-op
rather than a double-count; (2) exact reversal — when a transaction is
deleted, `budget-service` reads the stored `(userId, category, month,
amount)` from `spend_events` and subtracts exactly that amount from
`spend_summary`, with no cross-service query and no recomputation from
source data.

| Table           | Responsibility                                                               |
|-----------------|------------------------------------------------------------------------------|
| `spend_summary` | Pre-aggregated running total — O(1) reads, threshold comparisons             |
| `spend_events`  | Per-transaction ledger — idempotency on redelivery, exact reversal on delete |

---

## 7. DLQ Strategy and Recovery Design — Tailored Per Queue, Not Uniform

A uniform "replay from the DLQ" answer is wrong for at least one queue
in this system. The right recovery mechanism depends on what failed, what
persistent state (if any) exists to recover from, and whether the consumer
is idempotent. Each queue gets its own strategy:

Full breakdown per queue in `ARCHITECTURE.md` Section [§3.2](./ARCHITECTURE.md#32-sqs-queues-and-dlq-strategy)

* `categorization-queue.fifo` — partial self-healing via recovery job, partial manual replay scenario
* `budget-events-queue.fifo` — manual replay, idempotency makes it safe, reconciliation endpoint for manual recovery
* `budget-breach-queue.fifo` — manual replay, stronger idempotency guarantee
* `insight-touch-queue` —  self-healing — cache TTL self-corrects even if a touch signal is lost

Every FIFO queue has a matching `*-dlq.fifo`, `maxReceiveCount: 3`,
CloudWatch alarm on DLQ depth > 0 for 15 min → SNS → email.

The production addition common to all three: a Lambda triggered by
CloudWatch DLQ alarms would automate replay for `budget-events` and
`budget-breach`, and close partial manual replay scenario for `categorization`. Acceptable
at this project's scale; the correct next step at production scale with
real user SLAs.

---

## 8. Idempotency — closing the gap at the front door, not just inside the pipeline

Every async hop in this system is already protected against duplicate
*processing* — `spend_events` dedupes SQS redelivery, `alert-service`
dedupes before publishing, FIFO grouping prevents races within a group.
This section extends that same principle one layer further out, to the
write path itself: a client-generated `Idempotency-Key` on
`POST /api/transactions` means a double-click, a flaky-connection retry,
or a double-fired dispatch resolves to one row, not two — scoped
differently depending on what's actually calling the write path.

**Mechanism (Stripe-style):** a stable `Idempotency-Key` header,
generated fresh per logical attempt (a real user click), not per
network call. The server records `(userId, idempotencyKey) →
request_hash, status, cached response`, enforced by a **unique
constraint** on `(user_id, idempotency_key)` — concurrency safety comes
from the database itself, not application code. Two simultaneous
requests with the same key race to insert a `PENDING` row; one wins, the
other is told the request is already in progress. A retry with the same
key and body replays the cached response instead of reprocessing; the
same key with a *different* body is rejected outright. More details in
[`ARCHITECTURE.md` §3.5](./ARCHITECTURE.md#35-idempotency-at-the-write-path).


**Deliberately *not* applied uniformly — matched to what's actually
calling the write path:**

- **Manual "Add Transaction"** — full HTTP mechanism. A real client waiting
  on a response needs the cached-replay behavior so a retried request gets back the
  exact same result, not a second row.
- **CSV import** — same full mechanism, one key per **upload**, not per
  row — the upload is one logical unit, replayed as one result.
- **Plaid sync** — lightweight variant. Not an HTTP client waiting for a replayed
  response at all; the key is Plaid's own stable `transaction_id`,
  scoped per-Item — a simple claim-or-skip which avoids
  caching a response nothing will ever read back.
- **`DemoDataSeedingJob`** — none. Synthetic portfolio-demo data, not a real risk.

---

## 9. Source-Aware Batching in `categorization-service`

Without batching, every transaction — whether from a manual add, a CSV import, a Plaid
sync, or the weekly seeding job — would trigger its own independent Claude
API call. A 20-transaction CSV import meant 20 separate round-trips for
what's fundamentally one categorization task: same instructions, same
category list, repeated in full on every single call.

**The fix isn't uniform batching — it's batching policy keyed by
`TransactionSource`,** because the sources have genuinely different
constraints:

| Source                              | Batch behavior                                                                             | Why                                                                                                        |
|-------------------------------------|--------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| `MANUAL`, `CSV_IMPORT`              | Immediate, capped at 10 (SQS's own per-poll hard limit)                                    | Someone is watching a spinner                                                                              |
| `PLAID_SYNC`, `SEEDING`, `RECOVERY` | Accumulated across polls, flushed at a 30-item cap or after 3s idle, whichever comes first | Nobody is watching a background sync in real time — the goal is minimizing total Claude calls, not latency |
| `PLAID_SYNC_LIVE` (user-triggered)  | Routed through the same immediate path as `MANUAL`                                         | Distinct from scheduled `PLAID_SYNC` specifically because a user *is* watching this one                    |


**Two Claude call shapes exist, chosen by size, not by source.** Whatever
list of transactions lands in one processing call — from either path
above — is dispatched purely on how many items it contains:
- `categorizeSingle` : Plain text, one category word back
- `categorizeBatch` : JSON array in, JSON array out, `idx`-correlated (not the transaction's UUID)

More details about the `idx`-based correlation for the batch prompt,
max-tokens sizing, different failure modes and a real incident — "a
batch response cut short by its own token budget" — are in
[`ARCHITECTURE.md` §4.1](./ARCHITECTURE.md#41-categorization-categorization-service).

---

## 10. Lazy vs. eager cache invalidation (`insight-service`)

`insight-service`'s Redis cache is invalidated lazily — a cheap "data
changed at time T" marker written on every `spend_summary` mutation,
compared against the cache's own `generatedAt` **only when someone
actually reads it** — rather than eagerly regenerating the instant any
write occurs. A Plaid sync this morning, a second Plaid sync this
evening, and a CSV import in between each independently just flip a
timestamp — cheap, no Claude call, no coordination between them, no
awareness of one another. Only when the user opens the Insights page does
that accumulated change actually matter — one `getIfFresh` check, one
regeneration, reflecting everything that happened since the last read. Full sequence diagram in
[`./diagrams` §08](./diagrams/08-insight-cache-sequence.svg).

**The eager alternative fails for a concrete reason, not just in
principle.** Regenerating on every write would mean each of those three
independent events — two Plaid syncs and a CSV import — triggers its own
real Claude call the instant it lands, producing three intermediate
insight states that get silently overwritten by the next one before
anyone ever reads them. That's real, wasted Claude spend for output that
was never seen even once, and it scales with how often data changes, not
with how often anyone actually looks — a background sync running every
2 days would eagerly regenerate on a fixed schedule regardless of
whether the user opens the app once a week or never.

**This is also a different problem than categorization-service's batching
(Section 9), and batching can't substitute for it.** Batching collapses
*N simultaneous inputs* into one Claude call — it has nothing to offer a
manual "Add Transaction," submitted one at a time with no siblings to
group, and no way to merge writes that arrive hours apart with no shared
trigger. The problem here isn't call *volume*, it's call *timing*:
nothing should call Claude until someone is actually about to look at
the result, regardless of how many or how few writes preceded it.


Lazy invalidation on its own only decides *when* a regeneration is
needed, not *how many* happen if several requests hit that decision
simultaneously. A Redis lock (atomic SET-if-not-exists) coalesces this:
the first request to hit a miss claims the right to regenerate,
concurrent requests wait and reuse its result instead of generating
independently. Full mechanism in
[`ARCHITECTURE.md` §4.2.1](./ARCHITECTURE.md#421-cache-stampede-prevention--coalescing-concurrent-regenerations).

---

## 11. WebSocket for live category updates, not client-side polling

**Alternative considered:** the frontend polling `GET /api/transactions`
(or a dedicated status endpoint) on a fixed interval until a `PENDING`
transaction's category resolves.

**Why WebSocket instead:** categorization is asynchronous by design (see
§9) — the client has no way to know in advance how long a given
transaction will take to categorize, since that depends on Claude's own
response time and, for batched sources, on when a background buffer
happens to flush. Polling for an unknown, variable-length wait means
either polling too aggressively (wasted requests during the common case
where nothing's changed yet) or too conservatively (a visible delay
between the real event and the UI reflecting it). A push-based model
sidesteps the tradeoff entirely — the client is notified the instant the
category is actually ready, no matter how long that took, with zero
requests spent finding out nothing happened yet.

**A genuine implementation complexity, not a trivial wrapper:** the
gateway's injected `X-User-Id` header isn't automatically visible inside
a WebSocket session after the protocol upgrade — the handshake and
resulting session are a different object graph than the HTTP exchange it
was injected into. `WebSocketUserIdFilter` bridges this: it copies the
header into the WebFlux `WebSession`, which
`HandshakeWebSocketService.setSessionAttributePredicate` then carries
into the upgraded `WebSocketSession`.

**Per-user reactive sinks (`Sinks.Many`), not a shared broadcast
channel:** each live connection is held in a `ConcurrentHashMap` keyed
by `userId`. When `categorization-service`'s completion callback fires,
it pushes directly to that one user's sink — or silently no-ops if the
user has no live connection, rather than broadcasting to every connected
client and filtering client-side. This keeps the server from ever
sending one user's transaction data toward another user's socket, and
avoids the wasted bandwidth of a fan-out-then-filter design.

**Heartbeat and reconnect** are handled independently of the above —
periodic ping frames keep the connection alive through the ALB's idle
timeout, and the frontend uses a bounded reconnect strategy (fixed
delay, teardown-cancellation) so a genuine drop recovers without
amplifying into a retry storm. Full detail in
[`CLOUD-INFRASTRUCTURE.md` §7](./CLOUD-INFRASTRUCTURE.md#7-real-time-updates--websocket-architecture).

---

## 12. Plaid connection lifecycle — pause/resume, repair, and initial connection are three distinct operations

**The problem this replaced:** the original `disconnect()` hard-deleted
the `plaid_items` row, `sync_cursor` included. Plaid guarantees a unique
`item_id` per linking event, so every disconnect → reconnect cycle
started an entirely new, unrelated Item from zero — previously-imported
transactions reappeared as duplicates on every reconnect, since the new
Item had no relationship to the old cursor at all.

**The actual fix: stop treating "disconnect" as one operation.** Real
Plaid integrations distinguish genuinely different user intents;
`plaid_items.status` (`ACTIVE` / `PAUSED` / `NEEDS_REPAIR`) mirrors that
directly — full transition diagram in `./diagrams`.


**How this actually surfaces in the UI:** `ConnectBankButton` renders
one of four states, each mapped directly to `plaid_items.status`, with
no state requiring the user to know anything about Items or cursors:

| State          | Button shown                     | What clicking it does                                                                                                                                                     | Cost                                                                                                                             |
|----------------|----------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------|
| `NOT_LINKED`   | "Connect to Plaid (Sandbox)"     | Opens a real Plaid Link session — the only case that creates a new Item                                                                                                   | Expected, not a downside: a brand-new Item and a full initial historical pull, since nothing existed before to duplicate against |
| `ACTIVE`       | "Connected" badge + "Disconnect" | `status = PAUSED` — `access_token`/`sync_cursor` untouched, scheduled sync job simply skips it going forward. The only mutating action available on a healthy connection. | None — nothing lost; resuming later picks up from the exact same cursor                                                          |
| `PAUSED`       | "Reconnect to Plaid (Sandbox)"   | No Plaid Link at all — `status = ACTIVE`, then an immediate sync against that *same, untouched* cursor, one internal call                                                 | None — resumes from the same cursor, zero duplicate risk                                                                         |
| `NEEDS_REPAIR` | "Repair Plaid Connection"        | Opens Plaid Link in Update Mode — `link_token/create` called with the *existing* `access_token`, no re-exchange needed. Same Item, same cursor, throughout.               | None — this is the mechanism Plaid built specifically to avoid the fresh-relink cost                                             |


**Detecting "genuinely broken" without a separate monitoring system:**
Plaid's own sync errors already distinguish what matters —
`error_type: "ITEM_ERROR"` means the Item needs repair; everything else
(most concretely `TRANSACTIONS_SYNC_MUTATION_DURING_PAGINATION`, a
transient Sandbox pagination race) retries with backoff and defers to
the next scheduled sync if still unresolved. `NEEDS_REPAIR` is set only
from the `ITEM_ERROR` branch, so the repair prompt only ever surfaces
for a genuinely broken connection, not a Sandbox timing hiccup.

**There is deliberately no "start over"/force-a-fresh-relink option
anywhere in this product** — once an Item exists, every user-facing
action maps to Pause/Resume or Repair, never delete-and-relink. From a
user's perspective, walking away permanently is already Pause: click it
once, never click Reconnect again. A separate "start fresh" button would
only reintroduce the duplicate-data problem this redesign exists to
prevent, for no capability Pause doesn't already cover.

---

## 13. Use of `CompletableFuture`

`CompletableFuture` appears in exactly one deliberate place:
`InsightDataAggregationService.fetchAggregatedData`, which calls
`transaction-service`, `budget-service`, and `gateway-service`
concurrently and joins all three before building the AI prompt.

**Why `CompletableFuture.allOf(...).thenApply(...)` instead of the more
idiomatic-for-WebFlux `Mono.zip(...)`:** both approaches parallelize
correctly here — the deciding factor was explicitness.
```
CompletableFuture.allOf(futureA, futureB, futureC).thenApply(v -> new Result(futureA.join(), futureB.join(), futureC.join()));
```
states the "three independent things, wait for all three" intent
directly in the code shape, in a way that's easy to verify by
inspection. `.join()` here never actually blocks — by the time
`thenApply`'s callback runs, `allOf` has already completed, meaning all
three futures are already resolved. The resulting `CompletableFuture<Result>`
is then bridged into the reactive chain with `Mono.fromFuture(...)`:
`Mono.fromFuture(() -> resultFuture)`
— never with `.get()`/`.join()` called directly on a request thread, which
is the one thing that would actually defeat the purpose of being on
WebFlux. It's also the more resilient shape if any of the three calls
ever needed to wrap genuinely blocking work in the future (via
`CompletableFuture.supplyAsync(..., boundedElastic)`) — the pattern
already accommodates that without restructuring, whereas introducing a
blocking call into a `Mono.zip` pipeline later would require the same
kind of wrapping this project already had to do for Plaid's SDK.


**A second, later example — categorization-service's write-back loop.**
After a batch Claude call returns, each transaction's write-back
(`updateCategory` HTTP call + budget-queue publish) is fully independent
of every other transaction's — no shared row, no ordering requirement.
Fanned out via the same `CompletableFuture.allOf` pattern as
insight-service's fan-out, on a small bounded executor. The one thing requiring care: `succeeded` (the set
tracking which transactions completed, used to decide which SQS
messages to delete) is written from multiple threads concurrently —
`ConcurrentHashMap.newKeySet()` instead of a plain `HashSet`, so
correctness doesn't depend on remembering to synchronize a shared
collection by hand.

**Where `CompletableFuture` was deliberately *not* used:** the blocking
`plaid-java` SDK client is wrapped with `Mono.fromCallable(...)
.subscribeOn(Schedulers.boundedElastic())`, not
`CompletableFuture.supplyAsync(...)`, since `PlaidService` lives inside a
WebFlux service and needs to hand back a `Mono` to compose with the rest
of its reactive pipeline (`transactionService.createTransaction(...)`
downstream) — bridging through a `CompletableFuture` here would just add
an unnecessary conversion step.

---

## 14. Optimistic locking on `transactions` — fetch-then-save() over a manually-versioned raw query

**The problem:** `transaction-service` has two independent write paths
that can target the same row — a user editing a transaction, and
categorization's write-back completing after AI processing. Without
protection, whichever write lands second silently overwrites the
first, with no error and no trace.

**Two ways to get version-checked writes, not equally good.** A raw
`@Modifying @Query` UPDATE can be made version-safe by manually adding
`version = version + 1` to the SQL and checking affected-row-count —
but Spring Data's automatic `@Version` handling only wraps *generated*
`save()`/`delete()` calls, never custom queries, so this only works if
someone remembers to add it, on every write path, forever. The
alternative — restructure the write as fetch-then-`save()` — costs one
extra round-trip (a `SELECT` before the `UPDATE`) but gets the version
check automatically, with no way to forget it.

**Chose fetch-then-save(), ranked by how much each reason actually
mattered:**
1. **The manual approach fails silently.** A raw query that forgets the
   version bump doesn't throw or log — it just quietly reopens the race,
   discovered only when someone reports a wrong value later.
   Correctness-by-construction matters most where the violation would
   otherwise be invisible.
2. **One conflict mechanism, not two.** A manually-versioned raw query
   bypasses `OptimisticLockingFailureException` entirely, needing its
   own affected-row check and error translation — duplicating what
   `save()` already provides.
3. **The extra round-trip is free here, but narrowly so.** This write
   only follows a Claude call already measured at 20-25s — milliseconds
   are noise, not a general excuse to ignore performance. At real write
   volume with no dominating upstream latency, this would flip back
   toward the manual approach.

**A real scope boundary, not an oversight:** `@Version` protects two
writes racing *during* the same read-modify-write window — not a user
acting on data their own UI hasn't refreshed (two tabs, one editing a
row the other changed moments earlier, non-concurrently). That case
stays unaddressed here; the actual defense against the *common* trigger
is at the UI layer — disabling edit/delete
while `PENDING`, closing the race at its source rather than only
reconciling it after.

---

## 15. `alert-service` consumer concurrency — parallel across groups, serial within them

**The problem:** `BudgetBreachConsumer` processed a received batch of up
to 10 messages sequentially — correct, but slower than necessary, since
messages for different `userId+category` pairs are unrelated. Naively
parallelizing the whole batch would reintroduce a real race:
`AlertService.process()` is check-then-act (read the last alert, decide
whether to supersede, check for an active alert, conditionally save) —
`@Transactional` under Postgres's default `READ_COMMITTED` doesn't stop
two concurrent calls for the same `userId+category+month` from both
reading "no active alert" before either commits, producing two live
alerts where there should be one.

**The fix:** group the batch by `MessageGroupId` (`userId-category`,
matching `BudgetBreachPublisher`'s own grouping), process different
groups concurrently via `CompletableFuture`, but messages *within* a
group strictly sequentially — each `process()` call fully commits
before the next in that group starts. Requires
`.messageSystemAttributeNames(MESSAGE_GROUP_ID)` explicitly, since SQS
doesn't return system attributes by default; omitting it would collapse
every message into one `"unknown-group"` bucket.


**Why this over optimistic locking, given both would
work:** the same check-then-act shape exists in transaction-service
(§ See part 14), where `@Version` was the right call because the
two writers there — a browser edit and categorization's async
write-back — share no ordering mechanism at all. Here, every writer funnels through
`BudgetBreachPublisher` with the same `messageGroupId`, so SQS already
guarantees correct delivery order for free — serializing within the
group preserves that guarantee rather than adding a lock to protect
against a race the ordering has already ruled out. Holds only as long
as every writer goes through this queue; a future path touching `Alert`
outside it would need its own locking.

**Confirmed beyond one instance, not assumed:** per AWS's own docs,
*"Amazon SQS FIFO queues don't serve messages from the same message
group to more than one consumer at a time."* SQS enforces this across
every consumer instance — even multiple `alert-service` tasks would
never receive a second message from the same group while the first is
in flight. The sequential loop and SQS's own guarantee are independent,
reinforcing layers, not one covering for the other.

---

## 16. SNS message attribute type `String.Array` for multi-channel fan-out

**Why `String.Array` and not a plain `String` attribute:**
A plain `String` SNS message attribute supports exact-match filtering only —
one value, one subscriber match. `String.Array` allows a single publish to
carry a list of intended channels (`["EMAIL","SMS"]`) and each subscriber's
filter policy checks whether its channel appears anywhere in that array:

- SES subscriber filter: `{"notificationTypes": ["EMAIL"]}` — matches if
  `"EMAIL"` is in the published array
- SMS subscriber filter: `{"notificationTypes": ["SMS"]}` — matches if
  `"SMS"` is in the published array

One publish reaches all matching subscribers. Adding a PUSH subscriber
later requires zero changes to `alert-service` — only a new SNS subscriber
with `{"notificationTypes": ["PUSH"]}` as its filter policy.

---

## 17. Gateway-centralized authentication & authorization, not per-service checks

Covered in `ARCHITECTURE.md` Section 3;
restated here as a general architectural principle: any cross-cutting
policy that would otherwise need to be duplicated identically across
every service is pushed to the one place all traffic already passes
through. JWT validation, user-tier permission checks, and rate limiting
all live in gateway-service filters, not scattered across five
services' controllers.

"Gateway is the single enforcement point" doesn't mean the system is unprotected if that point fails.
Downstream services are never reachable from the internet at all: they sit in a private VPC,
with security groups permitting traffic only from gateway-service over AWS Cloud Map's
internal DNS (see [`CLOUD-INFRASTRUCTURE.md`](./CLOUD-INFRASTRUCTURE.md) ). That network isolation is a real,
independent layer — an attacker cannot reach budget-service directly, regardless of what
the gateway's authorization logic does.

The gateway itself isn't a single point of failure either — reaching it
at all requires clearing two independent layers before any JWT logic
runs: the ALB accepts inbound traffic only from CloudFront's managed
prefix list, and CloudFront injects a shared-secret header
gateway-service verifies before routing anything. "Single enforcement
point for authorization logic" and "single point of failure for
security" are not the same claim (see `CLOUD-INFRASTRUCTURE.md` §5).

The actual tradeoff is narrower: on that already-isolated internal path, downstream
services trust X-User-Id/X-User-Type headers unconditionally rather than re-validating
authorization themselves. So a logic bug in the gateway's tier-enforcement filter could
let a forbidden action reach a downstream service through that trusted internal call
— not through any new external exposure, since none exists.

That's a real, deliberate choice — one policy to review and extend
correctly, versus five independent, potentially-drifting copies of the
same rule. An early version of
tier enforcement lived partly in a single ad hoc gateway filter,
which was the seed that grew into the current generalized
`UserPermissionFilter` once a real multi-tier system was needed — the
lesson being that a single, explicit, generalized policy is easier to
review and extend correctly than several implicit, partial ones.

---

## 18. `httpOnly` Cookie Authentication over `localStorage` + Bearer Header

The option to store JWT in `localStorage` and attach it
manually as an `Authorization: Bearer` header on every request is simple,
and it works, but it leaves a real gap: `localStorage` is fully readable
by any JavaScript running on the page, including an XSS payload from a
vulnerable dependency or an injected script. An `httpOnly` cookie closes
that gap structurally — the browser attaches it automatically, and no
script, malicious or otherwise, can ever read it.

**The cost this decision knowingly took on:** a bearer token manually
attached in JS has no CSRF exposure, since an attacker's page can't read
or forge it. A cookie the browser attaches automatically to *any* request
to that domain — including one triggered by a malicious third-party
page — does. Implementing cookies made CSRF protection a hard requirement,
not an optional hardening step; this wasn't a checkbox added afterward,
it's a direct, accepted consequence of the token-storage decision itself.

**A second cost, discovered only in production, not anticipated at
design time:** the standard double-submit-cookie CSRF pattern assumes
the frontend can read its own CSRF cookie via `document.cookie` to echo
it back as a header. That assumption silently fails whenever frontend
and backend sit on different registrable domains — same-origin browser
rules mean `document.cookie` can never see a cookie set by a different
domain, regardless of any cookie attribute. This project's frontend
(Vercel) and backend (CloudFront) are exactly such a pair, and the gap
was invisible in local development, where `localhost` accidentally makes
both sides same-site. The fix — delivering the CSRF token in the
response body instead of relying on a cookie read — is now the permanent
design, not a workaround to eventually revert: it's strictly more
portable than the cookie-read approach, since it works identically
whether the two origins are related or not. Full implementation detail,
is in `SESSION-AUTHENTICATION.md`.

---

## 19. Raw AWS SDK v2 + manual `@Scheduled` polling, not Spring Cloud AWS

Every SQS consumer in this system (`categorization-service`,
`budget-service`, `alert-service`, `insight-service`'s
`InsightTouchConsumer`) is a hand-written `@Scheduled(fixedDelay = ...)`
method calling `SqsClient.receiveMessage(...)` directly, rather than the
more common Spring Cloud AWS `@SqsListener` annotation-driven approach.

**Why:** Spring Cloud AWS is incompatible with Spring Boot 4.x at the time
this project was built. Rather than downgrading any service to Boot 3.3.5
to regain `@SqsListener` support — which would have reintroduced exactly
the mixed-version inconsistency this project deliberately avoided (see
`ARCHITECTURE.md` Section 2) — every service was kept uniformly on Boot
4.x and given a small, explicit polling consumer instead. The "polling" here 
means: `receiveMessage` uses SQS's own
long-polling (`waitTimeSeconds`), the standard, recommended way to
consume SQS — the same underlying mechanism `@SqsListener` itself would
use, just without the annotation wrapping it. This is
more code than an annotation would require, but it's fully transparent:
the poll interval, the receive/delete/error-handling logic, and the
visibility-timeout interaction are all visible in one method rather than
hidden behind a framework abstraction, which mattered during the
debugging incidents documented in `ARCHITECTURE.md` Section 4.3, where
understanding *exactly* what the consumer was doing at each step was
what made the investigation possible at all.

---

## 20. ECS Fargate over EC2 + Docker Compose for Container Orchestration

**Status:** Accepted (superseded an earlier EC2-based deployment)

**Context:** The original deployment ran all six backend services as Docker containers via `docker-compose` on a single `t3.small` EC2 instance.

**Problem:** Six JVMs sharing 2 GB of RAM on one host caused real memory contention — one service's memory pressure could OOM-kill unrelated services. The host was also a single point of failure and required manual patching, disk cleanup, and swap management with no per-service resource isolation.

**Decision:** Migrate all six services to ECS Fargate, each as an independently-scheduled task discoverable via AWS Cloud Map, rather than Docker container-name resolution.

**Consequences:**
- **Gained:** dedicated resources per service (no shared-host contention), no host to manage, independent per-service deploys and rollbacks
- **Trade-off:** higher baseline cost than one small EC2 instance; debugging shifts from `ssh` + `docker logs` to CloudWatch Logs and the ECS API

**Alternatives considered:** vertically scaling the EC2 instance (didn't fix the single-host risk), EC2-backed ECS (still requires host management), splitting services across two EC2 instances (multiplies management overhead instead of removing it).

---

 