-- Assumes no overlapping confirmed bookings exist yet: before V4 nothing prevented them, so an old local
-- database with test data can make this migration fail. Reset it with `docker compose down -v`.
-- Needs permission to create extensions on the database (granted to the owner since PostgreSQL 13).

-- btree_gist lets one GiST index combine "=" on room_id with "&&" (overlaps) on a time range.
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- No two confirmed bookings of the same room may overlap. The database checks this on every insert,
-- so it also holds for concurrent requests. '[)' includes the start and excludes the end:
-- 10:00-11:00 and 11:00-12:00 do not overlap.
ALTER TABLE bookings
    ADD CONSTRAINT ex_bookings_room_time_overlap
        EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
        WHERE (status = 'CONFIRMED');
