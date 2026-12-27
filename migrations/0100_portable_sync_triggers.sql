-- Portable sync triggers without UPSERT, scalar subqueries in DML, or
-- computed DELETE/UPDATE keys. Each mutation bumps sync_counter and queues its
-- update through a reserved sync_docs row ('sync:job' upserts a missing row,
-- 'sync:jobu' updates an existing row). BEFORE INSERT intercepts that row and
-- applies it by primary key with RAISE(IGNORE), so no queued row persists.
ALTER TABLE sync_docs ADD COLUMN job_doc_id TEXT;
ALTER TABLE sync_devices ADD COLUMN ignored_recipes INTEGER NOT NULL DEFAULT 0;

CREATE TRIGGER sync_jobs_update BEFORE INSERT ON sync_docs
WHEN NEW.doc_id = 'sync:jobu'
BEGIN
  UPDATE sync_docs SET
    user_id = NEW.user_id,
    kind = NEW.kind,
    recipe_id = NEW.recipe_id,
    seq = NEW.seq,
    deleted = NEW.deleted,
    deleted_at = NEW.deleted_at,
    job_doc_id = NULL
  WHERE doc_id = NEW.job_doc_id;
  SELECT RAISE(IGNORE);
END;

CREATE TRIGGER sync_jobs_upsert BEFORE INSERT ON sync_docs
WHEN NEW.doc_id = 'sync:job'
BEGIN
  UPDATE sync_docs SET
    user_id = NEW.user_id,
    kind = NEW.kind,
    recipe_id = NEW.recipe_id,
    seq = NEW.seq,
    deleted = NEW.deleted,
    deleted_at = NEW.deleted_at,
    job_doc_id = NULL
  WHERE doc_id = NEW.job_doc_id;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT NEW.job_doc_id, NEW.user_id, NEW.kind, NEW.recipe_id, NEW.seq, NEW.deleted, NEW.deleted_at, NULL
  FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.job_doc_id
  WHERE c.id = 1 AND ex.doc_id IS NULL;
  SELECT RAISE(IGNORE);
END;

DROP TRIGGER sync_recipes_insert;
CREATE TRIGGER sync_recipes_insert AFTER INSERT ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'recipe', NEW.id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipes_update;
CREATE TRIGGER sync_recipes_update AFTER UPDATE ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'recipe', NEW.id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipes_delete;
CREATE TRIGGER sync_recipes_delete AFTER DELETE ON recipes
WHEN EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, OLD.user_id, 'recipe', OLD.id, c.seq, 1, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'), OLD.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = OLD.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_blocks_insert;
CREATE TRIGGER sync_recipe_blocks_insert AFTER INSERT ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_blocks_update;
CREATE TRIGGER sync_recipe_blocks_update AFTER UPDATE ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_blocks_delete;
CREATE TRIGGER sync_recipe_blocks_delete AFTER DELETE ON recipe_blocks
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = OLD.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = OLD.recipe_id;
END;
DROP TRIGGER sync_recipe_step_ingredients_insert;
CREATE TRIGGER sync_recipe_step_ingredients_insert AFTER INSERT ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = NEW.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE b.id = NEW.step_id;
END;
DROP TRIGGER sync_recipe_step_ingredients_update;
CREATE TRIGGER sync_recipe_step_ingredients_update AFTER UPDATE ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = NEW.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE b.id = NEW.step_id;
END;
DROP TRIGGER sync_recipe_step_ingredients_delete;
CREATE TRIGGER sync_recipe_step_ingredients_delete AFTER DELETE ON recipe_step_ingredients
WHEN EXISTS (
  SELECT 1 FROM recipe_blocks b
  JOIN recipes r ON r.id = b.recipe_id
  JOIN users u ON u.id = r.user_id
  WHERE b.id = OLD.step_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE b.id = OLD.step_id;
END;
DROP TRIGGER sync_recipe_sources_insert;
CREATE TRIGGER sync_recipe_sources_insert AFTER INSERT ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_sources_update;
CREATE TRIGGER sync_recipe_sources_update AFTER UPDATE ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_sources_delete;
CREATE TRIGGER sync_recipe_sources_delete AFTER DELETE ON recipe_sources
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = OLD.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'recipe', r.id, c.seq, 0, NULL, r.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = r.id WHERE r.id = OLD.recipe_id;
END;
DROP TRIGGER sync_recipe_versions_insert;
CREATE TRIGGER sync_recipe_versions_insert AFTER INSERT ON recipe_versions
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'version', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_versions_update;
CREATE TRIGGER sync_recipe_versions_update AFTER UPDATE ON recipe_versions
WHEN EXISTS (
  SELECT 1 FROM recipes r JOIN users u ON u.id = r.user_id WHERE r.id = NEW.recipe_id
)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, r.user_id, 'version', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM recipes r JOIN sync_counter c ON c.id = 1 LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE r.id = NEW.recipe_id;
END;
DROP TRIGGER sync_recipe_versions_delete;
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
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, COALESCE(o.user_id, p.user_id, r.user_id), 'version', OLD.recipe_id, c.seq, 1, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'), OLD.id FROM sync_counter c
  LEFT JOIN sync_docs o ON o.doc_id = OLD.id
  LEFT JOIN sync_docs p ON p.doc_id = OLD.recipe_id
  LEFT JOIN recipes r ON r.id = OLD.recipe_id
  LEFT JOIN sync_docs ex ON ex.doc_id = OLD.id WHERE c.id = 1;
END;

DROP TRIGGER sync_recipe_notes_insert;
CREATE TRIGGER sync_recipe_notes_insert AFTER INSERT ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'note', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_notes_update;
CREATE TRIGGER sync_recipe_notes_update AFTER UPDATE ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'note', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_notes_delete;
CREATE TRIGGER sync_recipe_notes_delete AFTER DELETE ON recipe_notes
WHEN EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, OLD.user_id, 'note', OLD.recipe_id, c.seq, 1, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'), OLD.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = OLD.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_chat_messages_insert;
CREATE TRIGGER sync_recipe_chat_messages_insert AFTER INSERT ON recipe_chat_messages
WHEN NEW.status <> 'pending'
  AND NEW.change_state <> 'drafting'
  AND EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'chat', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_chat_messages_update;
CREATE TRIGGER sync_recipe_chat_messages_update AFTER UPDATE ON recipe_chat_messages
WHEN NEW.status <> 'pending'
  AND NEW.change_state <> 'drafting'
  AND EXISTS (SELECT 1 FROM users WHERE id = NEW.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, NEW.user_id, 'chat', NEW.recipe_id, c.seq, 0, NULL, NEW.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = NEW.id WHERE c.id = 1;
END;
DROP TRIGGER sync_recipe_chat_messages_delete;
CREATE TRIGGER sync_recipe_chat_messages_delete AFTER DELETE ON recipe_chat_messages
WHEN (OLD.status <> 'pending' AND OLD.change_state <> 'drafting'
      OR EXISTS (SELECT 1 FROM sync_docs WHERE doc_id = OLD.id))
  AND EXISTS (SELECT 1 FROM users WHERE id = OLD.user_id)
BEGIN
  UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;
  INSERT INTO sync_docs(doc_id, user_id, kind, recipe_id, seq, deleted, deleted_at, job_doc_id)
  SELECT CASE WHEN ex.doc_id IS NULL THEN 'sync:job' ELSE 'sync:jobu' END, OLD.user_id, 'chat', OLD.recipe_id, c.seq, 1, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'), OLD.id FROM sync_counter c LEFT JOIN sync_docs ex ON ex.doc_id = OLD.id WHERE c.id = 1;
END;

-- Photo-index lookups by the document a pull rebuilds.
CREATE INDEX sync_photo_index_doc ON sync_photo_index(user_id, kind, doc_id);

-- Exact deletion ledger for backup verification. Append-only; every delete records a row
-- (recreations then deletions increment the count, so stale records never excuse a loss).
CREATE TABLE sync_deletions (
  kind TEXT NOT NULL,
  id TEXT NOT NULL,
  deleted_at TEXT NOT NULL
);
CREATE TRIGGER sync_record_account_delete AFTER DELETE ON users
BEGIN
  INSERT INTO sync_deletions(kind, id, deleted_at)
  VALUES ('account', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_recipe_delete AFTER DELETE ON recipes
BEGIN
  INSERT INTO sync_deletions(kind, id, deleted_at)
  VALUES ('recipe', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_version_delete AFTER DELETE ON recipe_versions
BEGIN
  INSERT INTO sync_deletions(kind, id, deleted_at)
  VALUES ('version', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_note_delete AFTER DELETE ON recipe_notes
BEGIN
  INSERT INTO sync_deletions(kind, id, deleted_at)
  VALUES ('note', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_chat_delete AFTER DELETE ON recipe_chat_messages
BEGIN
  INSERT INTO sync_deletions(kind, id, deleted_at)
  VALUES ('chat', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;

-- Exact legitimate-change ledger for fields that change without updated_at (photos, filing)
-- and for content that should change only through known paths (versions and chat text).
CREATE TABLE sync_changes (
  kind TEXT NOT NULL,
  id TEXT NOT NULL,
  changed_at TEXT NOT NULL
);
CREATE TRIGGER sync_record_recipe_photo AFTER UPDATE OF thumbnail_jpeg ON recipes
WHEN OLD.thumbnail_jpeg IS NOT NEW.thumbnail_jpeg
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('recipe_photo', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_recipe_filing AFTER UPDATE OF folder, cuisine ON recipes
WHEN OLD.folder IS NOT NEW.folder OR OLD.cuisine IS NOT NEW.cuisine
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('recipe_filing', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_note_photo AFTER UPDATE OF photo_jpeg ON recipe_notes
WHEN OLD.photo_jpeg IS NOT NEW.photo_jpeg
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('note_photo', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_version_text AFTER UPDATE OF snapshot, label, version ON recipe_versions
WHEN OLD.snapshot IS NOT NEW.snapshot OR OLD.label IS NOT NEW.label OR OLD.version IS NOT NEW.version
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('version_text', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_chat_text AFTER UPDATE OF content ON recipe_chat_messages
WHEN OLD.content IS NOT NEW.content
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('chat_text', OLD.id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_recipe_step_delete AFTER DELETE ON recipe_blocks
WHEN OLD.section = 'step'
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('step_ingredients', OLD.recipe_id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
CREATE TRIGGER sync_record_recipe_step_insert AFTER INSERT ON recipe_blocks
WHEN NEW.section = 'step'
BEGIN
  INSERT INTO sync_changes(kind, id, changed_at)
  VALUES ('step_ingredients', NEW.recipe_id, strftime('%Y-%m-%dT%H:%M:%S+00:00', 'now'));
END;
