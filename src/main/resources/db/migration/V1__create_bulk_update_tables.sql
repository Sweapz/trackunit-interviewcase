CREATE TABLE bulk_update (
    id UUID PRIMARY KEY,
    account_id VARCHAR NOT NULL,
    setting_key VARCHAR NOT NULL,
    requested_value VARCHAR,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reverts_bulk_update_id UUID,
    CONSTRAINT fk_bulk_update_original FOREIGN KEY (reverts_bulk_update_id) REFERENCES bulk_update (id),
    CONSTRAINT uq_bulk_update_original UNIQUE (reverts_bulk_update_id)
);

CREATE TABLE device_update (
    id UUID PRIMARY KEY,
    bulk_update_id UUID NOT NULL,
    serial_number VARCHAR NOT NULL,
    previous_value VARCHAR,
    requested_value VARCHAR,
    reported_value VARCHAR,
    command_id VARCHAR,
    state VARCHAR NOT NULL,
    reason VARCHAR,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    dispatch_started_at TIMESTAMP WITH TIME ZONE,
    sent_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    timed_out_at TIMESTAMP WITH TIME ZONE,
    acknowledged_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_device_update_bulk_update FOREIGN KEY (bulk_update_id) REFERENCES bulk_update (id),
    CONSTRAINT uq_device_update_bulk_serial UNIQUE (bulk_update_id, serial_number),
    CONSTRAINT uq_device_update_command UNIQUE (command_id)
);

CREATE INDEX ix_device_update_state_dispatch_started_at ON device_update (state, dispatch_started_at);
CREATE INDEX ix_device_update_serial_created_at ON device_update (serial_number, created_at);
