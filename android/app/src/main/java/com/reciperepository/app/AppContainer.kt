package com.reciperepository.app

import android.content.Context
import androidx.room.Room
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.AiLogins
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.ai.flow.GenerationWorker
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.ModelDiscovery
import com.reciperepository.app.ai.flow.RecipeChat
import com.reciperepository.app.ai.flow.RecipeGenerator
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
import com.reciperepository.app.media.engine.audio.AudioDecoder
import com.reciperepository.app.media.engine.download.VideoDownloader
import com.reciperepository.app.media.engine.download.YoutubeDlpRunner
import com.reciperepository.app.media.engine.page.PageMetadataFetcher
import com.reciperepository.app.media.engine.stt.SttModelManager
import com.reciperepository.app.media.importer.FramePhotoLane
import com.reciperepository.app.media.importer.ImportLanes
import com.reciperepository.app.media.importer.ImportWorker
import com.reciperepository.app.media.importer.MlKitOnScreenTextLane
import com.reciperepository.app.media.importer.SherpaSpeechLane
import com.reciperepository.app.media.importer.VideoImporter
import com.reciperepository.app.media.importer.YtDlpCaptionSource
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

    private val aiBackends by lazy { AiBackends(http, settings, db.endpointDao(), secrets, codexAuth, claudeAuth) }
    private val aiCalls by lazy { AiCalls(db.endpointDao(), db.loginHealthDao()) }

    /** The import flow generates from its cleaned evidence through this. */
    val recipeGenerator by lazy { RecipeGenerator(aiBackends, aiCalls, settings, drafts, images) }

    /** The Add-recipe and draft-alteration flows: they become drafts, surviving the screen leaving. */
    val generationJobs by lazy {
        GenerationJobs(db, recipeGenerator, drafts) { jobId ->
            GenerationWorker.enqueue(appContext, jobId)
        }
    }

    val recipeChat by lazy {
        RecipeChat(appScope, aiBackends, aiCalls, settings, secrets, webSearch, chats, recipes, notes)
    }
    val mediaCleaner by lazy { MediaCleaner(aiBackends, aiCalls, settings) }
    val aiLogins by lazy {
        AiLogins(modelCatalog, db.endpointDao(), db.loginHealthDao(), secrets, codexAuth, claudeAuth)
    }
    val aiModels by lazy { ModelDiscovery(modelCatalog, db.endpointDao(), secrets) }
    val aiSetup by lazy {
        AiSetup(settings, secrets, db.endpointDao(), db.loginHealthDao(), aiModels, aiLogins, mediaCleaner, codexAuth, claudeAuth)
    }

    val sttModels by lazy { SttModelManager(appContext.filesDir, http) }

    /** Video imports: a persisted run the import page observes, run by [ImportWorker]. */
    val videoImporter by lazy {
        VideoImporter(
            db = db,
            cacheDir = appContext.cacheDir,
            lanes = ImportLanes(
                caption = YtDlpCaptionSource(
                    VideoDownloader(YoutubeDlpRunner(appContext)),
                    PageMetadataFetcher(),
                ),
                speech = SherpaSpeechLane(AudioDecoder(), sttModels),
                onScreenText = MlKitOnScreenTextLane(),
                photos = FramePhotoLane(),
            ),
            cleaner = mediaCleaner,
            generator = recipeGenerator,
            drafts = drafts,
            schedule = { runId -> ImportWorker.enqueue(appContext, runId) },
        )
    }

    /** Startup housekeeping the server does at boot: fail answers, generations and imports a restart orphaned, prune drafts and stale media work. */
    fun startUp() {
        appScope.launch {
            chats.failInterrupted()
            generationJobs.failPending()
            drafts.deleteExpired()
            videoImporter.startUp()
            MediaWorkDir.sweepStale(appContext.cacheDir)
        }
    }
}
