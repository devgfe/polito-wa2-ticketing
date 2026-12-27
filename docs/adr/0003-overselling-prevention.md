# ADR-0003: Overselling prevention

## Context
The same seat must never be sold twice (NFR1). This is hard because, when sales open, many customers try to take the same seats at the same moment, and each service runs in several replicas.

The obvious approach, "read the seat; if it is free, mark it as held", is wrong: two requests can both read "free" before either writes, and both customers believe they got the seat. A lock inside one process does not help, because the other replicas do not see it. The decision must therefore be taken by the database, the only component shared by all replicas.

## Decision
- **Four states.** Inventory & orders keeps one record per seat and session (table `session_seat`), in one of four states:
  - **FREE**: anyone can hold it.
  - **HELD**: a customer holds it until `expires_at`. The record also stores the customer and a token that changes at every new hold (ADR-0006).
  - **ORDERED**: it is in a PENDING order. It cannot be released, and it goes back to FREE only if the payment fails or the payment window of the order expires (ADR-0010).
  - **SOLD**: it is in a PAID order.

  Customer, expiry and token are set only while the seat is HELD, and a CHECK of the table enforces it: the customer of an ORDERED or SOLD seat is the one of its order.

  ```mermaid
  stateDiagram-v2
      [*] --> FREE
      FREE --> HELD : hold
      HELD --> FREE : release, expiry
      HELD --> ORDERED : order
      ORDERED --> SOLD : paid
      ORDERED --> FREE : payment failed
      SOLD --> FREE : cancel
  ```

- **One conditional UPDATE for every change.** The UPDATE checks the current state and writes the new one in one atomic step. Holding a seat:

  ```sql
  UPDATE session_seat
  SET status = 'HELD', customer_id = $customer, expires_at = $expiresAt, hold_token = gen_random_uuid()
  WHERE event_id = $event AND session_id = $session
    AND venue_id = (SELECT venue_id FROM event WHERE id = $event)
    AND sector_id = $sector AND row = $row AND number = $number
    AND (status = 'FREE' OR (status = 'HELD' AND expires_at <= $now))
  RETURNING customer_id, hold_token, expires_at;
  ```

  The seat is identified by its key in the schema; the API carries all of it in the path except the venue, which comes from the event. `$now` and `$expiresAt` (now plus the hold duration, ten minutes) are computed by the service with its clock, so every check of a request uses the same instant. If the UPDATE changes no record, the service reads the seat: if the caller already holds it, the answer is 200 with the existing hold and token, without extending its expiry; otherwise the seat is held by someone else, ordered or sold, and the API answers 409 `seat_taken`.
- **Expiry.** A hold expires at `expires_at`: from that instant the seat counts as free, as the UPDATE above shows, even before its record changes. Every 10 seconds a job frees the expired holds, so that the seat map gets a new version and the stream sends the change (see below):
  - it claims at most 500 records in one transaction with `FOR UPDATE SKIP LOCKED`, so several replicas can run it at the same time on different records, and a backlog never keeps the database busy for long;
  - if the database fails, it logs the error and the next run tries again.
- **Ordering.** `createOrder` moves each seat of the order from HELD to ORDERED with one UPDATE, always in the same order of seats:

  ```sql
  UPDATE session_seat
  SET status = 'ORDERED', customer_id = NULL, expires_at = NULL, hold_token = NULL
  WHERE event_id = $event AND session_id = $session
    AND venue_id = (SELECT venue_id FROM event WHERE id = $event)
    AND sector_id = $sector AND row = $row AND number = $number
    AND status = 'HELD' AND customer_id = $customer AND expires_at > $now
  RETURNING (SELECT price FROM price_tier
             WHERE event_id = session_seat.event_id AND session_id = session_seat.session_id
               AND id = session_seat.price_tier_id) AS price;
  ```

  If an UPDATE changes no record, the caller does not hold that seat (free, expired, held by another, ordered or sold): the API answers 409 `seat_not_held`, and the rollback brings the seats already changed back to HELD. `RETURNING` gives the price of the seat, which the order keeps.
- **End of the payment.** When the payment is captured, the seats of the order go from ORDERED to SOLD in the transaction that marks the order PAID; when it fails or expires, they go back to FREE in the transaction that marks the order FAILED (ADR-0005). Cancelling a paid order brings its seats from SOLD to FREE.
- **At most four seats per customer in a session.** Both the held seats (not expired) and the seats in PENDING orders count: otherwise a customer could take any number of seats by ordering four, holding four more, and never paying. The limit involves several records, so no single UPDATE can enforce it, and "count, then hold" is the read-then-write described above: two parallel holds of the same customer would count the same seats and then write two different ones. So, before counting, the service takes an advisory lock on the customer (`pg_advisory_xact_lock(hashtext(customer))`), which PostgreSQL releases at the end of the transaction: two holds of the same customer run one after the other, while different customers never wait for each other. The requested seat is left out of the count, so a customer who repeats the POST on a seat already held gets 200, not 409. `createOrder` and `cancelOrder` take the same lock as their first step: a retry sent with the same Idempotency-Key while the first request is still running waits for it, then gets the order it created (ADR-0005), and two cancellations of the same order run one after the other.
- **Seat map version.** Each session has a version (`session.version`), which is the ETag of the seat map and the id of the events of the seat stream. Every change that the public can see increments it in the same transaction as the change, and publishes an event that the stream sends only after the commit, so a change that is rolled back is never sent. HELD → ORDERED is not such a change: the public sees an ORDERED seat as HELD.
- **No deadlocks.** Two transactions block each other forever only if each one holds a lock that the other is waiting for. This never happens, because every transaction takes its locks in the same order:
  1. **the customer** (advisory lock): `placeHold`, `createOrder` and `cancelOrder` take it first;
  2. **the seats**: `createOrder` changes its seats in the order of their key; the job does not wait for the seats locked by others, it skips them;
  3. **the session**, last. Nobody locks it on purpose: the lock comes from the version increment (`UPDATE session SET version = version + 1`), because PostgreSQL keeps every updated record locked until the commit. So every change first updates its seats, then increments the versions: a hold or a release changes one seat; `cancelOrder` and the job change all their seats first.

## Rejected
- **Check in the application, then write.** Two requests can both pass the check, as described above.
- **SERIALIZABLE isolation for every purchase.** The database runs the transactions as if they happened one after another, and when two of them touch the same seat at the same time it aborts one with an error, so the application must retry it. This is correct, but when sales open many customers compete for the same seats, so many transactions are aborted and retried, and every retry adds load to the database exactly when it is busiest. With the conditional UPDATE, the losing request simply changes no record and gets an immediate 409, without any retry.
- **One lock on the whole session or event.** Before changing any seat, a transaction would lock the database record of the session (or of the event), so only one customer at a time could hold seats in it while all the others wait. This is correct, but when sales open thousands of customers of the same session would queue behind each other even when they choose different seats, and the waiting time would grow with the crowd. With the conditional UPDATE, only the customers who want the same seat compete with each other.
- **Locking the held seats of the customer (`SELECT … FOR UPDATE`) before counting them, when holding a seat.** `FOR UPDATE` locks only the records that the query finds. If the customer holds no seat yet, there is nothing to lock, so two parallel holds both pass the count. If the customer already holds some seats, the second hold waits for the first, but then counts again only the seats it had found: the seat just held by the first one is not among them, so both pass anyway.
- **Keeping a seat HELD while its order is PENDING.** The hold would still expire after ten minutes, so every query that frees, takes or shows a seat (the hold, the release, the job, the seat map) would need the extra condition "and the seat is in no PENDING or PAID order", a subquery on `order_item`. Under READ COMMITTED that subquery does not see an order not yet committed, so `createOrder` would also have to lock its seats (`SELECT … FOR NO KEY UPDATE`) until the order is saved. With the ORDERED state, one UPDATE per seat is enough, and an order can be paid even after its holds would have expired.
- **Freeing expired holds only when a request finds them.** Correct for the holds, because an expired hold already counts as free, and a full read of the seat map already shows it as FREE. But nothing would change the version, so the seat map would change while its ETag stays the same: a client that sends `If-None-Match` would get 304 and keep the seat HELD in its copy, and the stream would never send the FREE.
- **Taking the time from the database (`now()`).** One clock for all replicas, but the domain and the tests need the time too (expiry of holds and keys, `orderedAt`): it would mean either moving every time check into SQL or reading the time from the database at the start of every request.

## Consequences
- `+` Correct with any number of replicas: the database is the only judge.
- `+` A customer who loses the race gets an immediate 409 and picks another seat.
- `+` The limit of four seats holds even when the same customer sends parallel requests, and unpaid orders count too.
- `+` A seat in an order cannot expire or be released while the customer is paying.
- `-` Parallel requests of the same customer wait for each other; one that waits longer than the lock timeout gets 503 and must be retried.
- `-` A seat of an unpaid order stays taken until the payment fails or expires, not only for the ten minutes of the hold.
- `-` An expired hold reads as FREE at once, but the version changes only when the job runs: for up to 10 seconds, a client that revalidates with `If-None-Match` keeps seeing the seat HELD.
- `-` The seat stream lives in the memory of each replica: a change is sent only to the streams opened on the replica that made it. With several replicas, a client misses the changes made elsewhere until it reconnects or reloads the seat map; sending the changes through the broker (ADR-0004) would remove this limit.
- `-` Times come from the clock of each replica, not from the database. A small difference only moves the expiry of a hold by that much; it never lets a seat be sold twice, which the conditional UPDATE decides.
