-- Consolation (Plate) brackets for knockout (R1 losers) and pools (non-advancing teams).
ALTER TABLE event_games
    ADD COLUMN plate boolean NOT NULL DEFAULT false;

ALTER TABLE event_matches
    ADD COLUMN bracket text NOT NULL DEFAULT 'main' CHECK (bracket IN ('main', 'plate')),
    DROP CONSTRAINT event_matches_place_in_game,
    ADD CONSTRAINT event_matches_place_in_game UNIQUE NULLS NOT DISTINCT (game_id, pool, bracket, round, slot, third_place);
