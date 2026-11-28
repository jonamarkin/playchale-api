-- Opt-in Public Event Directory, Admin Featured ("Fokus") flag, and optional Live-Stream links.
ALTER TABLE events
    ADD COLUMN listed_in_directory boolean NOT NULL DEFAULT false,
    ADD COLUMN featured            boolean NOT NULL DEFAULT false,
    ADD COLUMN featured_at         timestamptz,
    ADD COLUMN stream_url          text;

ALTER TABLE event_games
    ADD COLUMN stream_url          text;

CREATE INDEX idx_events_directory ON events (featured DESC, starts_on ASC)
    WHERE listed_in_directory = true AND public_slug IS NOT NULL AND status <> 'cancelled';
