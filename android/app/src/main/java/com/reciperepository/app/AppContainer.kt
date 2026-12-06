package com.reciperepository.app

import android.content.Context
import androidx.room.Room
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.ai.provider.ModelCatalog
import com.reciperepository.app.ai.search.WebSearch
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.ChatRepository
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.media.engine.MediaWorkDir
import com.reciperepository.app.media.engine.stt.SttModelManager
import com.reciperepository.app.search.LibrarySearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Manual dependency injection: one instance of each long-lived service, built lazily
 * so a cold start touches only what the first screen needs.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /**
     * Work that must outlive the screen that started it (generation, chat answers,
     * imports). Its state lives in Room, so the UI observes the result instead of the job.
     */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One HTTP client: clients derive per-use timeouts from it with newBuilder(). */
    val http: OkHttpClient by lazy { OkHttpClient() }

    val db: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, AppDatabase.NAME).build()
    }
    val images by lazy { ImageStore(appContext) }
    val secrets by lazy { SecretStore.create(appContext) }

    val recipes by lazy { RecipeRepository(db, images) }
    val drafts by lazy { DraftRepository(db, images, recipes) }
    val chats by lazy { ChatRepository(db, recipes) }
    val notes by lazy { NoteRepository(db, images) }
    val settings by lazy { SettingsRepository(db) }
    val librarySearch by lazy { LibrarySearch(recipes, settings) }

    val codexAuth by lazy { CodexAuth(http, secrets) }
    val claudeAuth by lazy { ClaudeAuth(http, secrets) }
    val modelCatalog by lazy { ModelCatalog(http) }
    val webSearch by lazy { WebSearch(http) }

    val sttModels by lazy { SttModelManager(appContext.filesDir, http) }

    /** Startup housekeeping the server does at boot: fail answers a restart orphaned, prune drafts and stale media work. */
    fun startUp() {
        appScope.launch {
            chats.failInterrupted()
            drafts.deleteExpired()
            MediaWorkDir.sweepStale(appContext.cacheDir)
        }
    }
}
