-- A player's own photo, uploaded from the app (already squared and shrunk on the phone). Kept out of
-- users, as team crests are kept out of the Team entity: a player is loaded for nearly every page,
-- and the image only when it's shown. users.avatar_url points at it, with its version in the URL.
CREATE TABLE user_photos (
    user_id      uuid        PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    image        bytea       NOT NULL CHECK (length(image) <= 131072),
    content_type text        NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'image/webp')),
    version      timestamptz NOT NULL
);
