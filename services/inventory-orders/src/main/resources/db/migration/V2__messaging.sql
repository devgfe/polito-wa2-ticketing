SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '60s';

-- The messages that leave the service, written with the change they announce (ADR-0004, ADR-0008).
CREATE TABLE outbox (
    id             UUID PRIMARY KEY,           -- the messageId of the message, a UUIDv7: the oldest first
    type           TEXT NOT NULL,
    version        INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    key            TEXT NOT NULL CHECK (key <> ''),
    correlation_id UUID NOT NULL,             -- the user action the message belongs to (ADR-0009)
    causation_id   UUID NOT NULL,             -- the request, the message, the job run or the PayPal event that produced it
    payload        TEXT NOT NULL,             -- the JSON document of the payload
    occurred_at    TIMESTAMPTZ NOT NULL,
    published_at   TIMESTAMPTZ
);

-- The relay claims the unpublished rows, in the order of their id (ADR-0008).
CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;

-- The cleanup deletes the published rows, oldest first (ADR-0008).
CREATE INDEX outbox_published_at ON outbox (published_at);

-- The messages received from the broker, to recognise a redelivery (ADR-0008).
CREATE TABLE inbox (
    message_id  UUID PRIMARY KEY,             -- the messageId of the message
    type        TEXT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX inbox_received_at ON inbox (received_at);
