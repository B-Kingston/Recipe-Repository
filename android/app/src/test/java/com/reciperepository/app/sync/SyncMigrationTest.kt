package com.reciperepository.app.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncMigrationTest {

    @Test
    fun migratesV2ToV3WithBackfillAndTriggers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "sync-migration-test.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(file, null)
        val schema = Json.parseToJsonElement(
            javaClass.classLoader!!.getResource("com.reciperepository.app.data.db.AppDatabase/2.json")!!
                .readText(),
        ).jsonObject
        val database = schema["database"]!!.jsonObject
        sqlite.execSQL("PRAGMA foreign_keys = ON")
        for (element in database["entities"]!!.jsonArray) {
            val entity = element.jsonObject
            val table = entity["tableName"]!!.jsonPrimitive.content
            sqlite.execSQL(entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                val sql = index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                sqlite.execSQL(sql)
            }
        }
        sqlite.execSQL(
            """INSERT INTO recipes(id, title, description, servings, prep_minutes, cook_minutes,
               created_at, updated_at, chart_json, plate_name, folder, cuisine, thumbnail_path,
               serving_choices_json) VALUES ('r1','Shakshuka','',4,10,20,
               '2026-12-01T00:00:00Z','2026-12-01T00:00:00Z','','Shakshuka','','',NULL,'')""",
        )
        sqlite.execSQL(
            """INSERT INTO recipe_blocks(id, recipe_id, section, position, text, quantity, unit, optional)
               VALUES ('b1','r1','ingredient',0,'eggs','6','',0)""",
        )
        sqlite.execSQL(
            """INSERT INTO recipe_versions(id, recipe_id, version, label, snapshot, created_at)
               VALUES ('v1','r1',1,'Original recipe','{}','2026-12-01T00:00:00Z')""",
        )
        sqlite.execSQL(
            """INSERT INTO recipe_notes(id, recipe_id, version, body, photo_path, chat_message_id, created_at, updated_at)
               VALUES ('n1','r1',NULL,'Less salt',NULL,NULL,'2026-12-01T00:00:00Z','2026-12-01T00:00:00Z')""",
        )
        sqlite.execSQL(
            """INSERT INTO recipe_chat_messages(id, recipe_id, role, content, status, change_label, change_state,
               proposal_json, proposal_base, sources_json, created_at)
               VALUES ('c1','r1','user','Question?','done','','','','','','2026-12-01T00:00:00Z')""",
        )
        sqlite.execSQL(
            """INSERT INTO recipe_chat_messages(id, recipe_id, role, content, status, change_label, change_state,
               proposal_json, proposal_base, sources_json, created_at)
               VALUES ('c2','r1','assistant','','pending','','','','','','2026-12-01T00:00:00Z')""",
        )
        sqlite.version = 2
        sqlite.close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.CALLBACK)
            .build()
        try {
            val docs = db.syncDao().allDocs().associateBy { it.docId }
            assertEquals(setOf("r1", "v1", "n1", "c1"), docs.keys)
            docs.values.forEach {
                assertFalse(it.deleted)
                assertEquals(1L, it.seq)
            }
            assertNull("pending chat rows are left out of the backfill", docs["c2"])

            val raw = db.openHelper.writableDatabase
            raw.execSQL("UPDATE recipes SET title = 'Changed' WHERE id = 'r1'")
            assertTrue((db.syncDao().doc("r1")?.seq ?: 0) > 1)

            db.recipeDao().delete("r1")
            assertTrue(db.syncDao().doc("r1")?.deleted == true)
            assertTrue(db.syncDao().doc("v1")?.deleted == true)
            assertTrue(db.syncDao().doc("n1")?.deleted == true)
            assertTrue(db.syncDao().doc("c1")?.deleted == true)
            assertNotNull(db.syncDao().doc("r1"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
