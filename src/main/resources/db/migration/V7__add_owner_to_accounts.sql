-- The "sub" claim of the owner's token. Null for internal accounts and for accounts
-- created before this migration: only an ADMIN can use those
ALTER TABLE accounts
    ADD COLUMN owner_id VARCHAR(255);

CREATE INDEX idx_accounts_owner_id ON accounts(owner_id);

COMMENT ON COLUMN accounts.owner_id IS 'Token subject of the owner; null if only an ADMIN can use the account';
