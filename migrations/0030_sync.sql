-- Library sync for the self-hosted hub (SYNC.md, sync/SCHEMA.md).
--
-- sync_docs tracks one row per synced document. SQLite triggers keep it in
-- step with the recipe tables so handlers never have to remember to bump a
-- revision. sync_counter is a single global sequence; a document's rev is the
-- last seq recorded in sync_docs. deleted_at records when a tombstone was
-- written so old tombstones can be pruned after 180 days.

CREATE TABLE sync_counter (
  id INTEGER PRIMARY KEY CHECK(id = 1),
  seq INTEGER NOT NULL
);
INSERT INTO sync_counter VALUES (1, 0);

CREATE TABLE sync_docs (
  doc_id TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  kind TEXT NOT NULL CHECK(kind IN ('recipe', 'version', 'note', 'chat')),
  recipe_id TEXT NOT NULL,
  seq INTEGER NOT NULL,
  deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0, 1)),
  deleted_at TEXT
);
CREATE INDEX sync_docs_feed ON sync_docs(user_id, seq);

-- A device linked to this hub. Only the SHA-256 of its token is stored.
CREATE TABLE sync_devices (
  id TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  created_at TEXT NOT NULL,
  last_seen_at TEXT NOT NULL
);
CREATE INDEX sync_devices_user ON sync_devices(user_id);

-- One-time pairing codes shown as a QR in Settings. Only the SHA-256 of the
-- code is stored.
CREATE TABLE sync_pair_codes (
  code_hash TEXT PRIMARY KEY NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  expires_at TEXT NOT NULL
);
CREATE INDEX sync_pair_codes_user ON sync_pair_codes(user_id);

-- Client-uploaded photo blobs, keyed by their SHA-256 hex. Rows live only
-- until a push applies them into a recipe or note (or until the hourly prune
-- drops unreferenced uploads older than 24 hours); the photo bytes themselves
-- live in the recipe/note tables.
CREATE TABLE sync_blobs (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  id TEXT NOT NULL,
  jpeg BLOB NOT NULL,
  created_at TEXT NOT NULL,
  PRIMARY KEY (user_id, id)
);

-- Bytes-free map from a photo blob id to the recipe or note row that holds
-- its bytes, so GET/HEAD /v1/blobs/{id} need not scan every photo.
CREATE TABLE sync_photo_index (
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  blob_id TEXT NOT NULL,
  kind TEXT NOT NULL CHECK(kind IN ('recipe', 'note')),
  doc_id TEXT NOT NULL,
  PRIMARY KEY (user_id, blob_id, kind, doc_id)
);

-- The highest pruned tombstone seq per account. A replica asking for changes
-- older than this must reset and pull everything again.
CREATE TABLE sync_tombstone_horizon (
  user_id TEXT PRIMARY KEY NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  seq INTEGER NOT NULL
);

-- ---------------------------------------------------------------------------
-- Recipe documents
-- ---------------------------------------------------------------------------

CREATE TRIGGER sync_recipes_insert AFTER INSERT ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'recipe', NEW.id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipes_update AFTER UPDATE ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'recipe', NEW.id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipes_delete AFTER DELETE ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (OLD.id, OLD.user_id, 'recipe', OLD.id, (SELECT seq FROM sync_counter), 1,
          strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'))
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 1,
    deleted_at = excluded.deleted_at;
END;

-- Block, source, and step-ingredient changes bump their owning recipe's
-- document. When a recipe is deleted, the recipe's own delete trigger handles
-- the tombstone, and the cascaded child deletes find no recipe row to bump.
CREATE TRIGGER sync_recipe_blocks_insert AFTER INSERT ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_blocks_update AFTER UPDATE ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_blocks_delete AFTER DELETE ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = OLD.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = OLD.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_step_ingredients_insert AFTER INSERT ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = NEW.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id
  WHERE b.id = NEW.step_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_step_ingredients_update AFTER UPDATE ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = NEW.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id
  WHERE b.id = NEW.step_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_step_ingredients_delete AFTER DELETE ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = OLD.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id
  WHERE b.id = OLD.step_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_sources_insert AFTER INSERT ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_sources_update AFTER UPDATE ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_sources_delete AFTER DELETE ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = OLD.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT r.id, r.user_id, 'recipe', r.id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = OLD.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

-- ---------------------------------------------------------------------------
-- Version, note, and chat documents
-- ---------------------------------------------------------------------------

CREATE TRIGGER sync_recipe_versions_insert AFTER INSERT ON recipe_versions
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT NEW.id, r.user_id, 'version', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_versions_update AFTER UPDATE ON recipe_versions
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT NEW.id, r.user_id, 'version', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL
  FROM recipes r WHERE r.id = NEW.recipe_id
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_versions_delete AFTER DELETE ON recipe_versions
WHEN EXISTS (
  SELECT 1 FROM users u
  WHERE u.id = COALESCE(
    (SELECT user_id FROM sync_docs WHERE doc_id = OLD.id),
    (SELECT user_id FROM sync_docs WHERE doc_id = OLD.recipe_id),
    (SELECT r.user_id FROM recipes r WHERE r.id = OLD.recipe_id)
  )
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  SELECT OLD.id,
         COALESCE(
           (SELECT user_id FROM sync_docs WHERE doc_id = OLD.id),
           (SELECT user_id FROM sync_docs WHERE doc_id = OLD.recipe_id),
           (SELECT r.user_id FROM recipes r WHERE r.id = OLD.recipe_id)
         ),
         'version', OLD.recipe_id, (SELECT seq FROM sync_counter), 1,
         strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now')
  WHERE COALESCE(
    (SELECT user_id FROM sync_docs WHERE doc_id = OLD.id),
    (SELECT user_id FROM sync_docs WHERE doc_id = OLD.recipe_id),
    (SELECT r.user_id FROM recipes r WHERE r.id = OLD.recipe_id)
  ) IS NOT NULL
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 1,
    deleted_at = excluded.deleted_at;
END;

CREATE TRIGGER sync_recipe_notes_insert AFTER INSERT ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'note', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_notes_update AFTER UPDATE ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'note', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_notes_delete AFTER DELETE ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (OLD.id, OLD.user_id, 'note', OLD.recipe_id, (SELECT seq FROM sync_counter), 1,
          strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'))
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 1,
    deleted_at = excluded.deleted_at;
END;

-- Pending answers and drafting change rows are not synced until they settle.
CREATE TRIGGER sync_recipe_chat_messages_insert AFTER INSERT ON recipe_chat_messages
WHEN NEW.status <> 'pending'
  AND NEW.change_state <> 'drafting'
  AND EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'chat', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_chat_messages_update AFTER UPDATE ON recipe_chat_messages
WHEN NEW.status <> 'pending'
  AND NEW.change_state <> 'drafting'
  AND EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (NEW.id, NEW.user_id, 'chat', NEW.recipe_id, (SELECT seq FROM sync_counter), 0, NULL)
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 0,
    deleted_at = NULL;
END;

CREATE TRIGGER sync_recipe_chat_messages_delete AFTER DELETE ON recipe_chat_messages
WHEN (OLD.status <> 'pending' AND OLD.change_state <> 'drafting'
      OR EXISTS (SELECT 1 FROM sync_docs WHERE doc_id = OLD.id))
  AND EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
  VALUES (OLD.id, OLD.user_id, 'chat', OLD.recipe_id, (SELECT seq FROM sync_counter), 1,
          strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'))
  ON CONFLICT(doc_id) DO UPDATE SET
    user_id = excluded.user_id,
    kind = excluded.kind,
    recipe_id = excluded.recipe_id,
    seq = excluded.seq,
    deleted = 1,
    deleted_at = excluded.deleted_at;
END;

-- ---------------------------------------------------------------------------
-- Backfill existing libraries so a server upgraded with recipes already in
-- the database keeps them all in the sync feed.
-- ---------------------------------------------------------------------------

WITH docs AS (
  SELECT r.id AS doc_id, r.user_id AS user_id, 'recipe' AS kind,
         r.id AS recipe_id, r.created_at AS at, 1 AS ord
  FROM recipes r JOIN users u ON u.id = r.user_id
  UNION ALL
  SELECT v.id, r.user_id, 'version', v.recipe_id, v.created_at, 2
  FROM recipe_versions v
  JOIN recipes r ON r.id = v.recipe_id
  JOIN users u ON u.id = r.user_id
  UNION ALL
  SELECT n.id, n.user_id, 'note', n.recipe_id, n.created_at, 3
  FROM recipe_notes n
  JOIN recipes r ON r.id = n.recipe_id
  JOIN users u ON u.id = r.user_id
  UNION ALL
  SELECT c.id, c.user_id, 'chat', c.recipe_id, c.created_at, 4
  FROM recipe_chat_messages c
  JOIN recipes r ON r.id = c.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE c.status <> 'pending' AND c.change_state <> 'drafting'
)
INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at)
SELECT doc_id, user_id, kind, recipe_id,
       (SELECT seq FROM sync_counter) + ROW_NUMBER() OVER (ORDER BY ord, at, doc_id),
       0, NULL
FROM docs;

UPDATE sync_counter
SET seq = (SELECT COALESCE(MAX(seq), 0) FROM sync_docs)
WHERE id = 1;
