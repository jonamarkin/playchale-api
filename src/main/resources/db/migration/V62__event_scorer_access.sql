-- Accountless court/table scorer links with a 6-digit PIN per game.
-- Only SHA-256 hashes of the capability token and PIN are stored; organisers can rotate or revoke at any time.
CREATE TABLE event_game_scorers (
    game_id     uuid PRIMARY KEY REFERENCES event_games(id) ON DELETE CASCADE,
    token_hash  text NOT NULL UNIQUE,
    pin_hash    text NOT NULL,
    label       text,
    created_by  uuid REFERENCES users(id) ON DELETE SET NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    revoked_at  timestamptz
);
