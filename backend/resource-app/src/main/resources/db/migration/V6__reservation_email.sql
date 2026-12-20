-- One subscription per student. Rotating the binding prevents queued messages
-- from following a user to a different address after unsubscribe/rebind.
CREATE TABLE reservation_email_settings (
  user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  address VARCHAR(254) NOT NULL,
  binding UUID NOT NULL,
  code_hash VARCHAR(100),
  expires_at TIMESTAMPTZ,
  failures INTEGER NOT NULL DEFAULT 0,
  CHECK ((code_hash IS NULL) = (expires_at IS NULL))
);

CREATE TABLE reservation_email_limits (
  scope_hash CHAR(64) PRIMARY KEY,
  retry_after TIMESTAMPTZ NOT NULL
);

-- The existing (reservation_id,type) uniqueness also deduplicates mail.
-- Only newly inserted inbox events are queued. Never replay historical plans.
ALTER TABLE reservation_notifications
  ADD COLUMN email_binding UUID,
  ADD COLUMN email_status VARCHAR(16) CHECK (email_status IN
    ('QUEUED','SENDING','ACCEPTED','FAILED','SKIPPED')),
  ADD COLUMN email_attempts INTEGER NOT NULL DEFAULT 0,
  ADD COLUMN email_next_at TIMESTAMPTZ;

CREATE INDEX reservation_email_due ON reservation_notifications(email_next_at,id)
  WHERE email_status IN ('QUEUED','SENDING');
