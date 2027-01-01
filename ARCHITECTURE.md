# AI-Powered Financial Advisor — Architecture & Design Documentation

## Table of Contents

- [1. System Overview](#1-system-overview)
- [2. Service Inventory](#2-service-inventory)
- [3. Event-Driven Pipeline](#3-event-driven-pipeline)
  - [3.1 Transaction lifecycle (happy path)](#31-transaction-lifecycle-happy-path)
  - [3.2 SQS queues and DLQ strategy](#32-sqs-queues-and-dlq-strategy)
  - [3.3 A real incident: silent SQS message loss](#33-a-real-incident-silent-sqs-message-loss)
  - [3.4 Alert fan-out (`alert-service` → SNS)](#34-alert-fan-out-alert-service--sns)
  - [3.5 Idempotency at the write path](#35-idempotency-at-the-write-path)
- [4. AI Integration](#4-ai-integration)
  - [4.1 Categorization (`categorization-service`)](#41-categorization-categorization-service)
  - [4.1.1 A real incident: batch responses truncated by `max_tokens`, fixed at the root by `idx` correlation](#411-a-real-incident-batch-responses-truncated-by-max_tokens-fixed-at-the-root-by-idx-correlation)
  - [4.2 Spending Insights (`insight-service`, private)](#42-spending-insights-insight-service-private)
  - [4.2.1 Cache stampede prevention — coalescing concurrent regenerations](#421-cache-stampede-prevention--coalescing-concurrent-regenerations)
- [5. Data Model Highlights](#5-data-model-highlights)
- [6. Third-Party Integration: Plaid (Sandbox)](#6-third-party-integration-plaid-sandbox)
- [7. Authentication & Authorization](#7-authentication--authorization)
  - [7.1 Authentication](#71-authentication)
  - [7.2 User tiers](#72-user-tiers)
- [8. Frontend](#8-frontend)
- [9. Repository & Deployment Topology](#9-repository--deployment-topology)
- [10. Key Design Decisions & Tradeoffs (Summary)](#10-key-design-decisions--tradeoffs-summary)
- [11. Known Limitations / Explicit Roadmap Items](#11-known-limitations--explicit-roadmap-items)
- [12. Report Service — Designed, Not Implemented](#12-report-service--designed-not-implemented)

---

## 1. System Overview

A microservices-based personal finance platform demonstrating event-driven
architecture, AI-powered real-time spending insights and transaction categorization,
and budget tracking with real-time alerts.

Six Spring Boot services, a React
frontend, and a bank-aggregation integration (Plaid Sandbox), all
communicating through a JWT-authenticated API gateway and SQS/SNS messaging.

**Core demonstration:** add or import a transaction → it appears immediately
with a "Categorizing..." spinner → AI categorizes it via Claude → a
WebSocket push flips the badge to its real category within seconds →
budget progress and AI insights update to reflect it, and if the
transaction pushes a category past its warning or limit threshold, an
alert is generated and fanned out to the user's chosen notification
channels (email/SMS) within the same few seconds — end to end, with no
page reload and no manual refresh anywhere in the chain.
 
---

## 2. Service Inventory

| Service                | Port | Stack                         | Repo    |
|------------------------|------|-------------------------------|---------|
| gateway-service        | 8080 | Boot 4.x, WebFlux, R2DBC      | public  |
| transaction-service    | 8081 | Boot 4.x, WebFlux, R2DBC      | public  |
| categorization-service | 8082 | Boot 4.x, MVC, raw AWS SDK v2 | public  |
| budget-service         | 8083 | Boot 4.x, MVC + JPA           | public  |
| alert-service          | 8084 | Boot 4.x, MVC + JPA           | public  |
| insight-service        | 8085 | Boot 4.x, WebFlux             | private |

All services are Spring Boot 4.x uniformly (Spring Cloud AWS's incompatibility with Boot 4.x was solved
by using raw AWS SDK v2 directly instead of downgrading). All default to
Jackson 3 (`tools.jackson.*`, `JsonMapper`).

`insight-service` and all deployment/infrastructure files (CloudFormation,
`docker-compose.prod.yml`, CI/CD) live in a separate private repository,
`financial-advisor-private`, which also contains the CI/CD pipeline that
builds and deploys both repos together.
 
---

## 3. Event-Driven Pipeline

### 3.1 Transaction lifecycle (happy path)

<img src="./diagrams/02-transaction-sequence.svg" alt="Transaction Sequence diagram" style="height: 120%;width: 120%">

```
POST /api/transactions (or CSV import, or Plaid sync)
  -> idempotency-protected entry point — see 3.5
  -> transaction-service saves row as PENDING
  -> publishes to categorization-queue.fifo (messageGroupId = transactionId)
  -> categorization-service consumes, calls Claude (constrained to a fixed
     Category enum so output is always a valid value)
  -> PUT /internal/category-update on transaction-service
  -> transaction-service updates the row AND pushes a WebSocket message
     to the user's browser
  -> categorization-service publishes to budget-events-queue.fifo
     (messageGroupId = userId + "-" + category)
  -> budget-service (BudgetCheckService.check):
       1. dedup check via spend_events (transactionId as PK)
       2. upsert spend_summary (per user/category/month aggregate)
       3. publish to insight-touch-queue (cache-invalidation signal)
       4. if current month + a budget goal exists for this category:
          compare against threshold, publish to budget-breach-queue.fifo
          if crossed
  -> alert-service (BudgetBreachConsumer) consumes breach events,
     DEDUPES (WARNING once/month, EXCEEDED once per 100%-band), checks per-user 
     notification preferences, publishes to SNS (fans out to EMAIL/SMS 
     subscribers via message-attribute filter policies), persists an Alert row
 
  -- meanwhile, decoupled from everything above (lazy, not synchronous) --
 
  -> insight-service (InsightTouchConsumer) consumes the touch signal,
     records changedAt for this userId in Redis — this
     alone does NOT trigger a Claude call
  -> only on the NEXT GET /api/insights for this user —
     InsightCacheService compares the cached result's generatedAt against
     that recorded changedAt; if the cache predates it, that request
     triggers the actual Claude call and regenerates insights — see
     Section 4.2
```

### 3.2 SQS queues and DLQ strategy

| Queue                  | Type     | Consumer               | `messageGroupId`          |
|------------------------|----------|------------------------|---------------------------|
| `categorization-queue` | FIFO     | categorization-service | `transactionId`           |
| `budget-events-queue`  | FIFO     | budget-service         | `userId + "-" + category` |
| `budget-breach-queue`  | FIFO     | alert-service          | `userId + "-" + category` |
| `insight-touch-queue`  | standard | insight-service        | n/a (no ordering needed)  |

Every FIFO queue has a matching `*-dlq.fifo`, `maxReceiveCount: 3`,
CloudWatch alarm on DLQ depth > 0 for 15 min → SNS → email.

**Recovery mechanisms by queue:**

| Queue                       | Consumer               | Self-healing                                                                                             | Manual replay needed                                                                                                |
|-----------------------------|------------------------|----------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| `categorization-queue.fifo` | categorization-service | Yes (`PendingTransactionRecoveryJob` — lives in transaction-service, daily 2AM, catches stuck `PENDING`) | Scenario: budget-events publish fails after categorization succeeds — recovery job won't catch this (not `PENDING`) |
| `budget-events-queue.fifo`  | budget-service         | No (idempotency makes replay safe)                                                                       | All DLQ failures — `spend_summary` reconciliation endpoint exists as a manual recovery tool                         |
| `budget-breach-queue.fifo`  | alert-service          | No (but dedup makes replay safe)                                                                         | All DLQ failures                                                                                                    |
| `insight-touch-queue`       | insight-service        | Yes (cache TTL self-corrects even if a touch signal is lost)                                             | Not urgent — lowest severity, bounded staleness not data loss                                                       |


> **Note:** A Lambda triggered by CloudWatch DLQ alarms would automate
> replays (that require manual intervention now) for all the queues.
> Acceptable at this project's scale; the correct next step at production
> scale with real user SLAs.


**1. `categorization-queue.fifo` — partial self-healing via recovery job**

Two failure scenarios, two different recovery paths:

- **Claude or internal category update fails** → transaction stays `PENDING`
  in DB → `PendingTransactionRecoveryJob` (daily, 2AM) detects it and
  republishes automatically. No DLQ replay
  needed — the `transactions` table is the authoritative recovery source,
  not the queue message. The job also deletes
  the DLQ messages for transactions this run just republished and
  confirmed `COMPLETED`, so CloudWatch alarms on
  DLQ depth remain a reliable signal — only genuinely unresolved failures
  stay in the DLQ.

- **`budget-events-queue` publish fails after a successful category update**
  → transaction is already `COMPLETED`, recovery job won't catch it →
  manual DLQ replay required.

**2. `budget-events-queue.fifo` — manual replay, idempotency makes it safe**

Message group: `userId+category` — a GROCERIES failure blocks only
GROCERIES, not all budget processing for that user. `userId` alone would
have been a wider blast radius for no ordering benefit.

No self-healing equivalent to the recovery job exists here — there is no
persistent "unprocessed" state to recover from; the SQS event is the only
record of the spend signal. Manual DLQ replay is required. `spend_events`
idempotency (`existsById(transactionId)`) makes replay safe — a redelivered message is a no-op rather
than a double-count. An internal reconciliation endpoint recomputes
`spend_summary` and `spend_events` from `transaction-service`'s
source-of-truth data as an alternative to DLQ replay — and as the only
recovery path when the message is permanently lost and the DLQ has nothing
to replay.


**3. `budget-breach-queue.fifo` — manual replay, stronger idempotency guarantee**

Same `userId+category` grouping and same manual-replay-only recovery as
`budget-events-queue`. The idempotency guarantee here is stronger:
(exists by userId, category, month, alert type and superseded=false)
runs before any side effect,
so a partially-processed replay (SNS published but DB save failed, or vice
versa) never sends a duplicate alert — unconditionally safe to replay.

**4. `insight-touch-queue` — no DLQ, staleness not data loss**

A dropped touch causes a slightly stale cached insight until the next
natural expiry. Acceptable because insights are derived, not authoritative,
and the lazy invalidation design handles staleness gracefully at read time.
A DLQ for a best-effort signal would create operational noise with no
meaningful recovery action.



### 3.3 A real incident: silent SQS message loss

During local development, LocalStack's SQS FIFO emulation entered a state
where `sendMessage` succeeded and `receiveMessage` returned empty
indefinitely. No error surfaced on
either producer or consumer side — this is a fundamentally different
failure mode than a DLQ is designed to catch: a DLQ protects against "my
consumer received a message and failed to process it," not "the queue
silently never delivered a message it acknowledged accepting."

This incident directly motivated adding a **reconciliation endpoint** — a
standing capability to recompute the existing `spend_summary` and `spend_events`
aggregate from `transaction-service`'s source-of-truth data, since at-least-once
queue delivery is a documented property of SQS (real or emulated). Fixes the data,
not the transport — if the underlying
queue is still broken, it needs to be repaired first, or reconciled numbers
just get silently lost again by the next wave of messages.

Recovery locally required deleting and recreating the affected queue — a
LocalStack-specific fix, not a production one. On real AWS SQS, this failure mode isn't
expected behavior, so the correct response in production is
confirming via CloudWatch metrics (`NumberOfMessagesSent` vs. `NumberOfMessagesReceived`)
that it's genuinely the queue and not a stalled consumer, then escalating to
AWS Support rather than touching the queue directly.
The reconciliation endpoint above is what actually carries the
recovery weight in that scenario, independent of the queue's state.


### 3.4 Alert fan-out (`alert-service` → SNS)

`alert-service` does not send notifications directly to individual
channels. `BudgetBreachConsumer` publishes each processed breach to a
single SNS topic (`budget-alerts-topic`), with `notificationTypes`
(`["EMAIL"]`, `["SMS"]`, or both) attached as an SNS **message attribute**
— not part of the message body. Channel-specific delivery is then handled
entirely by SNS subscription **filter policies** scoped to that attribute:
an EMAIL subscriber's filter policy matches only messages whose
`notificationTypes` attribute contains `"EMAIL"`, and equivalently for
SMS.

This means adding a new notification channel in the future (push
notifications, Slack, etc.) requires adding one new SNS subscription with
its own filter policy — no code change to `alert-service` itself, since it
already publishes every breach with the full set of channels the user has
enabled, and the routing decision lives entirely in SNS's own
infrastructure rather than in application logic.

Deduplication happens **before** publishing, not after: WARNING alerts
fire at most once per user/category/month; EXCEEDED alerts re-fire once
per additional 100-percentage-point band crossed (so a $10 overage and a
$10,000 overage are not treated identically, without spamming on every
incremental dollar past the limit). This logic lives in `AlertService`
itself, checked against already-persisted `Alert` rows, so even if a
message is re-delivered from the queue or replayed from a DLQ, the user
will not receive duplicate notifications.

`BudgetBreachConsumer` processes different `MessageGroupId`s
**concurrently** but messages within the same group strictly **sequentially**
— parallelizing the whole received batch naively would race against
`AlertService`'s own check-then-act dedup logic above.
`ARCHITECTURE-DECISIONS.md` §15 has the full reasoning, including why
this holds even across multiple consumer instances.

When a budget goal's limit changes mid-month, previously fired alerts
become stale — their thresholds no longer reflect the current limit. `alert-service` detects this
change by comparing the incoming breach event's `limitAmount` against the
last saved alert for that category. Existing alerts are marked `superseded=true`, keeping them visible in history while excluding them
from dedup checks so fresh WARNING and EXCEEDED alerts fire correctly
against the updated limit.


### 3.5 Idempotency at the write path

Everything above protects against duplication *inside* the pipeline —
FIFO grouping avoids races, `spend_events` dedupes redelivery,
`alert-service` dedupes before publishing. None of that helps if the
pipeline gets triggered twice for what was really one logical write.
`POST /api/transactions` closes that specific gap: a double-click, a
browser-level retry on a flaky connection, or a client bug that
double-fires a request submission had nothing stopping it from creating
two genuinely separate rows — each of which would then independently
trigger its own categorization event, budget event, and potential alert,
duplicating the entire downstream pipeline, not just the one row.

**The mechanism (Stripe-style, for real HTTP callers):** a client-generated
`Idempotency-Key` header, stable across retries of the *same*
logical attempt. The server records `(userId, idempotencyKey) →
request_hash, status, cached response` in a dedicated table, enforced by
a **unique constraint** on `(user_id, idempotency_key)` — concurrency
safety comes from the database itself, not application-level locking.
Two simultaneous requests with the same key race to insert a `PENDING`
row; exactly one wins, the other is told the request is already in
progress (`409`). A retried request with the same key and the same body
replays the original cached response instead of reprocessing (`200`/
`201` with identical content). A reused key with a *different* body is
rejected outright (`422`) — this is what `request_hash` (an SHA-256 of
the request body) exists to catch, since silently accepting "same key,
different transaction" would defeat the entire mechanism.

**Applied differently depending on what's actually calling the write
path** — not uniformly, since a caller with no HTTP response to replay
doesn't need the full caching machinery: manual "Add Transaction" and
CSV import get the full mechanism (client-generated UUID, response
cached and replayed on retry — one key per submit for a manual add, one
key per whole upload rather than per row for CSV). Plaid sync uses a
lighter claim-or-skip check keyed on Plaid's own stable `transaction_id`,
with no response to cache. `DemoDataSeedingJob` skips it entirely —
synthetic data, not a real risk.

**Expiry** : a daily scheduled job purges any `idempotency_keys` row older than 24 hours, matching the
same window Stripe's own idempotency implementation documents. The key's job is only ever to catch
a retry of the same request — a browser-level retry, a client bug firing twice in quick succession — not
to protect a resource indefinitely. Past that window, the row is dead weight: no legitimate retry is still
in flight a day later, so keeping it around only grows the table without adding any real protection.
Without this, `idempotency_keys` would accumulate forever, one row per transaction created through the full-mechanism path.

 
---

## 4. AI Integration

### 4.1 Categorization (`categorization-service`)

Claude is prompted with each transaction's description/amount and
constrained to return exactly one value from a fixed `Category` enum.
Each service owns its own copy of this enum — no shared compile-time
dependency between services, by design. `INCOME`-type transactions
bypass AI categorization entirely and are assigned `Category.INCOME`
deterministically.

**Batching is source-aware, not uniform.** Every transaction categorization
eventually calls Claude — the question is how many transactions per call,
and when to make it. The answer differs by transaction source, because
the latency requirement differs by source.

- Immediate path — `MANUAL`, `CSV_IMPORT`, `PLAID_SYNC_LIVE`:
  categorized per poll, no buffering. A user is watching a real-time
  spinner and latency is the primary concern.
- Background path — `PLAID_SYNC`, `SEEDING`, `RECOVERY`:
  accumulated across polls into a per-source in-memory buffer and
  flushed as a single Claude batch call under two conditions — a size
  cap or an idle timeout, whichever comes first.

**Two Claude call shapes exist, chosen by size, not by source.** Whatever
list of transactions lands in one processing call — from either path
above — is dispatched purely on how many items it contains:

| Shape              | Prompt                                          | Chosen when                                                                            | On failure                                                                                                                                                                                                                                                                                                                                                                 |
|--------------------|-------------------------------------------------|----------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `categorizeSingle` | Plain text, one category word back              | The list contains exactly one transaction — from *any* source, immediate or background | Call fails entirely → left unprocessed, retried via SQS.<br/>Call succeeds, response text unparseable → defaults to `OTHER`.                                                                                                                                                                                                                                               |
| `categorizeBatch`  | JSON array in, JSON array out, `idx`-correlated | The list contains more than one transaction                                            | Whole call fails → nothing in the batch touched, all retried via SQS.<br/>Call succeeds, some entries truncated or missing → salvaged via a regex pass over the raw text (a 70-item batch: 50 complete entries processed normally, 20 truncated entries retry via SQS, eventually reaching the DLQ if exhausted).<br/>A present-but-unparseable entry defaults to `OTHER`. |



**Correlation uses a per-batch integer index (`idx`), not the
transaction's UUID.** `idx`-based correlation was chosen for the batch
prompt because it's meaningfully cheaper per entry — a UUID tokenizes
into many small pieces, while a small integer costs 1-2 tokens — and
it's only ever compared against a known, bounded range, which is easier
for Claude to echo back correctly than an arbitrary-looking string.
Since `idx` only needs to be unique *within one prompt*, not globally,
this is a safe, meaningful cost reduction with no correlation-safety
tradeoff.

**The per-transaction write-back inside a batch is also parallelized**,
not looped sequentially — each transaction's category write-back and
budget-queue publish is fully independent of every other's within the
same batch. See `ARCHITECTURE-DECISIONS.md` §13 for the concurrency
reasoning.

### 4.1.1 A real incident: batch responses truncated by `max_tokens`, fixed at the root by `idx` correlation

Production logs showed `stop_reason: "max_tokens"` on real 9- and
10-item batches — the original formula (`100 + items.size() * 20`)
budgeted roughly half the actual per-entry cost (~40 tokens, dominated
by how poorly a UUID tokenizes).

This had a second, larger consequence beyond the immediate formula fix.
Background batching was originally designed with no upper size cap at
all — accumulate until idle, on the reasoning that nobody is watching a
background sync so bigger batches only ever meant better Claude-call
efficiency. The reasoning was plausible but incomplete: an unbounded
batch makes `max_tokens` impossible to size with real confidence, and a
truncated 80- or 100-item batch has a much larger blast radius than a
truncated 10-item one. Hence, background batches were capped at 30
rather than left unbounded — the same underlying risk that caused this
incident at size 9-10, just worse at scale. The formula itself was corrected to `150 + items.size() * 60`, sized
against that ~40-token/entry figure.

But the change that actually
addressed the root cause was switching the Claude correlation key from
each transaction's UUID to a per-batch integer (`idx`) — UUIDs tokenize
into many small pieces, an index costs almost nothing. Re-measured
directly in production after that switch, real cost dropped to a
consistent **~15 tokens/entry**, meaning the current formula now
budgets roughly 4x the actual need.



### 4.2 Spending Insights (`insight-service`, private)

Generates AI-powered spending summaries, personalized tips, and anomaly
detection from a user's current-month transaction and budget data.

- `CompletableFuture.allOf` fan-out aggregates transactions, budget goals,
  and user profile from three services in parallel (not sequentially).


- Redis-cached (168h TTL), invalidated via a **lazy staleness check**, not
  eager cache-busting: `budget-service` publishes a cheap "this user's data
  changed" timestamp to `insight-touch-queue` on every `spend_summary`
  mutation; `insight-service`'s `InsightTouchConsumer` records that
  timestamp into Redis (max of existing vs. incoming, so out-of-order
  delivery can't move it backward). `insight-service`'s `getIfFresh`
  compares the cache's `generatedAt` against that recorded touch
  timestamp on **read**, not on write. This is fundamentally a **timing** problem, not a **volume** one — the
  goal is delaying the Claude call until someone is actually about to see
  the result, no matter how many writes happened before that moment. A
  manual "Add Transaction," a Plaid sync this morning, another one
  tonight, a CSV import in between — each just records a cheap timestamp
  and moves on, with zero coordination between them and zero Claude calls.
  Only when the user actually opens the Insights page does one
  regeneration pick up everything that changed since the last read,
  computed fresh against current state. Full sequence diagram in
  [`./diagrams` §08](./diagrams/08-insight-cache-sequence.svg).


- `POST /refresh` shares the identical freshness check as a normal `GET` —
  it does not unconditionally force a new AI call. If nothing has changed
  since the last generation, refresh is a no-op that returns the cached
  result (frontend detects this by comparing `generatedAt` before/after
  and shows "Already up to date" vs. "Refreshed").


- Rate-limited (20 req/min/user, Redis fixed window).


- Lookback window is **calendar month-to-date**, not a rolling 30-day
  window — insight summaries should be able to reconcile
  against `budget-service`'s always-current-month-only progress bars.

Mock/real Claude implementations are swappable via
`insight.claude.mock: true/false` — the mock computes real aggregates from
whatever data it's given (category totals, budget-threshold-crossing tips)
rather than returning hardcoded text, so it exercises the same data flow
the real implementation would, useful for testing the pipeline without
spending API calls.


### 4.2.1 Cache stampede prevention — coalescing concurrent regenerations

§4.2's lazy staleness check (compare `generatedAt` against the latest
touch timestamp, on read) correctly decides *when* a regeneration is
needed, but on its own says nothing about *how many* regenerations happen
if several requests hit that same decision at once. In practice this was
a real, observed gap: opening the Dashboard (which fetches insights for
its summary card) and immediately navigating to the Insights page both
trigger `getInsights` independently, and if both land during the same
cache-miss window, both proceeded to call Claude for identical work —
the classic **cache stampede** (or "thundering herd") pattern, not
something the touch-based freshness logic was ever designed to prevent
on its own.

**Mechanism:** a Redis lock (`insights:generating:{userId}`), acquired via
atomic `SET-if-not-exists` before any regeneration begins. The first
request to reach a cache miss acquires the lock and proceeds to call
Claude normally; any concurrent request hitting the same miss fails to
acquire it and instead polls the cache briefly, picking up the first
request's result once it lands rather than duplicating the call. If
polling exhausts its budget without the cache updating, the waiter
retries lock acquisition (rather than immediately generating
independently) for a bounded number of rounds — only falling back to a
genuinely independent generation as a last resort, once every reasonable
attempt at coordination has failed.

**Why the timing constants matter, and why they were revised from an
initial guess:** the lock's TTL and the poll/retry budget both have to be
sized against Claude's *real* observed latency, not an assumed one — a
lock or wait-budget shorter than actual generation time defeats the whole
mechanism, since every waiter times out and falls back to independent
generation before the real holder ever finishes, reproducing the same
stampede the lock exists to prevent. Direct measurement (a raw timer
wrapped around the Claude HTTP call itself, isolated from every other
layer) showed real generation time for this account running
**22–25 seconds** — the lock TTL and retry budget are set with real
margin above that measured figure.
 
---

## 5. Data Model Highlights

- **Service-owned tables** — all services share one Postgres database, but
  every table belongs to exactly one service, with independent Flyway
  history per service, and no service queries another's tables directly
  (e.g., `budget-service` maintains its own `spend_summary` aggregate
  rather than querying `transaction-service`'s tables on every request).


- **`plaid_items`** (transaction-service) — `user_id UNIQUE`. A row
  gates the Plaid-linked feature set and a `status`
  column (`ACTIVE`/`PAUSED`/`NEEDS_REPAIR`) distinguishes an active
  connection from a paused or broken one. See §6 and `ARCHITECTURE-DECISIONS.md` §11.


- **`idempotency_keys`** (transaction-service) — guards the write path
  itself, not just internal message processing; a unique constraint on
  `(user_id, idempotency_key)` is what actually enforces correctness
  under concurrency, not application code. See §3.5 and
  `ARCHITECTURE-DECISIONS.md` §8.


- **`transactions.version`** (transaction-service) — enables Spring Data R2DBC's automatic
  optimistic locking on `save()`/`delete()`. See
  `ARCHITECTURE-DECISIONS.md` §14 for more details.


- **`spend_summary`** (budget-service) — the pre-aggregated per-user/
  category/month total `budget-service` maintains locally (see
  `ARCHITECTURE-DECISIONS.md` §6 for why this exists instead of a
  cross-service query on every check).


- **`spend_events`** (budget-service) — an idempotency/dedup ledger keyed
  by `transactionId`, separate from `spend_summary` (the aggregate).
  Enables exact reversal on transaction delete (`removeSpend`) and bulk
  purge without recomputing from scratch
  in the common case.


- **`alerts`** (alert-service) — a `superseded` flag distinguishes an
  alert still reflecting current budget state from one made stale by a
  later budget-limit change in the same month; the UI dims superseded
  alerts rather than deleting them, preserving the notification history
  a user actually received. `alert_preferences` (Postgres, not DynamoDB)
  stores per-user channel/threshold settings — documented as a planned
  migration, not a gap; see Section §11.

 
---

## 6. Third-Party Integration: Plaid (Sandbox)

- Scoped to `PREMIUM_USER` only.


- Uses Plaid's `user_transactions_dynamic` Sandbox test identity (not
  `user_good`) specifically because it provides ongoing, dynamically-paced
  transaction data across syncs, rather than one static historical batch —
  necessary since the feature's purpose is demonstrating live sync
  behavior repeatedly over time, not a one-off demo.


- `transactions.days_requested` capped at 30 on `link_token_create`,
  reasonable amount of history rather than pulling a Sandbox account's
  entire available transaction backlog on the very first sync since the budgets/insights/alerts
  are triggered for the current month only.


- Sync is cursor-based (`/transactions/sync`), triggered twice: once
  immediately on successful account link, and thereafter on a scheduled sweep every 2 days
  (chosen over a webhook-driven design, which would be the production-correct
  pattern at real scale — but for one Sandbox-linked
  Item, the complexity isn't worth taking).


- **Token security** — the Plaid `access_token` is encrypted
  (AES-256-GCM) at the application layer before it's ever written to
  Postgres, a second layer beyond RDS's own at-rest encryption. It's
  decrypted only in-memory, immediately before each Plaid API call, and
  never logged or exposed in a response — the two short-lived tokens
  earlier in the OAuth-style flow (`link_token`, `public_token`) are
  never persisted at all, since only the long-lived `access_token` is a
  credential worth protecting this way.


- **Connection lifecycle** — `plaid_items.status` (`ACTIVE`/`PAUSED`/
  `NEEDS_REPAIR`) treats "stop syncing," "connection is actually broken,"
  and initial connection as distinct operations rather than one
  disconnect/reconnect button, since the naive approach (hard-delete on
  disconnect, fresh Link on reconnect) reliably produced duplicate data —
  Plaid guarantees a new, unrelated `item_id` on every fresh link, even
  for the same underlying account. Pause/resume preserves the
  `sync_cursor` untouched; genuine repair uses Plaid's Update Mode
  (existing `access_token`, same Item). There is deliberately no
  self-service "start over" option — once an Item exists, every
  user-facing action maps to Pause/Resume or Repair, never
  delete-and-relink. Full reasoning in [`ARCHITECTURE-DECISIONS.md` §12](./ARCHITECTURE-DECISIONS.md#12-plaid-connection-lifecycle--pauseresume-repair-and-initial-connection-are-three-distinct-operations),
  full state transition diagram in [`./diagrams`](./diagrams)


- Plaid's own transaction-category classification is deliberately ignored
  — every transaction, regardless of source, flows through the same
  Claude-categorization pipeline, preserving one consistent categorization
  story across manual entry, CSV import, and Plaid sync.


- Plaid's amount-sign convention (positive = outflow/expense, negative =
  inflow/income) is translated into this project's own `TransactionType`
  enum at the integration boundary — handled entirely in application code,
  not a Plaid-provided field.

---

## 7. Authentication & Authorization

### 7.1 Authentication
**JWT is issued by `gateway-service` only, and is held in an `httpOnly` cookie**
— never in `localStorage`, never read by JavaScript. Downstream services
never validate tokens themselves — they trust two headers
`JwtAuthFilter` injects `X-User-Id` and `X-User-Type`.

> **Note:** Downstream services are never reachable from the internet at all;
> they sit in a private VPC, with security groups permitting traffic only
> from gateway-service over AWS Cloud Map's internal DNS. This network isolation is a real,
> independent layer — an attacker cannot reach downstream services directly no matter
> what the gateway's authentication & authorization logic does.

**`gateway-service` itself is reached only through two independent layers
in front of it**, before any JWT logic runs at all: the ALB's security
group accepts inbound traffic only from CloudFront's AWS-managed
prefix list (a direct request to the ALB's own DNS name is refused at
the network level, not the application), and CloudFront injects a
shared-secret header (`X-Origin-Verify`) on every request it forwards —
gateway-service rejects anything missing a matching header before it
reaches routing or auth. Together with JWT/cookie auth, that's three
independent controls an attacker would have to defeat, not one. Full
detail in `CLOUD-INFRASTRUCTURE.md` §5.

**CSRF protection is required as a direct consequence of using
cookies**. A double-submit cookie pattern is used (`XSRF-TOKEN`, non-`httpOnly`,
compared against an `X-XSRF-TOKEN` header on every mutating request), with one adaptation
specific to this deployment since the frontend (`vercel.app`) and backend
(`cloudfront.net`) are on unrelated domains. Full flow and other details are documented in
`SESSION-AUTHENTICATION.md`.

**WebSocket authentication** relies on the
same `fa_token`(`httpOnly`) cookie, which the browser attaches automatically to the
WS upgrade handshake exactly like any other same-origin request — no
special handling needed on the happy path. A `?token=` query-parameter
fallback is used in
case a browser's cookie policy ever blocks automatic attachment on a
WS handshake specifically.
Once a token is resolved (by whichever means), it's bridged into
`WebSocketSession` attributes via a `WebSession`-based filter
chains.

### 7.2 User tiers

| Tier           | View | Add/Import Txn | Delete Txn | Add Budget Goal | Edit Budget Goal | Alert Prefs | Plaid |
|----------------|------|----------------|------------|-----------------|------------------|-------------|-------|
| `VIEW_ONLY`    | Yes  | No             | No         | No              | No               | No          | No    |
| `DEMO_USER`    | Yes  | Yes            | No         | Yes             | No               | No          | No    |
| `PREMIUM_USER` | Yes  | Yes            | Yes        | Yes             | Yes              | Yes         | Yes   |

Enforcement is **centralized at the gateway**, not duplicated per
service — `UserPermissionFilter` holds an explicit denylist of
method+path rules per tier and returns `403` before a forbidden request
ever reaches a downstream service. Deliberate over inline per-controller
checks: one rule set, not five. The frontend never hides or disables
actions by tier — every button stays visible, and a `403` surfaces as a
toast with the real backend message. Also deliberate: it proves the
authorization is real and server-side, not cosmetic, and keeps the
frontend free of a permission matrix that would otherwise have to stay
in sync with the backend.

Rate Limiting is also centralized at the gateway, not duplicated per service, and
is Redis-backed fixed-window (not token-bucket or leaky-bucket) for
simplicity and predictability.
 
---

## 8. Frontend

React + TypeScript + Redux Toolkit + Axios + Vite (React 19, Vite 8).

- **State:** one slice per domain (`auth`, `transactions`, `budgets`, `insights`, `alerts`, `plaid`),
  each following an identical pattern — `rejectWithValue` on every mutating thunk so a failed request's
  real backend error body reaches the reducer intact rather than Axios's generic rejection — one structural rule applied
  uniformly, not a per-slice judgment call.

- **Auth:** `httpOnly` cookie-based session, no token in `localStorage` — refreshed via `checkSession()`
  on mount, with `ProtectedRoute` gating on a distinct `sessionChecked` flag rather than `isAuthenticated`
  alone, to avoid a premature redirect before that check has actually resolved. The CSRF token is sourced
  from Redux state (populated from the login/session response body).
  Full flow in `SESSION-AUTHENTICATION.md`.

- **Live updates:** a single WebSocket connection (`useCategoryUpdatesSocket`) patches the matching transaction row in Redux
  state directly on message receipt — no re-fetch of the list.

- **Plaid Link:** `usePlaidLink` wraps Plaid's own JS SDK directly; `onSuccess` branches on an `isUpdateMode` flag to
  route a connection-repair session through `reactivate()` instead of the normal token-exchange path, since Plaid's
  Update Mode never issues a new `public_token` to exchange. Requires explicit CSP allowances
  for `cdn.plaid.com` (`script-src` and `frame-src`) — Plaid's Link UI silently fails to render at all under
  a default-restrictive policy, with no error surfaced beyond the browser console.

- **Idempotency at the client:** a fresh `Idempotency-Key` (`crypto.randomUUID()`) generated once per logical submit — not per
  HTTP call — threaded through the manual-add and CSV-import write paths, so a retried request (a flaky connection,
  a double-fired dispatch) replays the original cached response instead of creating a duplicate row. See §3.5.

- **Cross-account state hygiene:** the root reducer wipes every slice back to its initial state on logout.
  Two distinct triggers reset it — an explicit "Log out" click (which calls the real backend endpoint) and an
  automatic 401 anywhere else in the app (which only clears local state) — since a session that's already
  invalid server-side has nothing left to log out.

- **Error presentation:** a shared `Toast` component (top-center, auto-dismissing, dismissible) replaces inline
  form-error text throughout — deliberately styled as a system notification rather than per-field validation text,
  matching the "backend is the source of truth, frontend just reflects it" authorization model.

- **Design system:** a "ledger" aesthetic — chalk/ink/hairline-rule palette, Space Grotesk (display) + Inter (body) +
  IBM Plex Mono (all monetary/tabular figures), Recharts for the Dashboard's category-spend pie chart, one
  signature interaction: the category badge's `Categorizing..`→`Category` transition plays a brief "stamp" animation, timed
  to land exactly when the WebSocket push resolves it.

---

## 9. Repository & Deployment Topology

```
financial-advisor/                    (public)
├── gateway-service/
├── transaction-service/
├── categorization-service/
├── budget-service/
├── alert-service/
├── financial-advisor-ui/           (React frontend)
├── docker-compose.yml              (local dev — LocalStack, Postgres, Redis, MailHog)
└── localstack/init/                (queue/topic bootstrap script)
 
financial-advisor-private/          (private)
├── insight-service/
├── deploy/
│   ├── docker-compose.prod.yml     (real AWS: ElastiCache, real SQS/SNS)
│   └── cloudformation/             (10 stacks — see CLOUD-INFRASTRUCTURE.md)
└── .github/workflows/
    ├── deploy-service.yml          (reusable, workflow_call — build+deploy
    │                                 logic for one service)
    ├── deploy-<service>.yml x6     (thin per-service callers — independent
    │                                 deploys, e.g. redeploy just alert-service)
    └── deploy-all.yml              (orchestrator — all six in parallel)
```

**Local dev:** all 6 services + Postgres + Redis + LocalStack (SQS/SNS
emulation) via Docker Compose, `insight-service` layered in via a compose
override (`docker-compose.insight.yml`) referencing the same external
Docker network, so the public repo's compose file works standalone for
anyone cloning just that repo.

**Production:** ECS Fargate, CloudFormation-managed across
different independently-deployable stacks (network, database, cache, messaging,
ecr, ssm-parameters, ecs-cluster, ecs-services, cloudfront, monitoring),
secrets via SSM Parameter Store and frontend on Vercel. CloudFront fronts the
ALB, which routes to gateway-service — CloudFront terminates HTTPS
and is the only origin the ALB's security group permits.
Services resolve each other via AWS Cloud Map private DNS requiring only
environment-specific config changes,
since inter-service URLs are externalized per Spring profile.
CI/CD deploys each service independently via a reusable `workflow_call`
template (register a new task definition revision tagged with the real
commit SHA; force a new ECS deployment; wait for stabilization) rather
than one monolithic pipeline.

Full infrastructure detail — network architecture, IAM separation, the
WebSocket heartbeat/reconnect design, and the complete stack-by-stack
CloudFormation breakdown — lives in [`CLOUD-INFRASTRUCTURE.md`](./CLOUD-INFRASTRUCTURE.md); this
section is a summary, not the canonical source.
 
---

## 10. Key Design Decisions & Tradeoffs (Summary)


| Decision                                                                                                      | Alternative considered                                 | Why this way                                                                                                                                                                                                                                                                                                                                     |
|---------------------------------------------------------------------------------------------------------------|--------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Gateway-centralized authorization                                                                             | Per-service inline checks                              | One rule set; avoids drift across 5 services                                                                                                                                                                                                                                                                                                     |
| Frontend never disables buttons by tier                                                                       | Client-side permission matrix                          | Removes duplicated rule-set-in-sync risk; demonstrates real server-side enforcement                                                                                                                                                                                                                                                              |
| Plaid disconnect = pause (`status=PAUSED`), not delete; genuine breakage repaired via Update Mode, not relink | Hard delete + fresh Link on reconnect                  | Plaid issues a new, unrelated `item_id` on every fresh link — hard delete was the direct cause of a real duplicate-data bug; pausing preserves the cursor, so resuming needs no relink at all. Update Mode repairs a genuinely broken connection (expired credentials, revoked consent) the same way — same Item, same cursor, no relink either. |
| WebSocket push for live category updates                                                                      | Client-side polling                                    | Categorization timing is variable and unknown in advance; push notifies the instant it's ready with zero wasted requests instead of polling too aggressively or too conservatively                                                                                                                                                               |
| Source-aware batching in categorization-service                                                               | One Claude call per transaction                        | Amortizes fixed prompt overhead across a batch instead of paying it per transaction; batch size and timing differ by source — immediate for user-triggered sources and accumulated for background sources                                                                                                                                        |
| Insight cache invalidation is lazy (read-time check)                                                          | Eager invalidate-on-write                              | A timing problem, not a volume one — nothing should call Claude until someone's actually about to see the result, no matter how many writes happened first; unrelated writes (a manual add, two separate Plaid syncs, a CSV import) each just record a cheap timestamp, and exactly one regeneration happens on the next real read               |
| `spend_summary` table pre-aggregated local aggregate                                                          | Cross-service `SUM` query on every budget check        | O(1) read regardless of transaction volume; eliminates hidden table-structure coupling and runtime dependency on `transaction-service`                                                                                                                                                                                                           |
| `spend_events` table idempotency ledger                                                                       | Trust SQS exactly-once                                 | SQS is at-least-once; a redelivered message without dedup double-counts spend and corrupts the aggregate — proven risk, not hypothetical                                                                                                                                                                                                         |
| `categorization-queue` grouped by `transactionId`                                                             | Group by `userId`                                      | A Claude failure for one transaction should never block categorization of unrelated transactions for the same user                                                                                                                                                                                                                               |
| `budget-events-queue` grouped by `userId+category`                                                            | Group by `userId` alone                                | Limits blast radius — a stuck GROCERIES message blocks only GROCERIES, not all budget events for that user; race condition risk on concurrent `spend_summary` writes mitigated by atomic Postgres upsert                                                                                                                                         |
| `budget-breach-queue` grouped by `userId+category`                                                            | Group by `userId` alone                                | Same blast-radius reasoning; `alert-service` idempotency check makes DLQ replay safe regardless of redelivery count                                                                                                                                                                                                                              |
| Alert deduplication in `alert-service`, not `budget-service`                                                  | Dedup at publish time in `budget-service`              | Deduplication is a notification concern, not a budget concern; `budget-service` should not know about alert history or channel preferences                                                                                                                                                                                                       |
| SNS `String.Array` filter policy on `notificationTypes`                                                       | Separate publish per channel                           | One publish reaches all matching subscribers; adding a new channel (PUSH) requires only a new SNS subscriber with a matching filter policy — zero changes to `alert-service`                                                                                                                                                                     |
| Reconciliation endpoint (recomputes `spend_summary`,`spend_events`)                                           | Rely solely on DLQ replay                              | DLQs don't catch "message silently never delivered". This is the data recovery mechanism for this service, independent of the queue's state                                                                                                                                                                                                      |
| `PendingTransactionRecoveryJob` daily at 2AM                                                                  | Lambda DLQ replay                                      | Simpler; recovery source is the `transactions` table (persistent, always available), not the DLQ message (ephemeral, may have been discarded); covers the scenario where the message was never delivered at all — a case DLQ replay cannot handle                                                                                                |
| No automated Lambda-based DLQ replay                                                                          | Lambda auto-replay on alarm                            | `PendingTransactionRecoveryJob` self-heals categorization failures; budget/alert DLQ failures require manual replay — acceptable at this scale, Lambda replay documented as the production-correct addition                                                                                                                                      |
| CloudFront in front of an HTTP-only ALB                                                                       | Custom Domain                                          | Avoided the cost and DNS complexity of a custom domain + ACM certificate purely to unblock HTTPS for a browser-facing frontend calling the API (CloudFront's default domain provides HTTPS termination and a certificate automatically)                                                                                                          |
| AWS ECS Fargate for Container Orchestration                                                                   | AWS EC2 + Docker Compose                               | AWS Fargate gave each service dedicated, independently-sized resources and removed host management entirely.                                                                                                                                                                                                                                     |
| Plaid sync: scheduled poll, not webhook                                                                       | Webhook (`SYNC_UPDATES_AVAILABLE`)                     | Webhook receipt/signature-verification just isn't worth building for a single Sandbox-linked Item — polling is simpler and sufficient at this scale                                                                                                                                                                                              |
| Shared database, service-owned tables                                                                         | Database or schema per service, with per-service roles | One instance is simpler and cheaper at this scale; no cross-service queries, joins or foreign keys exist, so moving to schemas and roles later is mechanical. The tradeoff is that the boundary is by convention, not enforced by Postgres                                                                                                       |
| Alert preferences in Postgres (`alert_preferences`)                                                           | DynamoDB                                               | Simpler for portfolio scope; preferences are simple key-value-per-user data with no relational structure — DynamoDB is the correct production target and is documented as a planned migration                                                                                                                                                    |
 
---

## 11. Known Limitations / Explicit Roadmap Items

- No automated Lambda-based DLQ replay — manual replay only, for the
  services/scenarios noted in Section 3.2. (CloudWatch alarms on DLQ depth
  are provisioned in CloudFormation and active.)


- No distributed tracing across the async hops.
  There is no single trace ID following
  one transaction through `transaction-service → categorization-queue → categorization-service →
  budget-events-queue → budget-service → budget-breach-queue → alert-service`.
  A real production system at this level of async fan-out would typically have OpenTelemetry
  or X-Ray correlating every hop under one trace.


- Shared database, table ownership by convention — not schema-per-service.
  All services share one Postgres database and one schema (`public`).
  Each table belongs to one service, with its own Flyway history per
  service, and no service queries another's tables, but nothing at the
  database level enforces that. The production path is a schema and a
  dedicated database role per service, so a cross-service read fails with
  `permission denied` instead of relying on code review. Because no
  cross-service joins or foreign keys exist, the migration is mechanical.
  Deferred deliberately: one instance is simpler and cheaper at this scale.


- No Resilience4j integration to standardize consistent resilience
  patterns between services — circuit breakers, consistent timeout
  policy, fallback behavior — applied uniformly rather than ad hoc per
  call site.


- Plaid integration is Sandbox-only, one linked Item (Institution) per user
  (`plaid_items.user_id UNIQUE`), poll-based rather
  than webhook-driven — explicitly scoped this way for a personal-use/demo
  feature rather than a general user-facing capability.


- Category list is a hand-maintained constant across 5 services + 1
  frontend file; a planned DynamoDB-backed shared source would collapse
  this to one place, with `useCategories()` already structured as the
  frontend-side migration seam.


- Alert preferences (notification channels, warning/exceeded toggles) are
  currently stored in Postgres (`alert_preferences`) alongside `alert-
  service`'s relational data (simpler for Portfolio scope); a planned migration
  would move this to DynamoDB instead, since preferences are simple key-value-per-user data
  with no relational structure, and a DynamoDB-backed store would put it on the same infrastructure pattern
  already planned for the shared category list above.


- Auth cookies are cross-site by construction (frontend on `vercel.app`,
  backend on `cloudfront.net`, no shared parent domain) and rely on
  `SameSite=None; Secure`. This works in regular Chrome/Edge, but fails in
  contexts that block third-party cookies outright — Safari, Firefox, and
  Chrome/Edge Incognito — since a correctly-configured `SameSite=None`
  cookie is necessary but no longer sufficient against those browsers'
  default third-party-cookie policies. A shared parent domain
  (`app.`/`api.` subdomains of one registered domain) would make the
  cookies first-party and resolve this uniformly; deferred as a follow-up
  since it requires new domain/DNS/certificate infrastructure and the
  primary demo path (in regular Chrome) is unaffected. See
  `SESSION-AUTHENTICATION.md` Section 9 for the full detail.

---

## 12. Report Service — Designed, Not Implemented

**This service was never built.** It's documented here deliberately,
not as a stub or a placeholder for future work described elsewhere, but
as the original design for a seventh service — automated monthly
financial reports — that was scoped during initial planning alongside
`alert-service`, then descoped in favor of actually building
`alert-service` rather than splitting effort across both. Kept here as
a design artifact in its own right: the architecture is complete and
reasoned through, even though no code exists for it.

**What it would do:** generate an AI-enriched PDF financial summary for
each user on the 1st of every month, store it in S3, and email a
download link via SES.

### 12.1 Why the PDF generation itself doesn't belong inside the service

The scheduling and data work — reading a month of transactions, calling
Claude for insights — is a natural fit for a **Spring Batch** job inside
`report-service` itself, running on a monthly `@Scheduled` cron. PDF
rendering is deliberately **not** done there, and handed off to a
separate AWS Lambda instead. The reasoning is a resource-shape mismatch,
not a preference:

- **CPU/memory intensive, but only once a month.** PDF rendering is a
  genuine spike — sizing an always-on ECS container for that peak means
  paying for that capacity 24/7 for a workload that's actually idle
  almost the entire month.
- **Lambda's cost model matches the actual usage pattern exactly.**
  Pay only for the seconds it runs, scales automatically if report
  volume ever grows, zero idle cost the rest of the month — the inverse
  of what an always-on container would cost for the same job.

This mirrors the same reasoning already applied elsewhere in this
project (see `ARCHITECTURE-DECISIONS.md` §1) — matching compute shape to
workload shape, rather than defaulting to "run everything in the same
place for consistency."

### 12.2 Division of responsibility

Lambda does exactly one thing: take a JSON payload, render it into a
PDF, upload it to S3, and return the key. Everything else — scheduling,
data access, AI calls, persistence, email, and serving the download —
stays in Spring Boot. That boundary is the actual design decision here,
not the individual technology choices:

| Responsibility          | Handled by                                              |
|-------------------------|---------------------------------------------------------|
| Schedule the job        | Spring Batch, monthly `@Scheduled` cron                 |
| Read transactions       | Spring Batch `ItemReader` → `transaction-service`       |
| Generate AI insights    | Spring Batch `ItemProcessor` → `insight-service`/Claude |
| Generate the PDF        | AWS Lambda (`generatePdfReport`)                        |
| Store the PDF file      | Lambda → S3                                             |
| Save the report record  | Spring Batch `ItemWriter` → PostgreSQL                  |
| Email the report link   | Spring Boot `SesEmailService` → AWS SES                 |
| Serve the download link | Spring Boot controller → S3 pre-signed URL              |

### 12.3 Download flow

`report-service` never stores or serves the PDF file directly. `GET
/api/reports/{id}/download` looks up the report's S3 key from
PostgreSQL and generates a **fresh pre-signed URL on demand**, rather
than persisting a long-lived public link — the same "don't hand out a
permanent credential when a short-lived one does the job" instinct
already applied to this project's actual auth design (§7), just applied
here to object storage access instead of a session.

### 12.4 What would need to actually change to build this

Worth being explicit about the gap between "designed" and "built,"
since it's a real one: this needs an actual `report-service` (its own
database, its own deployment pipeline, matching the existing five services'
pattern), a real Lambda function and its own IAM role scoped to
S3 write access only, an S3 bucket with a lifecycle policy for report
retention, and SES sending configured for this use case specifically
(distinct from the transactional alert emails `alert-service` already
sends). None of that exists yet — this section is the blueprint for
that work, not a description of something running today.
 