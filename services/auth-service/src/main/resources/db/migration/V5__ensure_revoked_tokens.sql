CREATE TABLE IF NOT EXISTS auth.revoked_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    token VARCHAR(1024) NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE DEFAULT timezone('UTC', now()),
    expires_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_revoked_tokens_token ON auth.revoked_tokens(token);

GRANT SELECT, INSERT, UPDATE, DELETE ON auth.revoked_tokens TO ${db_app_user};
