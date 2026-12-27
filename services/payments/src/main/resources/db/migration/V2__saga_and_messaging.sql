SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '60s';

-- ADR-0010: add VOIDED status for payments and correlation_id for every operation.
ALTER TABLE psp_operation
    DROP CONSTRAINT psp_operation_check;

ALTER TABLE psp_operation
    ADD CONSTRAINT psp_operation_status_check CHECK (
        (kind = 'PAYMENT' AND status IN ('INITIATED', 'CREATED', 'AUTHORIZED', 'PROCESSING', 'CAPTURED', 'VOIDED', 'FAILED'))
        OR (kind = 'REFUND' AND status IN ('INITIATED', 'PENDING', 'COMPLETED', 'FAILED'))
    );

ALTER TABLE psp_operation
    ADD COLUMN correlation_id UUID NOT NULL DEFAULT gen_random_uuid();

CREATE INDEX psp_operation_correlation_id ON psp_operation (correlation_id);

-- Store the PayPal authorization id separately so capture and void use the authorization endpoints (ADR-0010).
ALTER TABLE paypal_payment
    ADD COLUMN paypal_authorization_id TEXT UNIQUE;

-- ADR-0008: outbox and inbox tables.
CREATE TABLE outbox (
    id             UUID PRIMARY KEY,
    type           TEXT NOT NULL,
    version        INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    key            TEXT NOT NULL CHECK (key <> ''),
    correlation_id UUID NOT NULL,
    causation_id   UUID NOT NULL,
    payload        TEXT NOT NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    published_at   TIMESTAMPTZ
);

CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;
CREATE INDEX outbox_published_at ON outbox (published_at);

CREATE TABLE inbox (
    message_id  UUID PRIMARY KEY,
    type        TEXT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX inbox_received_at ON inbox (received_at);

-- ADR-0010: PayPal webhook inbox, keyed by PayPal event id.
CREATE TABLE webhook_inbox (
    event_id     TEXT PRIMARY KEY,
    event_type   TEXT NOT NULL,
    resource     TEXT NOT NULL,
    received_at  TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ
);

CREATE INDEX webhook_inbox_unprocessed ON webhook_inbox (received_at) WHERE processed_at IS NULL;
