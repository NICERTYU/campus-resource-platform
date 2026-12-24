-- NULL keeps historical M3 restrictions and all M2 approvals room-wide.
ALTER TABLE restrictions ADD COLUMN seat_id BIGINT REFERENCES seats(id)
  CHECK (seat_id IS NULL OR source_type = 'M3');
