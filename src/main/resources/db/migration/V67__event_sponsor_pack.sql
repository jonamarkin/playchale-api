-- Sponsor Value Pack: optional sponsor website URL & tagline, plus privacy-preserving per-event view/click counters.
ALTER TABLE event_sponsors
    ADD COLUMN website_url text,
    ADD COLUMN tagline     text CHECK (tagline IS NULL OR length(tagline) <= 80);

CREATE TABLE event_views (
    event_id uuid NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    day      date NOT NULL,
    kind     text NOT NULL CHECK (kind IN ('public_page', 'board', 'sponsor_click')),
    n        integer NOT NULL DEFAULT 0,
    PRIMARY KEY (event_id, day, kind)
);
