-- Youth-safe & non-competitive mode toggles on events.
ALTER TABLE events
    ADD COLUMN hide_standings    boolean NOT NULL DEFAULT false,
    ADD COLUMN mask_public_names boolean NOT NULL DEFAULT false;
