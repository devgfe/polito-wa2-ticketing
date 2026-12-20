# M4a – Group 1

## 1. Scope

| Requirement | What we deliver | Decided in |
|---|---|---|
| Correlation ids on every hop | One identifier per user action: generated at the gateway, returned to the client, logged by the services that handle requests, forwarded on the calls between services and given to every job run. Messages and stored orders carry it from M4b, when they exist | [ADR-0009](../adr/0009-correlation-ids.md) |
| Payment saga designed | The purchase as a saga orchestrated by Inventory & orders: states, deadlines, authorisation before capture, compensations, messages, webhooks, reconciliation | [ADR-0010](../adr/0010-payment-saga.md) |
| Saga reviewed against the reference design | The comparison in §4 | this document |

Messages are part of every hop, and the saga depends on them. This milestone designs the messaging that ADR-0004 decided but no service has yet: RabbitMQ, the envelope, outbox and inbox ([ADR-0008](../adr/0008-messaging.md)). M4b implements it, together with the saga that uses it.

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
| Client → gateway | `X-Request-Id`, kept if it is a UUID, otherwise generated | yes |
| Gateway → Catalogue, Inventory & orders | `X-Request-Id` header | yes |
| Gateway → Ticketing, Payments (webhook) | `X-Request-Id` header | not yet: Payments in M4b, with the webhook; Ticketing when its endpoints are built, after M4b |
| Inventory & orders → Payments (`createPayment`) | `X-Request-Id` header, stored as `psp_operation.correlation_id` | header sent; read and stored by Payments in M4b |
| Response to the client | `X-Request-Id` header and `correlationId` in problem documents | yes |
| Order | `orders.correlation_id`, written by `createOrder` | M4b, with the saga |
| Outbox → broker → consumer | `correlationId` and `causationId` in the envelope and in the `outbox` table | M4b, with the messaging |
| Jobs | a new identifier per run; the identifier of the order when the job acts on one | new identifier: yes, for the jobs of Inventory & orders; identifier of the order: M4b, with `PaymentDeadlineJob` |
| Payments → PayPal | logged before and after each call | M4b, with the sandbox |
| PayPal webhook → Payments | the identifier of the payment, found from the PayPal ids | M4b, with the sandbox |
| Catalogue → Inventory & orders, Ticketing; Ticketing → Notifications | envelope, as above | with those flows, after M4b |

The cancellation of a paid order, through every hop. The part after the response (outbox, broker, Payments) comes with the messaging in M4b:

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant GW as API gateway
    participant INV as Inventory & orders
    participant MQ as Broker
    participant PAY as Payments

    C->>GW: POST /orders/70412/cancellation
    GW->>GW: no X-Request-Id: generates 3c9f…
    GW->>INV: X-Request-Id: 3c9f…
    INV->>INV: order CANCELLED + outbox row (correlation_id 3c9f…)
    INV-->>GW: 201, X-Request-Id: 3c9f…
    GW-->>C: 201, X-Request-Id: 3c9f…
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

## 6. Left to M4b

The messaging of ADR-0008, which the saga needs:

- RabbitMQ in `docker-compose.yaml`, with the exchanges, queues and dead-letter queues;
- `outbox` and `inbox` in Inventory & orders and Payments, with the relay and the cleanup jobs;
- the JSON Schemas of the messages in `contracts/messages/`, with an example each, validated in CI.

The correlation ids of ADR-0009 that need the saga, the messaging or new endpoints:

- `orders.correlation_id`, written by `createOrder`, and the retry logged with `order_correlation_id`;
- `correlationId` and `causationId` in the envelope;
- the identifier in Payments and Ticketing, with their endpoints and their OpenAPI documents.

The implementation of ADR-0010:

- the Payments API: `expiresAt` required in `PaymentInput`, `VOIDED` among the states of a payment, `PAYMENT_DECLINED` and `PAYMENT_EXPIRED` as failure reasons;
- migrations: `saga_state`, `saga_deadline`, `saga_attempts` in `orders`; `psp_operation.correlation_id`, `webhook_inbox` and the status `VOIDED` in Payments;
- `createOrder` in three steps around `createPayment`, and the retry that continues an order still CREATED;
- `PaymentDeadlineJob` and the handlers of the events of Payments in Inventory & orders;
- in Payments: `createPayment` with the PayPal sandbox (`intent = AUTHORIZE`), the webhook pipeline with signature verification, the commands capture and void, the refund on `order.cancelled`, the reconciliation job;
- the metrics of the saga;
- the tests of the scenarios of ADR-0010: purchase completed, approval after the window, duplicated and reordered events, capture without answer, PayPal unavailable.
