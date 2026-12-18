# ADR-0008: Messaging: broker, envelope, outbox and inbox

## Context
ADR-0004 decides which interactions are asynchronous and that a service never publishes a message directly while it changes its data: the message is first written in an `outbox` table, in the same transaction as the change. Several things are still open:

- **The broker**, and how a message reaches the services that read it.
- **The format** shared by every message. Services in different stacks share no code (ADR-0002), so Kotlin and Rust must write and read exactly the same messages.
- **Duplicates.** A message can arrive more than once, and this is part of how the broker works, not a rare fault:
  - the relay of the outbox may crash after publishing a message and before marking it as published, so it publishes it again;
  - the broker delivers a message again when the consumer does not confirm it in time;
  - a webhook of PayPal is delivered at least once (ADR-0005).

  A consumer must therefore apply each message once, however many times it receives it.
- **Order.** Messages may arrive in a different order from the one in which they were written.
- **Failures.** A message that keeps failing must not block the ones behind it, and must not be lost.

## Decision

### Broker
**RabbitMQ**, one node in `docker-compose.yaml`, with its management console. The services use Spring AMQP (Kotlin) and `lapin` (Rust).

- **Events** are published on the topic exchange `ticketing.events`, with the type of the message as routing key (e.g. `order.cancelled`). Each consumer service has one durable queue, `<service>.events` (e.g. `payments.events`), bound to the types it reads. A new consumer is added with a new binding, and the producer does not change.
- **Commands** are published on the direct exchange `ticketing.commands`, with the type as routing key. They reach a single queue, `<service>.commands`, owned by the service that executes them. They are published as *mandatory*: a command that no queue accepts comes back to the publisher, which logs an error and keeps the row in the outbox.
- **Every queue has a dead-letter queue**, `<queue>.dlq`, reached through the exchange `ticketing.dlx`.
- **Who declares what.** Every service declares the two exchanges and `ticketing.dlx` at startup. A consumer also declares its own queues, its dead-letter queues and its bindings. Declaring something that already exists with the same settings changes nothing, so the services can start in any order.

The queues are quorum queues, so a message confirmed by the broker survives a restart of RabbitMQ.

### Envelope
Every message is a JSON document with the same fields, in both stacks:

```json
{
  "messageId": "01939a6e-3c1f-7b42-9a3e-2f6d8c1b5e07",
  "type": "order.cancelled",
  "version": 1,
  "occurredAt": "2026-12-18T10:02:13.512Z",
  "correlationId": "3c9f2a71-8d4e-4b0f-a6c2-5e1d7f9b3a84",
  "causationId": "3c9f2a71-8d4e-4b0f-a6c2-5e1d7f9b3a84",
  "key": "70412",
  "payload": { "orderId": "70412", "...": "..." }
}
```

| Field | Meaning |
|---|---|
| `messageId` | Unique id of the message, a UUIDv7 (ordered by time). It is the primary key of the row in the outbox, and the consumers use it to recognise duplicates |
| `type` | What the message is. An event is named `<entity>.<fact in the past>` (`order.paid`, `payment.captured`); a command is named `<entity>.<verb>` (`payment.capture`) |
| `version` | Version of the payload, starting from 1 |
| `occurredAt` | When the change happened in the producer, not when the message was delivered |
| `correlationId` | The user action the message belongs to (ADR-0009) |
| `causationId` | What caused this message: the request, the message, the job run or the PayPal event that produced it (ADR-0009) |
| `key` | The id of the object the message is about (the order, the session), so the messages of one object can be found together in logs and queues |
| `payload` | The business data, written with the same conventions as the APIs: ids as strings, instants in ISO 8601, money as `{"amount": "45.00", "currency": "EUR"}` (ADR-0005) |

- **Contracts.** The payload of each type and version is described by a JSON Schema in `contracts/messages/<type>.v<version>.json`, with an example next to it. CI validates every example against its schema, and the tests of producers and consumers use the same examples, so Kotlin and Rust cannot diverge (ADR-0002).
- **Evolution.** Within a version only optional fields may be added. Removing, renaming or retyping a field makes a new version, published next to the old one until every consumer reads the new one.
- **What the payload contains.** An event carries the data its consumers need, so they do not have to call the producer back. An event that only notifies would make every consumer depend again on the availability of the producer.
- The relay also copies `messageId`, `correlationId` and `type` into the AMQP properties of the same name, so the management console shows them. The envelope in the body stays the reference: it is what the outbox stores, what a dead-letter queue keeps, and what a replay publishes again.

### Outbox
The details of ADR-0004:

- **Table**, in the schema of every service that publishes:
  `outbox(id, type, version, key, correlation_id, causation_id, payload, occurred_at, published_at*)`, where `id` is the `messageId`. A partial index on `id` for the rows with `published_at IS NULL` keeps the relay cheap.
- **Writing.** A use case calls the port `Outbox` with a domain message (e.g. `OrderCancelled(order)`). The adapter builds the envelope: it generates the id and takes `occurredAt` from the clock of the use case and the identifiers from the current context (ADR-0009). It then inserts the row in the transaction of the use case. Business code never sees the broker or the envelope.
- **Relay.** A job of every replica runs every 500 ms:
  1. it claims at most 100 unpublished rows in the order of their id, with `FOR UPDATE SKIP LOCKED`, so replicas never publish the same row at the same time;
  2. it publishes them and waits for the confirmation of the broker (publisher confirms);
  3. it sets `published_at` on the confirmed rows and commits.

  If the broker is unavailable, the job logs a warning, the rows stay unpublished, and the next run tries again. A crash between 2 and 3 publishes the rows again: the inbox of the consumers absorbs the duplicates.
- **Cleanup.** Published rows are kept for 7 days, so a message can be published again by hand after an incident, then a job deletes them, at most 500 per transaction.

### Inbox
- **Table**, in the schema of every service that consumes: `inbox(message_id, type, received_at)`, primary key `message_id`.
- **Handling a message**, in one transaction:
  1. `INSERT INTO inbox … ON CONFLICT DO NOTHING`. If no row is inserted, the message was already applied: it is confirmed to the broker and nothing else happens;
  2. otherwise the effect is applied (rows changed, messages written in the outbox);
  3. commit, then confirmation to the broker.

  If the service crashes before the commit, both the inbox row and the effect disappear, and the message is delivered again. If it crashes after the commit and before the confirmation, the message is delivered again and the inbox recognises it. Inserting the id and applying the effect in two transactions would bring back the problem that the outbox solves: the id saved without the effect, or the effect applied twice.
- **Effects outside the database** (a call to PayPal, an e-mail) cannot join the transaction. The external call is then made idempotent with a key derived from the message: PayPal accepts `PayPal-Request-Id` (ADR-0010). Repeating the call after a crash then has no further effect.
- **Cleanup.** Rows older than 7 days are deleted by a job, at most 500 per transaction. A duplicate that arrives later than that is not recognised. Redeliveries happen within minutes, so 7 days leave a wide margin.

### Order of messages
RabbitMQ keeps the order of one queue, but several replicas publish and consume in parallel, and a message that fails is retried after the ones behind it. **No consumer relies on the order of messages.** Every handler first checks the current state of the object the message is about, and decides from that state whether the message applies now, was already applied, or arrived too early (ADR-0010). A message that arrived too early is treated as a failure, so it is retried later.

### Failures
- **Retries.** If the handler throws, the transaction is rolled back and the message is handled again after 1, 5 and 30 seconds. Transient errors (database timeouts, a deadlock, a service not yet ready) usually succeed on one of these attempts.
- **Dead letters.** After the last attempt the message is rejected without requeue and goes to the dead-letter queue of its queue, so the messages behind it keep flowing. It is logged as an error with its `messageId` and `correlationId`.
- **Replay.** After the cause is fixed, the message is moved back from the dead-letter queue to its queue with the management console (shovel), with its original envelope. The data of a service are never corrected by hand to make up for a lost message.

### Where the code goes (ADR-0007)

| | Kotlin | Rust |
|---|---|---|
| Port and domain messages | `common/service/Outbox.kt` | `messaging/service.rs` |
| Outbox and inbox adapters | `common/store/JdbcOutbox.kt`, `common/store/JdbcInbox.kt` | `messaging/store.rs` |
| Relay and cleanup jobs | `common/handler/OutboxRelayJob.kt`, `common/handler/MessagingCleanupJob.kt` | `messaging/handler.rs` |
| Consumers | in the `handler` of the feature that reacts (e.g. `orders/handler/PaymentEventsListener.kt`) | in the `handler` module of that feature |

The envelope and its JSON mapping are in the store, like the other conversions to and from the outside.

## Rejected
- **Kafka.** It keeps the history of the messages and orders them by key, but we need neither replay nor high-throughput streams: our messages are integrations and commands, which RabbitMQ routes with less infrastructure to run.
- **Publishing directly after the commit.** A crash between the commit and the publication loses the message (ADR-0004).
- **Reading the write-ahead log of PostgreSQL to publish the outbox (change data capture, Debezium).** It removes the polling delay, but adds a stateful system to run and monitor. A delay of at most half a second is not noticeable in our flows.
- **The envelope only in AMQP headers.** Spring AMQP and `lapin` map headers differently, and the outbox and the dead-letter queues would then keep the payload without its identifiers. A JSON body is the same in both stacks and travels in one piece.
- **One queue per message type per consumer.** More queues to declare and to watch, with no benefit: a service already reads its messages one at a time per handler.
- **Relying on "exactly once" delivery.** No broker can guarantee it across a database and a network. The inbox gives the same result on the consumer side.

## Consequences
- `+` A change committed in a service always produces its message, and a message is never published for a change that was rolled back.
- `+` A message delivered twice is applied once, in every service and for every cause of duplication.
- `+` A message that keeps failing stops only itself: it waits in a dead-letter queue, with its identifiers, until it is replayed.
- `+` Kotlin and Rust read and write the same envelope, checked in CI against the same schemas.
- `-` One more container (RabbitMQ) to start and monitor, and the services depend on it to publish. If it is down, the purchase still works, but messages are delayed until it comes back.
- `-` A message leaves its service up to half a second after the commit.
- `-` Every service that publishes or consumes has its `outbox` and `inbox` tables and their cleanup jobs.
- `-` Consumers cannot rely on the order of messages: every handler must check the state first.
- `-` A message in a dead-letter queue needs a person: the alert must reach someone who can fix the cause and replay it.
