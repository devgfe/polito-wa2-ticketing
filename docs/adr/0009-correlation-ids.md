# ADR-0009: Correlation ids

## Context
A purchase crosses the gateway, Inventory & orders, Payments, PayPal, the broker, Ticketing and Notifications, and each service runs in several replicas. When a customer reports that a purchase failed, the only evidence is what the services logged, spread across many containers. Without a shared identifier, the records of one purchase cannot be told apart from the thousands written at the same moment when sales open.

A purchase also outlives the request that started it:

- the PayPal webhook arrives minutes after `createOrder`, without any identifier of ours;
- the jobs act without any request: the deadline of an unpaid order (ADR-0010), the relay of the outbox (ADR-0008);
- messages are handled later, by another service, on another thread.

The identifier must therefore cross every HTTP call, every message, every job and every call to PayPal. A single hop that drops it breaks the history of the purchase in two.

Today no service generates, forwards or logs such an identifier. The Rust services enable the `request-id` feature of `tower-http` but do not use it, and the logs are plain text.

## Decision

### The identifier
- **Header:** `X-Request-Id`, the name used in the course. Its value is a UUID, written in lowercase. In logs, messages and problem documents the same value is called correlation id.
- **Generated at the edge.** The gateway keeps the value sent by the client only if it is a valid UUID, otherwise it generates a new one, and it forwards the request with the header. Every service applies the same rule to the requests that reach it, so a request that does not come through the gateway (a test, a call between services) still gets an identifier.
- **Returned to the client** in the `X-Request-Id` header of every response, and in the `correlationId` field of every problem document. A customer or a tester who reports an error can quote it.
- **Forwarded** on every call to another service, in every message the request produces, and to the jobs that continue its work.

### In logs
- **Every record carries `correlation_id`,** together with `causation_id` when the record is written while handling a message or a job.
- **Structured logs.** Each record is a JSON object in Docker and readable text on a developer's terminal, chosen by configuration:
  - Kotlin uses the structured logging of Spring Boot (`logging.structured.format.console`);
  - Rust uses the JSON layer of `tracing-subscriber`.

  One query on `correlation_id` then returns the records of every service.
- **Calls to PayPal** are logged before and after the call (`paypal_call`, with the operation, the PayPal id, the duration and the outcome), because PayPal does not send our identifier back.
- **What is never logged:** tokens, the bodies of requests and webhooks, e-mail addresses and the names of holders. Customers and orders appear only by id.

### A purchase keeps its identifier
A purchase is not one request, so its identifier is stored with the data:

- `orders.correlation_id`: the identifier of the `createOrder` request that created the order. A retry with the same Idempotency-Key is logged with its own identifier and with the stored one (`order_correlation_id`), so the retry can be linked to the purchase.
- `psp_operation.correlation_id`: received by Payments in the header of `createPayment`, then stored with the payment and with every refund of the same order.

Every later step of the purchase starts from these columns:

| Step | `correlation_id` | `causation_id` |
|---|---|---|
| A message handled by a consumer | the one in the envelope | the `messageId` of the message |
| A message published while handling another one | the same as the message handled | the `messageId` of the message handled |
| The PayPal webhook | first a new one, then, once the payment is found from the PayPal ids, the one of the payment | the PayPal event id |
| A job acting on an order or a payment (deadline, reconciliation) | the one of the order or payment | the identifier of the job run |
| A job run that does not act on one purchase (relay, cleanup) | a new one for each run | none |

### Messages
The envelope (ADR-0008) has `correlationId` and `causationId`. The `outbox` table stores both columns, because the relay publishes later, on another thread, outside the request. A consumer puts the two values of the envelope in its logging context before calling the handler, and clears them after.

### Implementation in the two stacks

| Hop | Kotlin (gateway, Inventory & orders, Payments, Notifications) | Rust (Catalogue, Ticketing) |
|---|---|---|
| Incoming request | a servlet filter, first in the chain: reads or generates the identifier, puts it in the MDC, sets the response header, clears the MDC at the end | `SetRequestIdLayer` with header `x-request-id` and a UUID generator that also replaces invalid values, `PropagateRequestIdLayer` for the response, and a `TraceLayer` whose span has the `correlation_id` field |
| Outgoing call | an interceptor of the `RestClient`, which copies the identifier from the MDC to the header | the header set from the span of the request |
| Problem documents | the exception handler adds `correlationId` | the error type adds `correlationId` |
| Messages and jobs | the listener and the job set and clear the MDC | the consumer and the job open a span with the fields |
| Other threads | the MDC is copied to the tasks submitted to executors (`ContextPropagatingTaskDecorator`). With MVC on virtual threads a request stays on its own thread, so it needs nothing | the span is attached to spawned tasks (`.instrument(span)`) |

## Rejected
- **Using the trace id (W3C `traceparent`) as the correlation id.** A trace follows one chain of calls, and a webhook or a job run starts a new one: one purchase would be split across several trace ids, with nothing joining them. Distributed tracing measures where the time of a request goes, and can be added later; it does not replace the correlation id.
- **Passing the identifier as a parameter of every function.** Every signature would carry it, and forgetting it once would break the chain. The MDC and the current span carry it without changing the code of the use cases.
- **Accepting any value from the client.** A long or malformed value would end up in every log record and in every message. Only UUIDs are accepted.
- **A new identifier for every hop.** Each service would then log its own identifier, and following a purchase would mean joining them one hop at a time.

## Consequences
- `+` One query on `correlation_id` returns the whole history of a purchase, from the request to the e-mail, retries, webhooks and jobs included.
- `+` The identifier in an error response leads straight to the records that explain it.
- `+` `causation_id` shows which request, message or job produced each step.
- `-` New columns: `orders.correlation_id`, `psp_operation.correlation_id`, `outbox.correlation_id`, `outbox.causation_id`.
- `-` The OpenAPI documents get the `X-Request-Id` header and the `correlationId` field of the problem document: a minor version for each of them.
- `-` A thread or task that loses the context writes records without the identifier, and nothing fails. The integration tests check that the records of a request, a message and a job carry the expected identifier.
