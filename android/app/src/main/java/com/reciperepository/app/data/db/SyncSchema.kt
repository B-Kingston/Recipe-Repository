package com.reciperepository.app.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The Android half of the server's 0030_sync schema: the change counter, the
 * document feed, and the triggers that keep them current. Fresh databases get
 * the triggers from AppDatabase's callback; v2 databases get the tables,
 * backfill, and triggers in MIGRATION_2_3.
 */
internal object SyncSchema {

    val createTables: List<String> = listOf(
        """CREATE TABLE IF NOT EXISTS sync_counter (
            id INTEGER PRIMARY KEY NOT NULL CHECK(id = 1),
            seq INTEGER NOT NULL
        )""",
        """CREATE TABLE IF NOT EXISTS sync_docs (
            doc_id TEXT PRIMARY KEY NOT NULL,
            kind TEXT NOT NULL CHECK(kind IN ('recipe','version','note','chat')),
            recipe_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0
        )""",
        "CREATE INDEX IF NOT EXISTS sync_docs_feed ON sync_docs(seq)",
        """CREATE TABLE IF NOT EXISTS link_state (
            id INTEGER PRIMARY KEY NOT NULL CHECK(id = 1),
            hub TEXT NOT NULL,
            hub_url TEXT NOT NULL,
            last_rev INTEGER NOT NULL,
            last_synced_at TEXT,
            last_error TEXT,
            conflict_count INTEGER NOT NULL,
            devices INTEGER,
            has_passphrase INTEGER,
            notice TEXT
        )""",
        """CREATE TABLE IF NOT EXISTS link_docs (
            doc_id TEXT PRIMARY KEY NOT NULL,
            hub_rev INTEGER NOT NULL,
            applied_seq INTEGER NOT NULL
        )""",
    )

    /** Backfill existing library rows once when migrating v2 to v3. */
    val backfill: List<String> = listOf(
        "INSERT OR IGNORE INTO sync_counter(id, seq) VALUES (1, 0)",
        "UPDATE sync_counter SET seq = 1 WHERE id = 1",
        """INSERT OR IGNORE INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
           SELECT id, 'recipe', id, 1, 0 FROM recipes""",
        """INSERT OR IGNORE INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
           SELECT id, 'version', recipe_id, 1, 0 FROM recipe_versions""",
        """INSERT OR IGNORE INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
           SELECT id, 'note', recipe_id, 1, 0 FROM recipe_notes""",
        """INSERT OR IGNORE INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
           SELECT id, 'chat', recipe_id, 1, 0 FROM recipe_chat_messages
           WHERE status <> 'pending' AND change_state <> 'drafting'""",
    )

    val triggers: List<String> = buildList {
        fun bump() = "UPDATE sync_counter SET seq = seq + 1 WHERE id = 1;"
        fun seq() = "(SELECT seq FROM sync_counter WHERE id = 1)"
        fun insertOwned(docId: String, kind: String, recipeId: String, deleted: String) = """
            INSERT INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
            SELECT $docId, '$kind', $recipeId, ${seq()}, $deleted
            WHERE NOT EXISTS (SELECT 1 FROM sync_docs WHERE doc_id = $docId);
        """.trimIndent()
        fun updateOwned(docId: String, kind: String, recipeId: String, deleted: String) = """
            UPDATE sync_docs SET kind = '$kind', recipe_id = $recipeId, seq = ${seq()}, deleted = $deleted
              WHERE doc_id = $docId;
        """.trimIndent()
        fun upsertOwned(docId: String, kind: String, recipeId: String, deleted: String = "0") =
            insertOwned(docId, kind, recipeId, deleted) + "\n" + updateOwned(docId, kind, recipeId, deleted)
        fun touchRecipe(recipeId: String) = """
            INSERT INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
            SELECT r.id, 'recipe', r.id, ${seq()}, 0 FROM recipes r
            WHERE r.id = $recipeId AND NOT EXISTS (SELECT 1 FROM sync_docs WHERE doc_id = r.id);
            UPDATE sync_docs SET seq = ${seq()}
            WHERE doc_id = $recipeId AND EXISTS (SELECT 1 FROM recipes WHERE id = $recipeId);
        """.trimIndent()

        // recipes
        add("""
            CREATE TRIGGER IF NOT EXISTS recipes_sync_ai AFTER INSERT ON recipes BEGIN
              ${bump()}
              ${insertOwned("NEW.id", "recipe", "NEW.id", "0")}
              ${updateOwned("NEW.id", "recipe", "NEW.id", "0")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipes_sync_au AFTER UPDATE ON recipes BEGIN
              ${bump()}
              ${insertOwned("NEW.id", "recipe", "NEW.id", "0")}
              ${updateOwned("NEW.id", "recipe", "NEW.id", "0")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipes_sync_ad AFTER DELETE ON recipes BEGIN
              ${bump()}
              ${insertOwned("OLD.id", "recipe", "OLD.id", "1")}
              ${updateOwned("OLD.id", "recipe", "OLD.id", "1")}
            END
        """.trimIndent())

        // recipe_blocks: a block change bumps its recipe; deletes leave the recipe present.
        for (event in listOf("INSERT", "UPDATE")) {
            add("""
                CREATE TRIGGER IF NOT EXISTS recipe_blocks_sync_${event.lowercase()} AFTER $event ON recipe_blocks BEGIN
                  ${bump()}
                  ${touchRecipe("NEW.recipe_id")}
                END
            """.trimIndent())
        }
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_blocks_sync_delete AFTER DELETE ON recipe_blocks BEGIN
              ${bump()}
              ${touchRecipe("OLD.recipe_id")}
            END
        """.trimIndent())

        // recipe_step_ingredients: find the step's recipe while the block still exists.
        for ((name, ref) in listOf("insert" to "NEW", "update" to "NEW", "delete" to "OLD")) {
            val event = when (name) {
                "insert" -> "INSERT"
                "update" -> "UPDATE"
                else -> "DELETE"
            }
            add("""
                CREATE TRIGGER IF NOT EXISTS recipe_step_ingredients_sync_$name AFTER $event ON recipe_step_ingredients BEGIN
                  ${bump()}
                  INSERT INTO sync_docs(doc_id, kind, recipe_id, seq, deleted)
                    SELECT r.id, 'recipe', r.id, ${seq()}, 0
                    FROM recipe_blocks b JOIN recipes r ON r.id = b.recipe_id
                    WHERE b.id = $ref.step_id
                      AND NOT EXISTS (SELECT 1 FROM sync_docs WHERE doc_id = r.id);
                  UPDATE sync_docs SET seq = ${seq()}
                    WHERE doc_id = (SELECT b.recipe_id FROM recipe_blocks b
                                    JOIN recipes r ON r.id = b.recipe_id WHERE b.id = $ref.step_id);
                END
            """.trimIndent())
        }

        // recipe_sources
        for (event in listOf("INSERT", "UPDATE")) {
            add("""
                CREATE TRIGGER IF NOT EXISTS recipe_sources_sync_${event.lowercase()} AFTER $event ON recipe_sources BEGIN
                  ${bump()}
                  ${touchRecipe("NEW.recipe_id")}
                END
            """.trimIndent())
        }
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_sources_sync_delete AFTER DELETE ON recipe_sources BEGIN
              ${bump()}
              ${touchRecipe("OLD.recipe_id")}
            END
        """.trimIndent())

        // recipe_versions
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_versions_sync_ai AFTER INSERT ON recipe_versions BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "version", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_versions_sync_au AFTER UPDATE ON recipe_versions BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "version", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_versions_sync_ad AFTER DELETE ON recipe_versions BEGIN
              ${bump()}
              ${upsertOwned("OLD.id", "version", "OLD.recipe_id", "1")}
            END
        """.trimIndent())

        // recipe_notes
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_notes_sync_ai AFTER INSERT ON recipe_notes BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "note", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_notes_sync_au AFTER UPDATE ON recipe_notes BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "note", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_notes_sync_ad AFTER DELETE ON recipe_notes BEGIN
              ${bump()}
              ${upsertOwned("OLD.id", "note", "OLD.recipe_id", "1")}
            END
        """.trimIndent())

        // recipe_chat_messages: skip pending rows and drafting states until they settle.
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_chat_messages_sync_ai AFTER INSERT ON recipe_chat_messages
            WHEN NEW.status <> 'pending' AND NEW.change_state <> 'drafting'
            BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "chat", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_chat_messages_sync_au AFTER UPDATE ON recipe_chat_messages
            WHEN NEW.status <> 'pending' AND NEW.change_state <> 'drafting'
            BEGIN
              ${bump()}
              ${upsertOwned("NEW.id", "chat", "NEW.recipe_id")}
            END
        """.trimIndent())
        add("""
            CREATE TRIGGER IF NOT EXISTS recipe_chat_messages_sync_ad AFTER DELETE ON recipe_chat_messages
            WHEN OLD.status <> 'pending' AND OLD.change_state <> 'drafting'
            BEGIN
              ${bump()}
              ${upsertOwned("OLD.id", "chat", "OLD.recipe_id", "1")}
            END
        """.trimIndent())
    }

    fun installFresh(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT OR IGNORE INTO sync_counter(id, seq) VALUES (1, 0)")
        triggers.forEach(db::execSQL)
    }

    fun migrate(db: SupportSQLiteDatabase) {
        createTables.forEach(db::execSQL)
        backfill.forEach(db::execSQL)
        triggers.forEach(db::execSQL)
    }
}
