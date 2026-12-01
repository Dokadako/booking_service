-- Rooms are deactivated instead of deleted, so their past bookings keep pointing at them.
ALTER TABLE rooms ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;

-- Names must be unique among active rooms only: a deactivated room's name can be reused.
DROP INDEX ux_rooms_name_lower;
CREATE UNIQUE INDEX ux_rooms_name_lower_active ON rooms (LOWER(name)) WHERE active;
