# ADR-0010: Payment saga

## Context
A purchase changes data in three places that share no transaction: the database of Inventory & orders (seats and order), the database of Payments (payment) and PayPal (the money). No protocol can commit the three together: PayPal offers no way to prepare an operation and confirm it later together with our databases. A coordinator that kept the seats locked while waiting for the others would also block the sale every time one of them is slow or unreachable.

What is already decided:

- seats and orders live in one service and one database, so the sale of a seat is decided by one local transaction (ADR-0001, ADR-0003);
- `createOrder` and `createPayment` are idempotent, and a payment is never recorded twice for the same order (ADR-0005);
- `createPayment` is synchronous, and everything after it is asynchronous (ADR-0004), through outbox and inbox (ADR-0008).

What is still missing:

- **who drives the purchase** after `createOrder`, and where the current step of each purchase is stored;
- **the last check before the money moves.** Today Payments captures as soon as PayPal reports the approval (ADR-0005), so Inventory & orders sees the payment only after the money has been taken. If the order can no longer be completed at that point (its payment window expired while the customer was on PayPal, or the amount does not match), the only way back is a refund: it costs fees, takes days, and the customer sees money taken and returned for a purchase that never happened;
- **a deadline for every waiting step.** Today the time a customer can keep seats without paying is the expiry of the payment, decided by Payments (ADR-0005). If Payments never reported the outcome (a lost message, a worker down), the order would stay PENDING with its seats ORDERED, and nothing in Inventory & orders would notice;
- **how late, duplicated or reordered events are handled** by the order (PayPal webhooks, messages of Payments).

## Decision

### The purchase is a saga orchestrated by Inventory & orders
The purchase is split into local transactions, each in one system, and every step before the money moves has a compensating action that cancels its effect if a later step fails. **Inventory & orders drives the steps**: it sends commands to Payments and reacts to its events. The reactions after the purchase stay choreographed, as in ADR-0004: Ticketing reacts to `order.paid`, Notifications to `tickets.issued`, and Payments, Ticketing and Notifications to `order.cancelled`.

**The order is the state of the saga.** Three columns are added to `orders`:

- `saga_state`: the step the purchase is in;
- `saga_deadline`: until when that step may wait, null in the final states;
- `saga_attempts`: how many times the current command was sent.

Every transition is one local transaction. It changes these columns and, if it has an effect outside the service, writes its command or event in the outbox in the same transaction. A replica that crashes leaves the state committed. The deadline job then picks it up and sends the pending command again, and every receiver is idempotent (ADR-0008).

### Authorisation first, capture after the order is confirmed
The PayPal order is created with `intent = AUTHORIZE` instead of `CAPTURE`. The four operations differ in whether money moves:

| Operation | Effect | Cost |
|---|---|---|
| Authorise | The amount is reserved on the payer's account. No money moves | — |
| Void | Cancels an authorisation | Immediate and free |
| Capture | Moves the reserved money | — |
| Refund | Gives back captured money, as a new operation | Fees, days before the money is back |

The capture is the **point of no return** of the saga: before it, every step can be undone for free; after it, money can only be given back with a refund. Every check that may still reject the purchase is therefore done by Inventory & orders **before** asking for the capture. After the capture, the remaining steps cannot reject anything, and they are retried until they succeed. The status `AUTHORIZED`, already in the schema and the API of Payments, is the state of a payment between the two.

### Steps and compensations

| # | Step | Service | Local transaction | Compensation |
|---|---|---|---|---|
| 1 | Hold the seats | Inventory & orders | seats FREE → HELD (ADR-0006) | the hold expires, or the customer releases it |
| 2 | Create the order | Inventory & orders | order PENDING, seats HELD → ORDERED, `saga_state` CREATED | order FAILED, seats FREE |
| 3 | Create the payment | Payments, PayPal | payment INITIATED → CREATED, PayPal order with `intent = AUTHORIZE`; then, in Inventory & orders, the link is stored and `saga_state` becomes PENDING_PAYMENT | payment VOIDED: the PayPal order is never authorised and expires on its own |
| 4 | Approval | PayPal | the customer approves on the PayPal page | — |
| 5 | Authorise | Payments, PayPal | payment AUTHORIZED, event `payment.authorized` | void the authorisation |
| 6 | Confirm the order | Inventory & orders | `saga_state` CONFIRMED, command `payment.capture` | order FAILED, seats FREE, command `payment.void` |
| 7 | **Capture** | Payments, PayPal | payment CAPTURED, event `payment.captured` | none: from here the saga only goes forward |
| 8 | Complete the order | Inventory & orders | order PAID, seats ORDERED → SOLD, `saga_state` COMPLETED, event `order.paid` | none. A cancellation within the refund window is a new action with its refund (ADR-0005) |
| 9 | Tickets and e-mail | Ticketing, Notifications | Ticketing issues the tickets on `order.paid`, Notifications sends the e-mail on `tickets.issued` | none: retried until done (ADR-0008) |

The seats stay ORDERED until the capture succeeds: no other customer can take them (ADR-0003). If the purchase fails before the capture, they go back to FREE without ever having been SOLD.

### States of the saga
The `status` of the order in the API does not change. `saga_state` is internal, and a CHECK of the table keeps the two consistent:

| `saga_state` | `status` | Seats | Waiting for | Deadline | When the deadline passes |
|---|---|---|---|---|---|
| CREATED | PENDING | ORDERED | the answer of `createPayment` | end of the payment window | order FAILED (`PAYMENT_EXPIRED`), seats FREE, `payment.void`, state COMPENSATING |
| PENDING_PAYMENT | PENDING | ORDERED | `payment.authorized` | end of the payment window | as above |
| CONFIRMED | PENDING | ORDERED | `payment.captured` | 1 minute after the last `payment.capture` | `payment.capture` again |
| COMPLETED | PAID or CANCELLED | SOLD, or FREE after a cancellation | — | — | — |
| COMPENSATING | FAILED | FREE | `payment.voided` | 1 minute after the last `payment.void` | `payment.void` again |
| FAILED | FAILED | FREE | — | — | — |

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

- **The payment window belongs to the order.** It ends `orders.payment-window` after `orderedAt` (15 minutes), and is the deadline of CREATED and PENDING_PAYMENT. Inventory & orders sends it to Payments in `createPayment` (`expiresAt`), and Payments refuses to authorise after it. The order and the payment can therefore never disagree on when the window closes.
- **The seats are freed as soon as the window expires,** even before the void is confirmed. The void concerns money that never moved, so the seats can be sold again at once instead of waiting for PayPal.
- **CONFIRMED is never compensated by its deadline.** The authorisation keeps the money reserved for days, so a capture that does not answer is sent again, never abandoned. After 5 attempts, the order is logged as an error at every further attempt, every 10 minutes, so that someone looks at it while the authorisation is still valid. COMPENSATING behaves the same way with the void.

### `createOrder` with the saga
The call to Payments must not keep a database transaction open, so `createOrder` becomes three steps:

1. **One transaction**, behind the customer lock (ADR-0003): as today, plus `saga_state` CREATED, `saga_deadline` at the end of the payment window and `correlation_id` (ADR-0009). Commit.
2. **`createPayment`**, outside any transaction, with `orderId`, `amount` and `expiresAt`, and the timeout of ADR-0004.
3. **One transaction:** if the order is still CREATED, the link is stored and the order becomes PENDING_PAYMENT. If an event of Payments has already moved it on, nothing changes.

If `createPayment` fails or times out, the order stays CREATED and the answer is 503 with `Retry-After` (ADR-0004). A retry with the same Idempotency-Key (ADR-0005) calls `createPayment` again only if the order is still CREATED and its window is open; otherwise it returns the order in its current state. If the client never retries, the deadline closes the order. A crash between steps 2 and 3 has the same effect: the payment already exists in Payments, and the retry or the void finds it.

### Messages
Commands and events of the saga, in the envelope of ADR-0008, with the order id as `key`:

| Type | Kind | From → to | Payload |
|---|---|---|---|
| `payment.capture` | command | Inventory & orders → Payments | `orderId`, `amount` |
| `payment.void` | command | Inventory & orders → Payments | `orderId` |
| `payment.authorized` | event | Payments → Inventory & orders | `orderId`, `paymentId`, `amount`, `authorizedAt` |
| `payment.captured` | event | Payments → Inventory & orders | `orderId`, `paymentId`, `amount`, `capturedAt` |
| `payment.voided` | event | Payments → Inventory & orders | `orderId`, `paymentId` (absent if the order had no payment) |
| `payment.failed` | event | Payments → Inventory & orders | `orderId`, `paymentId`, `reason` (`PAYMENT_DECLINED`, `PAYMENT_EXPIRED`) |
| `order.paid` | event | Inventory & orders → Ticketing | the order with session, customer, e-mail, currency, items with seats, holders and prices, `paidAt` |
| `order.cancelled` | event | Inventory & orders → Payments, Ticketing, Notifications | `orderId`, `cancelledAt`, `reason` |

`order.paid` carries everything Ticketing keeps in its copy of the order, so it can issue the tickets without calling Inventory & orders back.

### How Inventory & orders handles the events of Payments
Every handler locks the order (`SELECT … FOR UPDATE`) and decides from its `saga_state`, so an event that is duplicated, late or early never takes a wrong step:

| Event \ `saga_state` | CREATED, PENDING_PAYMENT | CONFIRMED | COMPLETED | COMPENSATING | FAILED |
|---|---|---|---|---|---|
| `payment.authorized` | window open and amount equal to the total → CONFIRMED and `payment.capture`. Otherwise → order FAILED, seats FREE, `payment.void`, COMPENSATING | already applied: nothing | already applied: nothing | `payment.void` again | `payment.void`, COMPENSATING |
| `payment.captured` | too early: retried later | order PAID, seats SOLD, `order.paid`, COMPLETED | already applied: nothing | cannot happen: error | cannot happen: error |
| `payment.failed` | order FAILED with the reason of the event, seats FREE, FAILED | order FAILED (`PAYMENT_DECLINED`), seats FREE, FAILED | cannot happen: error | → FAILED | already applied: nothing |
| `payment.voided` | too early: retried later | cannot happen: error | cannot happen: error | → FAILED | already applied: nothing |

- **"Too early"** is handled as a failure of the handler, so the message is retried later (ADR-0008).
- **"Cannot happen"** is logged as an error and the message is confirmed. These cells are excluded by construction: Inventory & orders asks for the capture only from CONFIRMED, and CONFIRMED is never compensated. A money-related anomaly found there is repaired by a person, with the history of the correlation id (ADR-0009).

### The deadline job
`PaymentDeadlineJob` runs every 10 seconds on every replica, like the jobs of the holds and of the keys. It claims at most 500 orders whose `saga_deadline` has passed, with `FOR UPDATE SKIP LOCKED`, and applies the last column of the table of states, in one transaction per order: state, seats, outbox. A partial index on `saga_deadline` for the orders that are not in a final state keeps it cheap. Each action is logged with the correlation id of the order and the identifier of the run as causation (ADR-0009).

### How Payments handles commands and PayPal
- **`createPayment`** works as in ADR-0005, with `expiresAt` from the request stored as `paypal_payment.expires_at`, and `intent = AUTHORIZE`.
- **Approval** (`CHECKOUT.ORDER.APPROVED`): if the payment is CREATED and `expires_at` has not passed, Payments asks PayPal to authorise. The payment then becomes AUTHORIZED and `payment.authorized` is written in the outbox, or FAILED with `payment.failed` (`PAYMENT_DECLINED`) if PayPal refuses. If the window has passed, Payments does not authorise: the payment becomes FAILED with `payment.failed` (`PAYMENT_EXPIRED`), and nothing is reserved on the payer's account.
- **`payment.capture`**: if the payment is AUTHORIZED, Payments captures. The capture can end in three ways:
  - completed: the payment becomes CAPTURED and `payment.captured` is published;
  - pending at PayPal: the payment becomes PROCESSING until the webhook with the outcome;
  - denied: the payment becomes FAILED and `payment.failed` is published.

  If the payment is already CAPTURED, Payments publishes `payment.captured` again, so a command repeated by the deadline job always gets an answer.
- **`payment.void`**:
  - an AUTHORIZED payment is voided at PayPal;
  - a payment that was never authorised (INITIATED, CREATED) is only marked VOIDED, because PayPal has nothing to cancel;
  - a payment that is already VOIDED or FAILED, or no payment at all, just answers.

  In every case the answer is `payment.voided`. The status `VOIDED` is added to the payments.
- **Idempotent calls.** Every call to PayPal carries `PayPal-Request-Id`, derived from the payment and the operation (`authorize-<paymentId>`, `capture-<paymentId>`, `void-<paymentId>`). A call repeated after a crash or by a repeated command returns the result of the first one and never authorises, captures or voids twice.

### PayPal webhooks
`receivePaypalWebhook` handles each delivery in five stages, in this order:

1. **receive** the request and keep the raw bytes of the body;
2. **verify** the signature before anything else:
   - the certificate is downloaded from `PAYPAL-CERT-URL`, only from a PayPal domain over HTTPS, and cached;
   - the signature `PAYPAL-TRANSMISSION-SIG` is checked against the transmission id, the transmission time, the id of our webhook and the CRC32 of the raw body;
   - a delivery whose `PAYPAL-TRANSMISSION-TIME` is more than 10 minutes away from our clock is rejected, so a captured request cannot be replayed later;
   - an invalid delivery is answered with 401 `invalid_signature`;
3. **record** the event in `webhook_inbox(event_id, event_type, resource, received_at, processed_at*)`, keyed by the PayPal event id. A delivery already recorded is not recorded again;
4. **answer 204** at once, with no business work done yet, so that PayPal does not time out and deliver again;
5. **process** the event in a job: every second it claims the unprocessed events with `FOR UPDATE SKIP LOCKED` and applies them to the payment, with the same checks on the state as the commands.

| PayPal event | Effect |
|---|---|
| `CHECKOUT.ORDER.APPROVED` | authorise (see above) |
| `PAYMENT.AUTHORIZATION.VOIDED` | payment VOIDED, `payment.voided` |
| `PAYMENT.CAPTURE.COMPLETED` | payment CAPTURED, `payment.captured` |
| `PAYMENT.CAPTURE.PENDING` | payment PROCESSING |
| `PAYMENT.CAPTURE.DENIED` | payment FAILED, `payment.failed` (`PAYMENT_DECLINED`) |
| `PAYMENT.CAPTURE.REFUNDED` | refund COMPLETED |

The answers of the synchronous calls (authorise, capture, void) already tell the outcome, and the webhook for the same outcome arrives later. Both go through the same check on the state of the payment, so whichever comes second changes nothing.

### Reconciliation
Webhooks can be lost, and for money PayPal is the reference. A job of Payments runs every 10 minutes and compares the payments that are not in a final state with PayPal:

| Found | Probable cause | Repair |
|---|---|---|
| Payment CREATED, PayPal order approved | webhook lost | authorise, as for the webhook |
| Payment AUTHORIZED for more than 10 minutes | event or command lost | publish `payment.authorized` again: Inventory & orders answers with a capture or a void, according to the state of the order |
| Payment PROCESSING, capture completed or denied at PayPal | webhook lost | apply the outcome |
| Refund PENDING, completed at PayPal | webhook lost | refund COMPLETED |

Every difference found is logged as a warning with the correlation id of the payment.

### Cancellation
A PAID order is cancelled as in ADR-0005: order CANCELLED, seats FREE, `order.cancelled` in the outbox. Payments then refunds the capture. This is not a compensation of the saga, which has already completed (`saga_state` stays COMPLETED), but a new action requested by the customer. `cancelOrder` on an order that is not PAID keeps answering 409 `order_not_cancellable`, so a cancellation can never race with a capture.

### Observability
- Every step is logged with the correlation id of the order (ADR-0009), and each transition as one record `saga_transition` with `order_id`, `from`, `to` and the cause.
- Inventory & orders exposes the number of orders in each `saga_state` and the age of the oldest order that is not in a final state. An age that keeps growing means a purchase is stuck: Payments or PayPal not answering, or a job not running.

### Purchase completed

```mermaid
sequenceDiagram
    autonumber
    actor C as Customer
    participant INV as Inventory & orders
    participant PAY as Payments
    participant PP as PayPal
    participant MQ as Broker
    participant TIX as Ticketing

    C->>INV: createOrder (Idempotency-Key)
    INV->>INV: order PENDING, seats ORDERED, CREATED
    INV->>PAY: createPayment (expiresAt)
    PAY->>PP: create order, intent AUTHORIZE
    PP-->>PAY: approval link
    PAY-->>INV: Payment
    INV->>INV: PENDING_PAYMENT
    INV-->>C: PendingOrder with paymentUrl
    C->>PP: approve
    PP->>PAY: webhook CHECKOUT.ORDER.APPROVED
    PAY->>PP: authorize
    PAY->>MQ: payment.authorized
    MQ->>INV: payment.authorized
    INV->>INV: CONFIRMED
    INV->>MQ: payment.capture
    MQ->>PAY: payment.capture
    PAY->>PP: capture
    PAY->>MQ: payment.captured
    MQ->>INV: payment.captured
    INV->>INV: order PAID, seats SOLD, COMPLETED
    INV->>MQ: order.paid
    MQ->>TIX: order.paid
```

### Approval after the payment window

```mermaid
sequenceDiagram
    autonumber
    participant JOB as PaymentDeadlineJob
    participant INV as Inventory & orders
    participant PAY as Payments
    participant PP as PayPal
    participant MQ as Broker

    JOB->>INV: window of the order expired
    INV->>INV: order FAILED (PAYMENT_EXPIRED), seats FREE, COMPENSATING
    INV->>MQ: payment.void
    Note over PP: the customer approves too late
    PP->>PAY: webhook CHECKOUT.ORDER.APPROVED
    PAY->>PAY: expires_at passed: no authorisation, payment FAILED
    PAY->>MQ: payment.failed (PAYMENT_EXPIRED)
    MQ->>PAY: payment.void
    PAY->>MQ: payment.voided (payment already FAILED)
    MQ->>INV: payment.failed, payment.voided
    INV->>INV: FAILED
```

If the approval arrives a moment before the end of the window, Payments authorises it. The authorisation then meets an order that has already expired, and Inventory & orders answers with `payment.void`: the reserved money is released for free, and nothing is ever captured.

## Rejected
- **Capture right after the approval (`intent = CAPTURE`, ADR-0005).** The money would move before the last check of Inventory & orders, and every purchase rejected after the approval would cost a refund instead of a free void.
- **Capture after confirmation, but with `intent = CAPTURE`.** It also avoids refunds, but nothing is reserved between the approval and the capture: the capture may then be refused after the order has been confirmed. With an authorisation, the money is guaranteed once the order is confirmed.
- **The payment window decided only by Payments (ADR-0005).** The order would have no deadline of its own: a lost outcome would leave it PENDING, with its seats ORDERED, and nothing in Inventory & orders would notice it.
- **Choreography for the whole purchase.** The flow would exist only as the sum of the subscriptions of three services, and the deadlines and compensations would be spread among them. Finding where a purchase is would mean reading three databases.
- **A separate orchestrator service.** It would keep a copy of the state of the order and add one more hop to every step. The order already is the state of the purchase, and it lives next to the seats, which must change with it.
- **Freeing the seats only after the void is confirmed.** The seats would stay unsellable while PayPal is unavailable, for money that never moved.
- **Processing a webhook inside its HTTP request.** A slow PayPal call would make PayPal time out and deliver again, and an endpoint that keeps failing is suspended by PayPal.

## Consequences
- `+` Money is captured only for an order that has been confirmed. Every failure before the capture ends with a free void, never with a refund.
- `+` Every purchase has a state and a deadline in one row: a stuck purchase is found with one query, and the deadline job moves it on by itself.
- `+` Duplicates, late events and crashes are absorbed by the stored state, the outbox, the inbox and the checks on the state, without manual corrections.
- `+` The status of the order in the API does not change.
- `-` One more call to PayPal per purchase (authorise, then capture), and the order becomes PAID a moment later than with an immediate capture.
- `-` `createOrder` is split into three steps, and its first transaction commits before Payments answers.
- `-` The Payments API changes: `expiresAt` in the request of `createPayment` (breaking for its only client, Inventory & orders) and `VOIDED` in the states of a payment.
- `-` New columns and tables: `saga_state`, `saga_deadline` and `saga_attempts` in `orders`, `webhook_inbox` in Payments, the status `VOIDED` in `psp_operation`.
- `-` A capture or a void that keeps failing needs a person before the authorisation expires at PayPal.
