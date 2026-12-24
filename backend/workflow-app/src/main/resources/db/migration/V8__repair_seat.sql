-- Existing orders and pending commands continue to apply to the entire room.
ALTER TABLE repair_orders
  ADD COLUMN seat_id BIGINT CHECK (seat_id > 0),
  ADD COLUMN seat_label VARCHAR(40),
  ADD CONSTRAINT repair_seat_snapshot CHECK ((seat_id IS NULL) = (seat_label IS NULL));

ALTER TABLE outbox ADD COLUMN seat_id BIGINT
  CHECK (seat_id IS NULL OR (source_type = 'M3' AND seat_id > 0));
