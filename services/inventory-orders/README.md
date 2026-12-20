# Inventory & orders

## Conceptual schema

![Inventory & orders schema](docs/er-schema-inventory-order.png)

The diagram was drawn with [designER](https://designer.designerdb.io/).
The editable source is [`docs/er-schema-inventory-order.er`](docs/er-schema-inventory-order.er): load it in the tool to change the diagram, then export it again as `docs/er-schema-inventory-order.png`.

## Logical schema

Primary keys in **bold**, `*` = nullable, `→ table (columns)` = foreign key.

Read-only copies, updated by broker messages:

- venue(**id**, time_zone)
- sector(**venue_id**, **id**)
  - venue_id → venue (id)
- seat(**venue_id**, **sector_id**, **row**, **number**)
  - (venue_id, sector_id) → sector (venue_id, id)
- event(**id**, venue_id, organizer_id, sale_start, currency)
  - venue_id → venue (id)
- session(**event_id**, **id**, starts_at, sale_end, version)
  - event_id → event (id)
- price_tier(**event_id**, **session_id**, **id**, price)
  - (event_id, session_id) → session (event_id, id)

Owned by Inventory & orders:

- session_seat(**event_id**, **session_id**, **venue_id**, **sector_id**, **row**, **number**, price_tier_id, status, customer_id\*, expires_at\*, hold_token\*)
  - (event_id, session_id) → session (event_id, id)
  - (event_id, venue_id) → event (id, venue_id)
  - (venue_id, sector_id, row, number) → seat (venue_id, sector_id, row, number)
  - (event_id, session_id, price_tier_id) → price_tier (event_id, session_id, id)
- orders(**id**, event_id, session_id, customer_id, customer_email, currency, ordered_at, status, payment_url\*, paid_at\*, failed_at\*, failure_reason\*, cancelled_at\*, cancellation_reason\*)
  - (event_id, session_id) → session (event_id, id)
- order_item(**order_id**, **event_id**, **session_id**, **venue_id**, **sector_id**, **row**, **number**, holder_first_name, holder_last_name, price)
  - (order_id, event_id, session_id) → orders (id, event_id, session_id)
  - (event_id, session_id, venue_id, sector_id, row, number) → session_seat (event_id, session_id, venue_id, sector_id, row, number)
- idempotency_key(**customer_id**, **key**, order_id, request_hash, expires_at)
  - order_id → orders (id)

## Scheduled jobs

Every replica runs both jobs. Each run claims its rows with `FOR UPDATE SKIP LOCKED`, so two replicas never work on the same row, and handles at most 500 rows in one transaction. If the database fails, the error is logged and the next run tries again. Every run has its own correlation id (`correlation_id`) in its log records, as a request has.

| Job | Runs every | What it does |
|---|---|---|
| `ExpiredHoldsJob` | 10 seconds | Frees the seats whose hold has expired, gives the seat map a new version and sends the change on the seat stream. An expired hold already counts as free before this; the job makes the change visible (ADR-0003). |
| `ExpiredKeysJob` | 10 minutes | Deletes the Idempotency-Keys that have expired, 24 hours after their order (ADR-0005). |

## Tests

How to run the architecture, unit and integration tests is described in the [Tests](../../README.md#tests) section of the main README.
