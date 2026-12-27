-- The state of the purchase saga, three columns of orders (ADR-0010).
-- saga_state: the step the purchase is in; saga_deadline: until when that step may wait,
-- null in the final states; saga_attempts: how many times the current command was sent.
ALTER TABLE orders
    ADD COLUMN saga_state TEXT NOT NULL DEFAULT 'CREATED',
    ADD COLUMN saga_deadline TIMESTAMPTZ,
    ADD COLUMN saga_attempts INTEGER NOT NULL DEFAULT 0;

-- The CHECKs of the table keep the status of the order in the API consistent with the saga:
-- every transition is one local transaction that changes these columns and the status together.
ALTER TABLE orders
    ADD CONSTRAINT orders_saga_state CHECK (
        saga_state IN ('CREATED', 'PENDING_PAYMENT', 'CONFIRMED', 'COMPLETED', 'COMPENSATING', 'FAILED')
    ),
    ADD CONSTRAINT orders_saga_status CHECK (
        (saga_state IN ('CREATED', 'PENDING_PAYMENT', 'CONFIRMED') AND status = 'PENDING')
        OR (saga_state = 'COMPLETED' AND status IN ('PAID', 'CANCELLED'))
        OR (saga_state IN ('COMPENSATING', 'FAILED') AND status = 'FAILED')
    ),
    ADD CONSTRAINT orders_saga_deadline CHECK (
        saga_state IN ('CREATED', 'PENDING_PAYMENT', 'CONFIRMED', 'COMPENSATING') OR saga_deadline IS NULL
    ),
    ADD CONSTRAINT orders_saga_attempts CHECK (saga_attempts >= 0);

-- A partial index on saga_deadline for the orders that are not in a final state keeps the claim cheap (ADR-0010).
CREATE INDEX orders_saga_deadline_pending ON orders (saga_deadline)
    WHERE saga_state NOT IN ('COMPLETED', 'FAILED');

-- The correlation id of the user action that created the order, written by createOrder (ADR-0009).
ALTER TABLE orders
    ADD COLUMN correlation_id UUID NOT NULL DEFAULT gen_random_uuid();

CREATE INDEX orders_correlation_id ON orders (correlation_id);
