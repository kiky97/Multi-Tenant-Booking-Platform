-- Database-level guarantee against double-booking. The Redis hold and the application-level
-- overlap check both run before the INSERT, so two concurrent requests for overlapping windows
-- could each pass them and both commit. This exclusion constraint makes Postgres reject the second
-- overlapping booking for the same staff member while either is HELD or CONFIRMED.
--
-- btree_gist is needed so the GiST index can combine UUID equality with range overlap.
-- If this migration fails on an existing database, overlapping HELD/CONFIRMED bookings already
-- exist and must be resolved (cancelled) first.

CREATE EXTENSION IF NOT EXISTS btree_gist;

ALTER TABLE bookings ADD CONSTRAINT ex_bookings_staff_no_overlap
    EXCLUDE USING gist (
        staff_id WITH =,
        tstzrange(start_time, end_time, '[)') WITH &&
    ) WHERE (status IN ('HELD', 'CONFIRMED'));

-- Used by the job that releases HELD bookings whose payment was never completed.
CREATE INDEX idx_bookings_status_created ON bookings(status, created_at);
