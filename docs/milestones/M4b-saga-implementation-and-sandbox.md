# M4b – Saga implementation and PayPal sandbox

## 1. Scope

This milestone implements the decisions designed in M4a ([ADR-0008](../adr/0008-messaging.md), [ADR-0009](../adr/0009-correlation-ids.md), [ADR-0010](../adr/0010-payment-saga.md)):

| Deliverable | Status | Notes |
|---|---|---|
| RabbitMQ, outbox, inbox, relay and cleanup in `inventory-orders` and `payments` | Implemented | Quorum queues, DLQs through `ticketing.dlx`, UUIDv7 message ids, publisher confirms and mandatory commands |
| `orders` saga schema (`saga_state`, `saga_deadline`, `saga_attempts`, `correlation_id`, status `CHECK`) | Implemented | `services/inventory-orders/src/main/resources/db/migration/V3__saga_migration.sql` |
| `payments` saga & messaging schema (`VOIDED`, `correlation_id`, `paypal_authorization_id`, `outbox`, `inbox`, `webhook_inbox`) | Implemented | `services/payments/src/main/resources/db/migration/V2__saga_and_messaging.sql` |
| `payments` OpenAPI updated (`expiresAt` required in `PaymentInput`, `VOIDED` status, failure reasons) | Implemented | `services/payments/openapi.yaml` |
| 3-step `createOrder` around synchronous `createPayment` (`CREATED` → `PENDING_PAYMENT`, 503 + `Retry-After`) | Implemented | `OrderService`, `PaymentsGateway`, `HttpPaymentsClient` |
| `PaymentSagaManager` and `PaymentDeadlineJob` (ADR-0010 transition table, `FOR UPDATE`, `SKIP LOCKED`, retry + alert after 5 attempts) | Implemented | `services/inventory-orders/.../saga/` |
| Saga observability (`saga_transition` log, `orders.saga.count`, `orders.saga.oldest.unfinished.age.seconds`) | Implemented | `SagaMetrics`, exposed on `/actuator/metrics` |
| PayPal REST v2 client (`intent = AUTHORIZE`, deterministic `PayPal-Request-Id`, authorize/capture/void/refund) | Implemented | `PayPalClient` (unit-tested with `MockRestServiceServer`) |
| PayPal webhook pipeline (raw body, HTTPS PayPal cert check + cache, 10m window, CRC32 + RSA sig, `webhook_inbox`, `204`, async job) | Implemented | `PayPalWebhookVerifier`, `PayPalWebhookController`, `WebhookProcessorJob` |
| Reconciliation job (every 10 min for non-final payments & pending refunds) | Implemented | `ReconciliationJob` |
| Unit & PostgreSQL Testcontainers integration tests | Implemented | `ktlintCheck`, `architectureTest`, `unitTest`, `integrationTest` |

## 2. Running the PayPal sandbox live

Set these environment variables for `payments` (do not commit credentials to git):

- `PAYPAL_CLIENT_ID`: sandbox REST app client id
- `PAYPAL_CLIENT_SECRET`: sandbox REST app client secret
- `PAYPAL_WEBHOOK_ID`: webhook id created in the PayPal developer dashboard
- `PAYPAL_BASE_URL`: defaults to `https://api-m.sandbox.paypal.com`
- `PAYPAL_RETURN_URL` / `PAYPAL_CANCEL_URL`: frontend redirect URLs after approval

Configure the PayPal sandbox webhook pointing to `POST <public-url>/api/v1/paypal/webhooks` subscribed to:

- `CHECKOUT.ORDER.APPROVED`
- `PAYMENT.AUTHORIZATION.VOIDED`
- `PAYMENT.CAPTURE.COMPLETED`
- `PAYMENT.CAPTURE.PENDING`
- `PAYMENT.CAPTURE.DENIED`
- `PAYMENT.CAPTURE.REFUNDED`

## 3. Verification commands

```bash
cd services/inventory-orders && ./gradlew ktlintCheck architectureTest unitTest integrationTest
cd services/payments && ./gradlew ktlintCheck architectureTest unitTest integrationTest
```

## 4. Remaining follow-ups

- Fill in `PAYPAL_CLIENT_SECRET` and `PAYPAL_WEBHOOK_ID` in `services/payments/.env` (gitignored; template in `services/payments/.env.example`) from the PayPal developer dashboard.
- Run a full live sandbox purchase through a public webhook tunnel and attach the correlated log trace for the final demo (M5).
- Wire correlation id propagation in `ticketing` once its HTTP endpoints are implemented.
