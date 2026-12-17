-- Cloud hub client: one link per server account, plus the per-document
-- bookkeeping the client loop keeps (hub revision, local sequence applied,
-- and the last-synced body used for conflict merges).
CREATE TABLE cloud_links (
  user_id TEXT PRIMARY KEY NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  hub_url TEXT NOT NULL,
  token TEXT NOT NULL,
  library_key TEXT NOT NULL,
  email TEXT NOT NULL DEFAULT '',
  last_rev INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'idle',
  last_error TEXT NOT NULL DEFAULT '',
  synced_at TEXT,
  devices INTEGER,
  has_passphrase INTEGER CHECK(has_passphrase IS NULL OR has_passphrase IN (0, 1)),
  notice TEXT NOT NULL DEFAULT ''
);

CREATE TABLE cloud_link_docs (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  doc_id TEXT NOT NULL,
  hub_rev INTEGER NOT NULL DEFAULT 0,
  applied_seq INTEGER NOT NULL DEFAULT 0,
  base_deleted INTEGER NOT NULL DEFAULT 0 CHECK(base_deleted IN (0, 1)),
  base_body TEXT,
  PRIMARY KEY (user_id, doc_id)
);
CREATE INDEX cloud_link_docs_feed ON cloud_link_docs(user_id, doc_id);
