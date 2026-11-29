# ADR-0003: Overselling prevention

## Context
The same seat must never be sold twice (NFR1). This is hard because, when sales open, many customers try to take the same seats at the same moment, and each service runs in several replicas.

The obvious approach, "read the seat; if it is free, mark it as held", is wrong: two requests can both read "free" before either writes, and both customers believe they got the seat. A lock inside one process does not help, because the other replicas do not see it. The decision must therefore be taken by the database, the only component shared by all replicas.

## Decision
- Inventory & orders keeps one record per seat and session (table `session_seat`), in state FREE, HELD or SOLD; a held record also stores the customer, the expiry time and a token that changes at every new hold.
- Every state change is a single conditional UPDATE, which checks the current state and writes the new one in one atomic step. Holding a seat:

  ```sql
  UPDATE session_seat
  SET state = 'HELD', customer_id = $customer, expires_at = $expiresAt, hold_token = gen_random_uuid()
  WHERE event_id = $event AND session_id = $session
    AND venue_id = (SELECT venue_id FROM event WHERE id = $event)
    AND sector_id = $sector AND row = $row AND number = $number
    AND (state = 'FREE' OR (state = 'HELD' AND expires_at <= $now));
  ```

  The seat is identified by its key in the schema; the API carries all of it in the path except the venue, which comes from the event. `$now` and `$expiresAt` (now plus the hold duration, ten minutes) are computed by the service with its clock, so every check of a request uses the same instant. If the UPDATE changes no record, the service reads the seat: if the caller already holds it, the answer is 200 with the existing hold and token, without extending its expiry; otherwise the seat was taken by someone else and the API answers 409.
- **At most four held seats per customer in a session.** The limit involves several records, so no single UPDATE can enforce it, and "count the holds, then hold" is the read-then-write described above: two parallel holds of the same customer would count the same holds and then write two different seats. So, before counting, the service takes an advisory lock on the customer (`pg_advisory_xact_lock(hashtext(customer))`), which PostgreSQL releases at the end of the transaction: two holds of the same customer run one after the other, while different customers never wait for each other. `createOrder` takes the same lock too, but not to count: a retry sent with the same Idempotency-Key while the first request is still running waits for it, then gets the order it created (ADR-0005). The requested seat is left out of the count, so a customer who repeats the POST on a seat already held gets 200, not 409.
- **Ordering.** `createOrder` locks each seat of the order (`SELECT … FOR NO KEY UPDATE`, always in the same order) and checks that the caller holds it (409 `seat_not_held`) and that it is in no PENDING or PAID order (409 `seat_already_ordered`). The lock keeps a release, or a new hold after expiry, from changing the seat until the order is saved.
- HELD → SOLD happens when the payment is captured, only for the seats of that order held by that customer, in the same transaction that marks the order as PAID; expiry and token are cleared.
- A hold expires at `expires_at`. From that instant it is treated as free, as the hold UPDATE above shows, even if no explicit release has happened yet.
- A seat that returns to FREE (release, expiry, cancellation) clears customer, expiry and token.

## Rejected
- **Check in the application, then write.** Two requests can both pass the check, as described above.
- **SERIALIZABLE isolation for every purchase.** The database runs the transactions as if they happened one after another, and when two of them touch the same seat at the same time it aborts one with an error, so the application must retry it. This is correct, but when sales open many customers compete for the same seats, so many transactions are aborted and retried, and every retry adds load to the database exactly when it is busiest. With the conditional UPDATE, the losing request simply changes no record and gets an immediate 409, without any retry.
- **One lock on the whole session or event.** Before changing any seat, a transaction would lock the database record of the session (or of the event), so only one customer at a time could hold seats in it while all the others wait. This is correct, but when sales open thousands of customers of the same session would queue behind each other even when they choose different seats, and the waiting time would grow with the crowd. With the conditional UPDATE, only the customers who want the same seat compete with each other.
- **Locking the held seats of the customer (`SELECT … FOR UPDATE`) before counting them, when holding a seat.** `FOR UPDATE` locks only the records that the query finds. If the customer holds no seat yet, there is nothing to lock, so two parallel holds both pass the count. If the customer already holds some seats, the second hold waits for the first, but then counts again only the seats it had found: the seat just held by the first one is not among them, so both pass anyway.
- **Taking the time from the database (`now()`).** One clock for all replicas, but the domain and the tests need the time too (expiry of holds and keys, `orderedAt`): it would mean either moving every time check into SQL or reading the time from the database at the start of every request.

## Consequences
- `+` Correct with any number of replicas: the database is the only judge.
- `+` A customer who loses the race gets an immediate 409 and picks another seat.
- `+` The limit of four seats holds even when the same customer sends parallel requests.
- `-` Parallel requests of the same customer wait for each other; one that waits longer than the lock timeout gets 503 and must be retried.
- `-` Times come from the clock of each replica, not from the database, so the replicas keep their clocks synchronized (NTP). A small difference only moves the expiry of a hold by that much; it never lets a seat be sold twice, which the conditional UPDATE decides.