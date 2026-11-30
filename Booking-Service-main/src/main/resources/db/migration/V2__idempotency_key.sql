-- Idempotent POST /api/v1/bookings: the client sends an Idempotency-Key header (e.g. a UUID it generates
-- once per "Book" click). Sending the same request again with the same key returns the booking that was
-- already created instead of creating a second one. The key is unique per user.
ALTER TABLE bookings ADD COLUMN idempotency_key VARCHAR(64);

CREATE UNIQUE INDEX uq_bookings_idempotency_key
    ON bookings (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
