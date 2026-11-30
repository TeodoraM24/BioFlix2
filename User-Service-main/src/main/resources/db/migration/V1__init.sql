CREATE TABLE users (
    id          uuid                     NOT NULL,
    auth0_sub   varchar(128)             NOT NULL,
    email       varchar(320)             NOT NULL,
    full_name   varchar(200)             NOT NULL,
    phone       varchar(32),
    role        varchar(255)             NOT NULL,
    sms_opt_in  boolean                  NOT NULL,
    created_at  timestamp(6) with time zone NOT NULL,
    updated_at  timestamp(6) with time zone NOT NULL,
    deleted_at  timestamp(6) with time zone,
    CONSTRAINT users_pkey PRIMARY KEY (id),
    CONSTRAINT users_auth0_sub_key UNIQUE (auth0_sub),
    CONSTRAINT users_role_check CHECK (role IN ('CUSTOMER', 'ADMIN'))
);

-- E-mail is unique (case-insensitive) among users that are not deleted
CREATE UNIQUE INDEX users_email_active ON users (lower(email)) WHERE deleted_at IS NULL;

CREATE TABLE outbox_events (
    id            uuid                     NOT NULL,
    aggregate_id  uuid                     NOT NULL,
    event_type    varchar(64)              NOT NULL,
    payload       jsonb                    NOT NULL,
    created_at    timestamp(6) with time zone NOT NULL,
    published_at  timestamp(6) with time zone,
    attempts      integer                  NOT NULL,
    last_error    varchar(1000),
    CONSTRAINT outbox_events_pkey PRIMARY KEY (id)
);

CREATE INDEX outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;
