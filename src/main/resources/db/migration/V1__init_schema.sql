CREATE TABLE seats (
    id         UUID        NOT NULL,
    event_id   UUID        NOT NULL,
    seat_no    VARCHAR(32) NOT NULL,
    status     VARCHAR(16) NOT NULL,
    held_by    UUID,
    held_until TIMESTAMPTZ,
    version    BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT pk_seats PRIMARY KEY (id),
    CONSTRAINT uq_seats_event_id_seat_no UNIQUE (event_id, seat_no),
    CONSTRAINT ck_seats_status CHECK (status IN ('AVAILABLE', 'HELD', 'SOLD'))
);

CREATE INDEX idx_seats_event_id_status ON seats (event_id, status);

CREATE TABLE reservations (
    id         UUID        NOT NULL,
    seat_id    UUID        NOT NULL,
    user_id    UUID        NOT NULL,
    status     VARCHAR(16) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_reservations PRIMARY KEY (id),
    CONSTRAINT fk_reservations_seat_id FOREIGN KEY (seat_id) REFERENCES seats (id),
    CONSTRAINT ck_reservations_status CHECK (status IN ('ACTIVE', 'CONFIRMED', 'EXPIRED', 'CANCELLED'))
);

CREATE INDEX idx_reservations_seat_id ON reservations (seat_id);
CREATE INDEX idx_reservations_user_id ON reservations (user_id);

-- http_status and response_body stay NULL until the request has finished.
CREATE TABLE idempotency_records (
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    http_status     INTEGER,
    response_body   JSONB,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_idempotency_records PRIMARY KEY (idempotency_key),
    CONSTRAINT ck_idempotency_records_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED'))
);

CREATE TABLE outbox_events (
    id           UUID         NOT NULL,
    aggregate_id VARCHAR(255) NOT NULL,
    event_type   VARCHAR(100) NOT NULL,
    payload      JSONB        NOT NULL,
    status       VARCHAR(16)  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_outbox_events PRIMARY KEY (id),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED'))
);

-- Serves the relay: WHERE status = 'PENDING' ORDER BY created_at LIMIT n FOR UPDATE SKIP LOCKED.
CREATE INDEX idx_outbox_events_pending_created_at ON outbox_events (created_at) WHERE status = 'PENDING';

CREATE TABLE processed_events (
    event_id     UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_processed_events PRIMARY KEY (event_id)
);
