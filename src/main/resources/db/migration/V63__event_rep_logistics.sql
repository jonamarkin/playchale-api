-- Lightweight participant logistics fields for group reps (MyTeam) and organisers,
-- plus revocable accountless rep-link toggle on event groups.
ALTER TABLE event_people
    ADD COLUMN shirt_size    text CHECK (shirt_size IS NULL OR shirt_size IN ('XS','S','M','L','XL','2XL','3XL','YOUTH_S','YOUTH_M','YOUTH_L')),
    ADD COLUMN meal_note     text CHECK (meal_note IS NULL OR length(meal_note) <= 120),
    ADD COLUMN jersey_number text CHECK (jersey_number IS NULL OR length(jersey_number) <= 8);

ALTER TABLE event_groups
    ADD COLUMN rep_link_enabled boolean NOT NULL DEFAULT true;
