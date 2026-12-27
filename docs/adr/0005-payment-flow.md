# ADR-0005: Payment flow

## Context
Payments go through PayPal, in sandbox mode. PayPal is an external system: no database transaction can include both our data and a PayPal operation, so each step can fail on its own and must be safe to retry. The requirements are:

- a request sent again (e.g. after a network error) creates neither a second order nor a second charge (NFR3);
- purchases and refunds stay correct even if PayPal is slow, unavailable, or reports results late, twice or out of order (NFR4). PayPal reports results through webhooks, delivered at least once;
- no money is lost (business rule 2): every captured payment belongs to exactly one order and every paid order has exactly one captured payment. When an order is cancelled, its payment is not removed but balanced by a refund, so the money kept always matches the orders that are still valid.

## Decision
- **Order.** The client calls `createOrder` with an `Idempotency-Key`: a UUID generated once per purchase attempt and sent again in every retry of that attempt.
  - **One order per key.** The key is saved with a hash of the request body, in the same transaction that creates the order. The pair of customer and key is unique, so a key creates at most one order, and different customers may use the same key without interfering.
  - **Retries.** If the customer has already used the key, no new order is created: the answer is 201 with the saved order in its current state, as for the first request. If the hash differs, the key is being reused for another purchase and the answer is 422 (code `idempotency_key_reused`). If the saved order is still PENDING without a payment, because the first attempt ended with a timeout, and its payment window is open, the retry continues it by calling `createPayment` (ADR-0010).
  - **Parallel requests.** Requests of the same customer run one at a time, behind an advisory lock on the customer (the same lock as the holds, ADR-0003). A retry sent while the first request is still running waits for it, then gets the order it created. If it waits longer than the lock timeout, the answer is 503 and the client retries with the same key.
  - **Expiry.** A key is kept for 24 hours after the order, then a job deletes it.
    - The job runs every 10 minutes and deletes at most 500 keys in one transaction. It skips the keys locked by others (`FOR UPDATE SKIP LOCKED`), so several replicas can run it at the same time.
    - Until the job deletes it, an expired key still works, and a retry still gets its order. If the service ignored it, the retry would try to save a key that is still in the table, and the database would refuse it.
    - Once the key is deleted, a retry with it is a new purchase, which succeeds only if the customer holds the seats again: seats already ordered or sold give 409 `seat_not_held`.
- **Payment.** Inventory & orders calls `createPayment` with the end of the payment window of the order (`expiresAt`, ADR-0010). Payments first records the payment as INITIATED, then asks PayPal to create the PayPal order. If PayPal answers, the payment becomes CREATED and its link is returned. If PayPal is unavailable or does not answer in time, Payments keeps the payment INITIATED and answers 503, which Inventory & orders passes on to the client (ADR-0004). When `createPayment` is called again for the same order and the payment is still INITIATED, Payments contacts PayPal again instead of recording a new payment. An order has at most one payment that is not FAILED, so the retries for an order always continue its payment and never create a second one.
- **Approval.** The customer approves on the PayPal page and returns to the app, which reads the order with `getOrder`.
- **Authorisation and capture.** PayPal sends the `CHECKOUT.ORDER.APPROVED` webhook; Payments verifies its signature and authorises the payment, which reserves the money without moving it. Inventory & orders confirms the order, then asks for the capture. The steps, the checks on the state and the handling of late or duplicated events are decided in ADR-0010.
- **Outcome.** Until the outcome arrives, the seats of the order are ORDERED: they cannot be released, and they stay taken until the payment ends or the payment window of the order expires (ADR-0003, ADR-0010).
  - Capture completed → message *payment captured* → Inventory & orders marks the order PAID and its seats SOLD.
  - Payment declined, or payment window expired → order FAILED and its seats FREE; a payment already authorised is voided, so no money moves. A customer who wants to retry holds the seats again, if they are still free, and creates a new order.
- **Cancellation.** A customer can cancel a paid order and get the money back.
  - **When.** Only a PAID order, and only while its refund window is open: the window closes 48 hours before the session starts. A PENDING or FAILED order, or a closed window, gives 409 (code `order_not_cancellable`).
  - **What.** In one transaction, behind the customer lock, the order becomes CANCELLED with the time and the reason, and its seats go from SOLD to FREE. The message *order cancelled* makes Payments request the refund from PayPal. The refund is recorded as a new operation: the original payment is never deleted.
  - **Answer.** `POST /orders/{orderId}/cancellation` records a cancellation, so it answers 201. The `Location` is the URI of the order, not of the cancellation: the cancellation is part of the order and has no resource of its own to read. A request on an order already cancelled changes nothing and answers 200 with the order, which keeps the reason of the first request.
- **Sales.** The organizer of an event reads its sales per event, session and price tier: the seats sold and the money collected. Both come from the items of the PAID orders, so a cancelled order no longer counts, and the total is what the customers paid, even if the price of the tier changed later.
- **Money.** On the wire, an amount is a decimal string with an ISO 4217 code (`{"amount": "45.00", "currency": "EUR"}`); in the database it is an integer number of cents. Floating point is never used.

## Rejected
- **Polling PayPal instead of webhooks.** Slower updates, many useless calls, and PayPal limits the number of requests.
- **Storing the full response with the key.** The saved order already contains the state needed to build the response, so storing it again would only duplicate it.
- **Keeping the key and the hash in the order table.** The key lives 24 hours while the order is kept forever, so expiring keys would mean rewriting rows of `orders`, the busiest table of the service.
- **A cancellation resource with its own URI.** `Location` would point to `/orders/{orderId}/cancellation`, which answers only POST, so a client that follows it would get 405. Making it readable would mean a new table or a new endpoint only to show three fields that the order already has.

## Consequences
- `+` Retries of the client, of Inventory & orders and of PayPal never create a second order, payment or capture.
- `+` The history keeps every payment and refund.
- `+` A customer who takes longer than the ten minutes of a hold to approve on PayPal still gets the seats: they stay ORDERED until the payment ends, so a capture never takes money for seats that are free again.
- `-` A retry returns the order in its current state, not a copy of the first response, so a late retry may already see the order as PAID or FAILED.
- `-` The seats of an unpaid order stay taken until the payment fails or the payment window of the order expires: that window (15 minutes, ADR-0010) decides how long a customer can keep seats without paying.
- `-` The `Location` of a cancellation is the order, not a new resource: a client cannot rely on the usual meaning of 201 for this operation.
- `-` The webhook endpoint must be reachable by PayPal on a public HTTPS address, through the API gateway.
