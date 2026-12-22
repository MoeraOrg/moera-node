ALTER TABLE entries ADD COLUMN idempotency_key varchar(128);

-- Postings have no parent. A null index component would allow duplicate keys.
CREATE UNIQUE INDEX entries_idempotency_idx ON entries (
    node_id, owner_name, entry_type, idempotency_key,
    coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid)
) WHERE idempotency_key IS NOT NULL;
