-- DISPATCHED: the e-mail is handed to the serverless e-mail function, which reports SENT / FAILED back
ALTER TABLE notifications DROP CONSTRAINT notifications_status_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_status_check
    CHECK (status IN ('QUEUED', 'DISPATCHED', 'SENT', 'FAILED'));
