CREATE TABLE recipients (
    user_id        uuid                     NOT NULL,
    email          varchar(320),
    full_name      varchar(200),
    phone          varchar(32),
    sms_opt_in     boolean                  NOT NULL,
    deleted        boolean                  NOT NULL,
    last_event_at  timestamp(6) with time zone,
    updated_at     timestamp(6) with time zone NOT NULL,
    version        bigint DEFAULT 0         NOT NULL,
    CONSTRAINT recipients_pkey PRIMARY KEY (user_id)
);

CREATE TABLE notifications (
    id                   uuid                     NOT NULL,
    user_id              uuid                     NOT NULL,
    channel              varchar(16)              NOT NULL,
    template             varchar(64)              NOT NULL,
    recipient            varchar(320)             NOT NULL,
    subject              varchar(255),
    body                 text,
    status               varchar(16)              NOT NULL,
    attempts             smallint                 NOT NULL,
    provider_message_id  varchar(255),
    last_error           text,
    trigger_event_id     uuid                     NOT NULL,
    trigger_event_type   varchar(64)              NOT NULL,
    correlation_id       varchar(255),
    created_at           timestamp(6) with time zone NOT NULL,
    sent_at              timestamp(6) with time zone,
    CONSTRAINT notifications_pkey PRIMARY KEY (id),
    CONSTRAINT one_send_per_event UNIQUE (trigger_event_id, channel, template),
    CONSTRAINT notifications_channel_check CHECK (channel IN ('EMAIL', 'SMS')),
    CONSTRAINT notifications_status_check CHECK (status IN ('QUEUED', 'SENT', 'FAILED')),
    CONSTRAINT notifications_template_check CHECK (template IN ('WELCOME', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED',
        'PAYMENT_COMPLETED', 'PAYMENT_FAILED', 'PAYMENT_REFUNDED', 'TICKET_ISSUED'))
);

CREATE INDEX notifications_by_user ON notifications (user_id, created_at);
CREATE INDEX notifications_retry ON notifications (created_at) WHERE status = 'QUEUED';

-- Inbox: one row per handled event, so a redelivered event is skipped
CREATE TABLE processed_events (
    event_id      uuid                     NOT NULL,
    event_type    varchar(64)              NOT NULL,
    processed_at  timestamp(6) with time zone NOT NULL,
    CONSTRAINT processed_events_pkey PRIMARY KEY (event_id)
);
