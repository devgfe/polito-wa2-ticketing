# M4a – Group 1

## 1. Scope

| Requirement | What we deliver | Decided in |
|---|---|---|
| Correlation ids on every hop | One identifier per user action, generated at the gateway, returned to the client, logged by every service, forwarded on every call, message and job, and stored with the order and the payment | [ADR-0009](../adr/0009-correlation-ids.md) |
| Payment saga designed | The purchase as a saga orchestrated by Inventory & orders: states, deadlines, authorisation before capture, compensations, messages, webhooks, reconciliation | [ADR-0010](../adr/0010-payment-saga.md) |
| Saga reviewed against the reference design | The comparison in §4 | this document |

Messages are part of every hop, and the saga depends on them. This milestone therefore also implements the messaging that ADR-0004 decided but no service has yet: RabbitMQ, the envelope, outbox and inbox ([ADR-0008](../adr/0008-messaging.md)). M4b then builds the saga on it.

The decisions of this milestone also change three earlier ADRs:

| ADR | Change |
|---|---|
| [ADR-0003](../adr/0003-overselling-prevention.md) | An ORDERED seat goes back to FREE also when the payment window of its order expires |
| [ADR-0004](../adr/0004-sync-vs-async.md) | The messages of the saga (`payment.authorized`, `payment.voided`, the commands `payment.capture` and `payment.void`); the retry of `createOrder` checks the payment window; reference to ADR-0008 |
| [ADR-0005](../adr/0005-payment-flow.md) | Authorisation, then capture after the order is confirmed; the payment window belongs to the order and is sent in `createPayment` |

## 2. Correlation ids

Every hop of the platform, and how the identifier crosses it:

| Hop | How the identifier crosses it | In M4a |
|---|---|---|
| Client → gateway | `X-Correlation-Id`, kept if it is a UUID, otherwise generated | yes |
| Gateway → Catalogue, Inventory & orders, Ticketing, Payments (webhook) | `X-Correlation-Id` header | yes |
| Inventory & orders → Payments (`createPayment`) | `X-Correlation-Id` header, stored as `psp_operation.correlation_id` | header yes; column with `createPayment` in M4b |
| Response to the client | `X-Correlation-Id` header and `correlationId` in problem documents | yes |
| Order | `orders.correlation_id`, written by `createOrder` | yes |
| Outbox → broker → consumer | `correlationId` and `causationId` in the envelope and in the `outbox` table | yes, in Inventory & orders and Payments |
| Jobs | a new identifier per run; the identifier of the order when the job acts on one | yes, for the jobs of Inventory & orders |
| Payments → PayPal | logged before and after each call | M4b, with the sandbox |
| PayPal webhook → Payments | the identifier of the payment, found from the PayPal ids | M4b, with the sandbox |
| Catalogue → Inventory & orders, Ticketing; Ticketing → Notifications | envelope, as above | with those flows, after M4b |

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant GW as API gateway
    participant INV as Inventory & orders
    participant MQ as Broker
    participant PAY as Payments

    C->>GW: POST /orders/70412/cancellation
    GW->>GW: no X-Correlation-Id: generates 3c9f…
    GW->>INV: X-Correlation-Id: 3c9f…
    INV->>INV: order CANCELLED + outbox row (correlation_id 3c9f…)
    INV-->>GW: 201, X-Correlation-Id: 3c9f…
    GW-->>C: 201, X-Correlation-Id: 3c9f…
    INV->>MQ: order.cancelled (correlationId 3c9f…, causationId 3c9f…)
    MQ->>PAY: order.cancelled
    PAY->>PAY: inbox, logs with correlation_id 3c9f…
```

## 3. Payment saga

The full design is in [ADR-0010](../adr/0010-payment-saga.md). In short:

- **Inventory & orders orchestrates**, and the order is the state of the saga: `saga_state`, `saga_deadline` and `saga_attempts` in `orders`. The `status` of the API does not change.
- **The PayPal order is authorised, not captured, on approval.** Inventory & orders confirms the order and only then asks for the capture. The capture is the point of no return: every failure before it ends with a free void, never with a refund.
- **Every waiting state has a deadline.** The payment window (15 minutes from the order) belongs to the order and is sent to Payments as `expiresAt`. `PaymentDeadlineJob` closes the orders whose window expired and sends again the commands that got no answer.
- **Every handler checks the state first**, so duplicated, late and early events never take a wrong step. The inbox removes the duplicates (ADR-0008).
- **Webhooks** are verified, recorded, answered at once and processed by a job. A **reconciliation** job compares Payments with PayPal and repairs what a lost webhook left behind.

```mermaid
stateDiagram-v2
    [*] --> CREATED : createOrder
    CREATED --> PENDING_PAYMENT : link of the payment stored
    CREATED --> CONFIRMED : payment.authorized
    PENDING_PAYMENT --> CONFIRMED : payment.authorized
    CREATED --> COMPENSATING : payment window expired
    PENDING_PAYMENT --> COMPENSATING : payment window expired
    CREATED --> FAILED : payment.failed
    PENDING_PAYMENT --> FAILED : payment.failed
    CONFIRMED --> COMPLETED : payment.captured
    CONFIRMED --> FAILED : payment.failed
    COMPENSATING --> FAILED : payment.voided
    COMPLETED --> [*]
    FAILED --> [*]
```

## 4. Review against the reference design

| Reference design | Our design | Where |
|---|---|---|
| A business transaction split into local transactions, each with a compensation | Nine steps, a compensation for every step before the capture | ADR-0010, Steps and compensations |
| Orchestration for the purchase, choreography for the short reactions after it | Inventory & orders orchestrates; `order.paid`, `tickets.issued` and `order.cancelled` stay choreographed | ADR-0010, The purchase is a saga orchestrated by Inventory & orders |
| The orchestrator is the order state machine extended with the states created, pending-payment, confirmed, compensating, completed, failed, persisted with the order | `orders.saga_state` with these six states, kept consistent with `status` by a CHECK | ADR-0010, States of the saga |
| Every transition committed together with its outgoing command (outbox) | Yes, except the step after the synchronous `createPayment` (see §5) | ADR-0010, `createOrder` with the saga; ADR-0008, Outbox |
| Every waiting state has a deadline; when it passes, the step is retried or compensated | `saga_deadline` and `PaymentDeadlineJob` | ADR-0010, The deadline job |
| The capture is the pivot: authorise first, void before the pivot, refund only after it | `intent = AUTHORIZE`, capture only from CONFIRMED | ADR-0010, Authorisation first, capture after the order is confirmed |
| An idempotency key on every call to the provider | `PayPal-Request-Id` derived from payment and operation | ADR-0010, How Payments handles commands and PayPal |
| An inbox on every receiving side | `inbox` in every consumer, `webhook_inbox` in Payments | ADR-0008, Inbox; ADR-0010, PayPal webhooks |
| Webhooks: verify the signature on the raw body, reject old deliveries, record, answer at once, process later | The same five stages, with the certificate signature of PayPal | ADR-0010, PayPal webhooks |
| Events out of order handled by checks on the state; events that arrive too early retried | The table of handlers of Inventory & orders | ADR-0010, How Inventory & orders handles the events of Payments |
| Reconciliation with the provider, which is the reference for money | Job of Payments every 10 minutes, four cases | ADR-0010, Reconciliation |
| The correlation id spans every step of the saga | Stored with order and payment, carried by every message | ADR-0009 |
| A metric per saga state and the age of the oldest unfinished saga | Exposed by Inventory & orders | ADR-0010, Observability |
| Money in minor units; no card data in the platform | Already decided: cents in the database, payment on the PayPal page | ADR-0005 |

## 5. Differences from the reference design

| Reference design | Ours | Why |
|---|---|---|
| The seat hold is a key with a time to live in a cache | The hold is the HELD state of the seat, with `expires_at`, in PostgreSQL | One table is both the hold and the arbiter of the sale, and a hold locks one row (ADR-0006). The compensation is the same: the hold expires by itself |
| Every transition of the orchestrator sends its command through the outbox | `createPayment` is a synchronous call | The response of `createOrder` must contain the PayPal link (ADR-0004). A crash after the call leaves the order CREATED: the retry of the client or the deadline completes it, and `createPayment` is idempotent per order (ADR-0005) |
| Webhooks signed with an HMAC | PayPal signs with a certificate | It is the scheme of PayPal. The rules stay the same: raw body, time window, deduplication by event id |
| A card provider with a 3-D Secure challenge as the asynchronous interruption | The approval on the PayPal page | Same role: the saga waits in PENDING_PAYMENT and the outcome arrives as a webhook |

## 6. Plan

### Pull requests

| PR | Branch | Content |
|---|---|---|
| 1 | `docs/m4a-design` | ADR-0008, ADR-0009, ADR-0010, changes to ADR-0003, ADR-0004, ADR-0005, this document |
| 2 | `feat/m4a-contracts` | OpenAPI changes and message schemas (tasks C1–C4) |
| 3 | `feat/correlation-ids` | Tasks K1–K8 |
| 4 | `feat/messaging` | Tasks M1–M8 |

PR 2 depends on PR 1, and PRs 3 and 4 depend on PR 2. PRs 3 and 4 can be developed in parallel: they meet only in the identifiers that the outbox reads from the context: task M4 reads the MDC that task K2 fills.

### Contracts

| # | Task | Done when |
|---|---|---|
| C1 | All four OpenAPI documents: `X-Correlation-Id` as optional request header and as response header, `correlationId` in `Problem` | Catalogue 0.3.0, Inventory & orders 0.5.0, Ticketing 0.3.0; the OpenAPI check passes |
| C2 | Payments: `expiresAt` required in `PaymentInput`, `VOIDED` in `PaymentStatus`, `PAYMENT_DECLINED` and `PAYMENT_EXPIRED` as failure reasons | Payments 0.2.0 (breaking, its only client is Inventory & orders) |
| C3 | `contracts/messages/`: JSON Schema of the envelope and of `order.cancelled`, `order.paid`, `payment.capture`, `payment.void`, `payment.authorized`, `payment.captured`, `payment.voided`, `payment.failed`, each with an example | One schema and one example per type, version 1 |
| C4 | CI job that validates every example against its schema | The job fails on an example that does not match |

### Correlation ids

| # | Service | Task | Done when |
|---|---|---|---|
| K1 | all | Structured logs: JSON in Docker, readable text locally (`logging.structured.format.console` in Kotlin, JSON layer of `tracing-subscriber` in Rust) | `docker compose logs` shows one JSON object per record, with `correlation_id` |
| K2 | Gateway, Inventory & orders, Payments, Notifications | Servlet filter: reads or generates the identifier, MDC, response header | Unit tests: valid UUID kept, missing or invalid replaced, header in the response |
| K3 | Catalogue, Ticketing | `SetRequestIdLayer`, `PropagateRequestIdLayer` and `TraceLayer` with `x-correlation-id` | Same tests as K2 |
| K4 | all | `correlationId` in every problem document | Tests of the error handlers |
| K5 | Inventory & orders | Interceptor of the `RestClient` of Payments that forwards the header | Integration test with a stub of Payments that checks the header |
| K6 | Inventory & orders | Migration `orders.correlation_id`, written by `createOrder`; a retry logs `order_correlation_id` | Integration test of `createOrder` |
| K7 | Inventory & orders | `ExpiredHoldsJob` and `ExpiredKeysJob` start each run with a new identifier | Test of the jobs |
| K8 | e2e | The tests check `X-Correlation-Id` in responses and problem documents; `run.sh` checks that one request is logged with the same identifier by the gateway and by the service | The e2e run passes |

### Messaging

| # | Service | Task | Done when |
|---|---|---|---|
| M1 | infrastructure | RabbitMQ in `docker-compose.yaml` (quorum queues, management console), with healthcheck; services that publish or consume depend on it | `docker compose up` starts it healthy; the README lists its ports |
| M2 | Inventory & orders, Payments | Migrations `outbox` and `inbox` | Flyway applies them; the logical schemas in the READMEs are updated |
| M3 | Inventory & orders, Payments | Declaration of exchanges, queues, dead-letter queues and bindings at startup | The management console shows them after a start from scratch |
| M4 | Inventory & orders | Port `Outbox`, adapter that builds the envelope with the identifiers of the context | Unit test: the envelope has every field, with the identifiers of the request |
| M5 | Inventory & orders | `OutboxRelayJob` (every 500 ms, 100 rows, `SKIP LOCKED`, publisher confirms) and cleanup job | Integration test with RabbitMQ in Testcontainers: a row is published once, then marked; with the broker stopped, the row waits and is published when it comes back |
| M6 | Inventory & orders | `cancelOrder` writes `order.cancelled` in the outbox, in its transaction | Integration test: a cancelled order has its row; a rolled-back cancellation has none |
| M7 | Payments | Consumer of `order.cancelled`: inbox, MDC from the envelope, retries and dead-letter queue. The refund itself comes with the sandbox in M4b | Integration test: the same message delivered twice is applied once; a message that always fails ends in the dead-letter queue; the records carry the `correlationId` of the envelope |
| M8 | e2e | `e2e/test-data.sql` gets a PAID order, since no order can be paid before M4b. The test cancels it through the gateway, and `run.sh` checks that Payments logs `order.cancelled` with the identifier of the request | The e2e run passes |

Catalogue, Ticketing and Notifications get the same messaging pieces when their flows are built (copies of the catalogue, ticket issuance, e-mails). The envelope and the schemas of C3 are already shared, so nothing has to be decided again.

## 7. Left to M4b

The implementation of ADR-0010:

- migrations: `saga_state`, `saga_deadline`, `saga_attempts` in `orders`; `psp_operation.correlation_id`, `webhook_inbox` and the status `VOIDED` in Payments;
- `createOrder` in three steps around `createPayment`, and the retry that continues an order still CREATED;
- `PaymentDeadlineJob` and the handlers of the events of Payments in Inventory & orders;
- in Payments: `createPayment` with the PayPal sandbox (`intent = AUTHORIZE`), the webhook pipeline with signature verification, the commands capture and void, the refund on `order.cancelled`, the reconciliation job;
- the metrics of the saga;
- the tests of the scenarios of ADR-0010: purchase completed, approval after the window, duplicated and reordered events, capture without answer, PayPal unavailable.
