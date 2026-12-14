-- Apply after schema-postgres.sql. Existing account IDs, emails and hashes are retained.
ALTER TABLE users ALTER COLUMN email DROP NOT NULL;
ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS public_alias VARCHAR(32)
    NOT NULL DEFAULT ('sat_' || substr(replace(gen_random_uuid()::text, '-', ''), 1, 24));
CREATE UNIQUE INDEX IF NOT EXISTS users_public_alias_uq ON users(public_alias);
ALTER TABLE users ADD COLUMN IF NOT EXISTS recovery_digest VARCHAR(64);
CREATE UNIQUE INDEX IF NOT EXISTS users_recovery_uq ON users(recovery_digest) WHERE recovery_digest IS NOT NULL;

-- Reserve a key before creating a user in the same transaction. Retired keys cannot re-register.
CREATE TABLE IF NOT EXISTS nostr_keys (
    pubkey VARCHAR(64) PRIMARY KEY CHECK (pubkey ~ '^[0-9a-f]{64}$'),
    user_id UUID NOT NULL REFERENCES users(id) DEFERRABLE INITIALLY DEFERRED,
    active BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE UNIQUE INDEX IF NOT EXISTS nostr_one_active_key ON nostr_keys(user_id) WHERE active;

CREATE TABLE IF NOT EXISTS login_sessions (
    jti UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS login_sessions_user ON login_sessions(user_id);
CREATE INDEX IF NOT EXISTS login_sessions_expiry ON login_sessions(expires_at);

CREATE OR REPLACE FUNCTION revoke_suspended_sessions() RETURNS trigger LANGUAGE plpgsql AS '
BEGIN
    DELETE FROM login_sessions WHERE user_id = NEW.id;
    RETURN NEW;
END';
DROP TRIGGER IF EXISTS revoke_suspended ON users;
CREATE TRIGGER revoke_suspended AFTER UPDATE OF is_active ON users
    FOR EACH ROW WHEN (NEW.is_active IS NOT TRUE) EXECUTE FUNCTION revoke_suspended_sessions();
