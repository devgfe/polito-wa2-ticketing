-- Loaded by run.sh before the end-to-end tests: one session on sale, with seats F1 to F10 free at 45.00 EUR.
-- Times are relative to now, in the local time of the venue.

TRUNCATE idempotency_key, order_item, orders, session_seat, price_tier, session, event, seat, sector, venue
    RESTART IDENTITY CASCADE;

INSERT INTO venue (id, time_zone) VALUES (1, 'Europe/Rome');

INSERT INTO sector (venue_id, id) VALUES (1, 1);

INSERT INTO seat (venue_id, sector_id, row, number)
SELECT 1, 1, 'F', n FROM generate_series(1, 10) AS n;

INSERT INTO event (id, venue_id, organizer_id, sale_start, currency) VALUES
    (1, 1, '33333333-3333-3333-3333-333333333333', (now() AT TIME ZONE 'Europe/Rome') - interval '1 day', 'EUR');

INSERT INTO session (event_id, id, starts_at, sale_end) VALUES
    (1, 1, (now() AT TIME ZONE 'Europe/Rome') + interval '30 days', (now() AT TIME ZONE 'Europe/Rome') + interval '29 days');

INSERT INTO price_tier (event_id, session_id, id, price) VALUES (1, 1, 1, 4500);

INSERT INTO session_seat (event_id, session_id, venue_id, sector_id, row, number, price_tier_id, status)
SELECT 1, 1, venue_id, sector_id, row, number, 1, 'FREE' FROM seat;