package com.reciperepository.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The single local database. Version 2 mirrors the server's final schema
 * (migrations 0001-0029) minus accounts, sessions, groups, invites, tokens,
 * web-search keys, embeddings, and moments; photos are files, not blobs.
 * `import_runs` is Android-only: the server keeps a video import in memory.
 */
@Database(
    entities = [
        RecipeEntity::class,
        BlockEntity::class,
        StepIngredientEntity::class,
        SourceEntity::class,
        VersionEntity::class,
        VersionCounterEntity::class,
        ThumbnailCandidateEntity::class,
        DraftEntity::class,
        DraftThumbnailEntity::class,
        ChatMessageEntity::class,
        NoteEntity::class,
        SettingEntity::class,
        EndpointEntity::class,
        LoginHealthEntity::class,
        AiJobEntity::class,
        ImportRunEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(AppConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun recipeDao(): RecipeDao
    abstract fun blockDao(): BlockDao
    abstract fun sourceDao(): SourceDao
    abstract fun versionDao(): VersionDao
    abstract fun thumbnailDao(): ThumbnailDao
    abstract fun draftDao(): DraftDao
    abstract fun chatDao(): ChatDao
    abstract fun noteDao(): NoteDao
    abstract fun settingsDao(): SettingsDao
    abstract fun endpointDao(): EndpointDao
    abstract fun loginHealthDao(): LoginHealthDao
    abstract fun aiJobDao(): AiJobDao
    abstract fun importRunDao(): ImportRunDao

    companion object {
        const val NAME = "recipes.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE recipes ADD COLUMN serving_choices_json TEXT NOT NULL DEFAULT ''",
                )
            }
        }
    }
}
