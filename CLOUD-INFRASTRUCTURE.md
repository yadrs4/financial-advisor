# Financial Advisor — Cloud Infrastructure & Deployment Architecture

## Overview

Financial Advisor is an AI-powered personal finance platform built as six independently deployable microservices, running on AWS ECS Fargate behind a CloudFront-fronted Application Load Balancer, with infrastructure fully defined as CloudFormation. The system demonstrates event-driven microservices communication, container orchestration, edge security, and CI/CD automation across two source repositories.

- **Frontend:** React + TypeScript (Vite), deployed to Vercel
- **Backend:** Six Spring Boot 4.x microservices on ECS Fargate
- **Infrastructure:** AWS (ECS, RDS, ElastiCache, SQS, SNS, CloudFront, ALB), fully CloudFormation-managed

---

## 1. Microservices

| Service                | Port | Stack                         | Responsibility                                                                     |
|------------------------|------|-------------------------------|------------------------------------------------------------------------------------|
| gateway-service        | 8080 | WebFlux, Spring Cloud Gateway | Public entry point, JWT auth, request routing, CORS, origin verification           |
| transaction-service    | 8081 | WebFlux + R2DBC               | Transaction CRUD, Plaid sync, WebSocket push for live category updates             |
| categorization-service | 8082 | MVC + AWS SDK v2              | AI-based transaction categorization via Claude API, consumes SQS                   |
| budget-service         | 8083 | MVC + JPA                     | Budget tracking, spend aggregation, breach detection                               |
| alert-service          | 8084 | MVC + JPA                     | Alert deduplication and delivery via SNS                                           |
| insight-service        | 8085 | WebFlux                       | AI-generated spending insights, fan-out aggregation across services (private repo) |

All services are independently containerized, independently deployable, and communicate over private DNS (AWS Cloud Map) rather than hardcoded addresses.

---

## 2. Network Architecture

<img src="./diagrams/06-deployment-diagram.svg" alt="Deployment architecture diagram" style="height: 100%;width: 100%">

```
Internet
   │
   ▼
CloudFront (HTTPS termination, origin-verify header injection)
   │  HTTP, restricted to CloudFront IP ranges via managed prefix list
   │  (this hop stays within AWS's own network, not the public internet)
   ▼
Application Load Balancer (public subnets)
   │
   ▼
gateway-service (ECS Fargate task, awsvpc networking)
   │  Cloud Map private DNS: <service>.financial-advisor.local
   ├──► transaction-service
   ├──► categorization-service
   ├──► budget-service
   ├──► alert-service
   └──► insight-service
```

- **VPC:** single VPC, two public subnets across two AZs (no NAT gateway — all ECS tasks assign public IPs directly, kept simple and cost-conscious for this scale)
- **Service discovery:** AWS Cloud Map private DNS namespace (`financial-advisor.local`) — every service resolves every other service by name, not IP or legacy container-name conventions
- **Security groups:** layered — ALB accepts only CloudFront's published IP ranges; ECS tasks accept only ALB + inter-service traffic; RDS/ElastiCache accept only the ECS tasks' security group
- **TLS termination:** CloudFront holds the certificate and terminates HTTPS at the edge — the CloudFront → ALB hop that follows travels as plain HTTP, but entirely within AWS's own network rather than over the public internet, which is why the ALB itself needs no certificate of its own
---

## 3. Compute — ECS Fargate

Each service runs as its own `AWS::ECS::Service` + `AWS::ECS::TaskDefinition`, independently scalable and independently deployable. Fargate was chosen over EC2-backed ECS specifically to eliminate host-level operational burden (patching, capacity planning, memory contention across co-located containers) that an earlier EC2 + Docker Compose iteration of this project encountered.

- **Task-level IAM separation:** each task has both an `ExecutionRole` (ECR pull, CloudWatch Logs, SSM parameter resolution) and a `TaskRole` (application-level AWS permissions — SQS send/receive, SNS publish), following least-privilege separation between "what the platform needs" and "what the app needs"
- **Configuration:** secrets and environment-specific values are injected via SSM Parameter Store, referenced in each task definition's `Secrets:` block — nothing sensitive is baked into images or committed to source
- **Logging:** each service ships stdout/stderr to its own CloudWatch Logs group (`/financial-advisor/<service>`) via the native `awslogs` driver

---

## 4. Data & Messaging Layer

| Component          | Purpose                                                                                                                                          |
|--------------------|--------------------------------------------------------------------------------------------------------------------------------------------------|
| RDS PostgreSQL     | Primary datastore, one logical schema per service via Flyway-managed migrations, SSL-enforced connections                                        |
| ElastiCache Redis  | Caching (insight aggregation results) and session-adjacent data for gateway-service                                                              |
| SQS FIFO queues    | `categorization-queue` (grouped by transactionId), `budget-events-queue` / `budget-breach-queue` (grouped by userId + category — see note below) |
| SQS standard queue | `insight-touch-queue` — async insight regeneration trigger                                                                                       |
| SNS topic          | Budget alert fan-out, filtered by `notificationTypes` message attribute, delivered via confirmed email subscription                              |

FIFO message-group strategy was a deliberate design choice: transaction-scoped grouping for categorization (isolates failures per transaction) versus **userId + category** scoped grouping for budget events and breach alerts, which guarantees sequential, correctly-ordered threshold evaluation per user *per category*, without letting one stuck message block a user's unrelated categories.

---

## 5. Edge Security — CloudFront + Defense in Depth

The public-facing API is protected by three independent, layered controls:

1. **Network layer:** the ALB's security group only accepts inbound traffic from CloudFront's AWS-managed origin-facing prefix list — direct requests to the ALB's DNS name are refused at the network level, not just rejected by the application
2. **Origin-verification layer:** CloudFront injects a shared-secret header (`X-Origin-Verify`) on every request to the origin; gateway-service rejects any request lacking a matching header before it reaches routing or auth logic — defends against someone bypassing CloudFront by hitting the ALB directly with a spoofed source IP
3. **Application auth layer:** gateway-service's `JwtAuthFilter` validates the JWT from an `httpOnly` cookie (`fa_token`) — and injects `X-User-Id`/`X-User-Type` headers for downstream services to trust, rather than each service re-parsing JWTs independently. 
The cookie attaches automatically to the WebSocket handshake too. Full cookie/CSRF flow in `SESSION-AUTHENTICATION.md`.

CloudFront also serves as the HTTPS termination point in front of an HTTP-only ALB — avoiding the cost/complexity of a custom domain + ACM certificate for the backend API, since CloudFront's own `*.cloudfront.net` domain gets a certificate automatically.

---

## 6. CORS Design

Both gateway-service and transaction-service (the only service with a browser-facing WebSocket endpoint) enforce CORS via environment-driven allowed-origin configuration — **no default fallback value**, so a missing configuration fails the service at startup rather than silently permitting an unintended origin. Production and local development read from different property files (`application.yml` for local default, `application-prod.yml` sourced from an SSM-backed environment variable), guaranteeing production never accidentally allows `localhost` origins.

---

## 7. Real-Time Updates — WebSocket Architecture

`transaction-service` exposes `/ws/category-updates`, a per-user WebSocket connection that pushes live category-update notifications once AI categorization completes asynchronously. Key design points:

- **Custom WebFilter (`WebSocketUserIdFilter`)** bridges the gateway-injected `X-User-Id` header into the WebFlux `WebSession`, which `HandshakeWebSocketService.setSessionAttributePredicate` then copies into the resulting `WebSocketSession` — necessary because gateway-injected headers aren't otherwise visible inside the upgraded WebSocket session

- **Per-user reactive sinks** (`Sinks.Many`) hold live connections in a `ConcurrentHashMap`, allowing `categorization-service`'s completion callback to push directly to the correct user's active session (or silently no-op if the user has no live connection)

- **Heartbeat:** periodic WebSocket ping frames keep the connection alive through the ALB's idle-timeout window during quiet periods between real updates

- **Frontend reconnect:** a bounded reconnect strategy (fixed retry delay, with teardown-cancellation to prevent runaway retries) re-establishes the connection after legitimate drops — network blips, deploys, device sleep/wake — without amplifying a persistent failure into a retry storm

---

## 8. CloudFormation Stack Structure

Infrastructure is fully defined as code across independently deployable stacks:

| Stack                  | Owns                                                                     |
|------------------------|--------------------------------------------------------------------------|
| `network-stack`        | VPC, subnets, routing, RDS/Redis security groups                         |
| `database-stack`       | RDS PostgreSQL instance                                                  |
| `cache-stack`          | ElastiCache Redis cluster                                                |
| `messaging-stack`      | SQS queues + DLQs, SNS topic and subscription                            |
| `ecr-stack`            | ECR repositories, one per service, with image-count lifecycle policies   |
| `ssm-parameters-stack` | SSM parameter definitions (values managed via console post-creation)     |
| `ecs-cluster-stack`    | ECS cluster, Cloud Map namespace, ALB, shared IAM roles, security groups |
| `ecs-services-stack`   | Task definitions and services for all six microservices                  |
| `cloudfront-stack`     | CloudFront distribution, origin-verify secret configuration              |
| `monitoring-stack`     | CloudWatch alarms on DLQ depth                                           |

**Bootstrap ordering note:** `ecs-services-stack` uses a `DesiredCount` parameter (default `0`) specifically to avoid a chicken-and-egg dependency on real container images existing in ECR at first stack creation — the stack provisions the service skeleton, then the CI/CD pipeline populates real images and the services are scaled up deliberately once images exist.

---

## 9. CI/CD Pipeline

**Two-repository model:** application code (five services) lives in a public-facing app repository; `insight-service` and all deployment infrastructure live in a private deploy repository, reflecting a deliberate choice to keep one service's implementation proprietary while open-sourcing the rest.

**Pipeline architecture:** a single reusable GitHub Actions workflow (`deploy-service.yml`, triggered via `workflow_call`) encapsulates the build-and-deploy logic once. Six thin per-service workflows each call it with a specific service name, enabling independent deploys (change and redeploy just `alert-service` without touching the other five). A seventh orchestrator workflow fires all six in parallel for full-stack deploys.

**Per-deploy sequence:**
1. Checkout both repositories, capture each repo's own commit SHA independently (since app-repo services and the deploy-repo-hosted `insight-service` need to be tagged against their *actual* source commit, not a shared/ambiguous SHA)
2. Build and push a Docker image to ECR, tagged with the real commit SHA — never a mutable tag like `latest`, ensuring every deployed image is traceable to an exact commit and safely rollback-able
3. Fetch the current live ECS task definition, patch only the image field via `jq`, register a new revision
4. Update the ECS service to the new revision with `--force-new-deployment`
5. Wait for service stabilization, surfacing failures directly in the pipeline run

**IAM for CI:** a dedicated, narrowly-scoped IAM user (not the AWS root account) holds long-lived credentials in GitHub Secrets, permissioned only for ECR push and the specific ECS actions the deploy step needs (`DescribeTaskDefinition`, `RegisterTaskDefinition`, `UpdateService`, plus `iam:PassRole` scoped to just the two ECS roles) — no broader account access.

---

## 10. Frontend Deployment

The React/Vite frontend deploys to Vercel, configured with:
- SPA rewrite rule (`vercel.json`) so client-side routes resolve correctly on direct navigation/refresh, not just in-app navigation
- Environment variables pointing at the CloudFront domain for both REST (`VITE_API_BASE_URL`) and WebSocket (`VITE_WS_BASE_URL`, using `wss://`) traffic — never the raw ALB address, since only the CloudFront path satisfies both HTTPS (browser mixed-content requirements) and the origin-verify security layer

---

## 11. Key Architectural Decisions & Rationale

- **ECS Fargate over EC2 + Docker Compose:** the project's original deployment ran six JVMs on a single EC2 host, which surfaced real memory-contention and operational-burden problems (host patching, manual capacity tuning, single point of failure for all six services). Migrating to Fargate gave each service dedicated, independently-sized resources and removed host management entirely.
- **CloudFront in front of an HTTP-only ALB:** avoided the cost and DNS complexity of a custom domain + ACM certificate purely to unblock HTTPS for a browser-facing frontend calling the API — CloudFront's default domain provides HTTPS termination for free.
- **Immutable, SHA-based image tagging over `latest`:** every deployment is traceable to an exact source commit, and rollback is a matter of re-pointing a task definition at a known-good previous tag rather than hoping a mutable tag still points at what it used to.
- **Environment-driven CORS configuration with no silent fallback:** a configuration gap fails loudly at service startup rather than silently defaulting to a permissive or incorrect origin in production.