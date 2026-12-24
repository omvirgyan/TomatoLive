-- V5__create_payment_events_schema.sql
-- Payment webhook deduplication and audit table (MySQL 8 / InnoDB)

CREATE TABLE payment_events (
    event_id VARCHAR(128) NOT NULL,
    order_id BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    amount BIGINT NOT NULL,
    received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT pk_payment_events PRIMARY KEY (event_id),
    CONSTRAINT fk_payment_events_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE RESTRICT,
    CONSTRAINT chk_payment_events_amount_non_negative CHECK (amount >= 0),
    INDEX idx_payment_events_order_id (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
