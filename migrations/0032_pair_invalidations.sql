-- Accounts whose live self-hosted pairing code was invalidated because too
-- many wrong codes were tried server-wide. Settings shows a notice until the
-- account makes a new code.
CREATE TABLE sync_pair_invalidations (
  user_id TEXT PRIMARY KEY NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  invalidated_at TEXT NOT NULL
);
