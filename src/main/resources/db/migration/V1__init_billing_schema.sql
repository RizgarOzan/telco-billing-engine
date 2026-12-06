CREATE TABLE subscribers (
    subscriber_id VARCHAR(64) PRIMARY KEY,
    msisdn VARCHAR(32) NOT NULL UNIQUE,
    plan_code VARCHAR(32) NOT NULL,
    balance_minor_units BIGINT NOT NULL,
    included_voice_remaining BIGINT NOT NULL,
    included_data_mb_remaining BIGINT NOT NULL,
    included_sms_remaining BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE usage_records (
    event_id VARCHAR(128) PRIMARY KEY,
    subscriber_id VARCHAR(64) NOT NULL REFERENCES subscribers(subscriber_id),
    usage_type VARCHAR(16) NOT NULL,
    quantity BIGINT NOT NULL,
    roaming BOOLEAN NOT NULL DEFAULT FALSE,
    covered_by_bundle BIGINT NOT NULL,
    billable_units BIGINT NOT NULL,
    charge_minor_units BIGINT NOT NULL,
    balance_after_minor_units BIGINT NOT NULL,
    rated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_usage_records_subscriber_time
    ON usage_records (subscriber_id, rated_at DESC);

CREATE TABLE outbox_events (
    id VARCHAR(64) PRIMARY KEY,
    aggregate_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    topic VARCHAR(128) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    retry_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX idx_outbox_status_created
    ON outbox_events (status, created_at);
