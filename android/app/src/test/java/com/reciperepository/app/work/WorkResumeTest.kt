package com.reciperepository.app.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.ai.flow.GenerationJobs
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AiJobEntity
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.db.ImportRunEntity
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.engine.frames.AnalyzedFrame
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.evidence.TranscriptSegment
import com.reciperepository.app.media.importer.CAPTION_WAITING
import com.reciperepository.app.media.importer.CaptionSource
import com.reciperepository.app.media.importer.ImportChannel
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportDetails
import com.reciperepository.app.media.importer.ImportLanes
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.media.importer.ImportedPost
import com.reciperepository.app.media.importer.OCR_WAITING
import com.reciperepository.app.media.importer.OnScreenTextLane
import com.reciperepository.app.media.importer.OnScreenTextReading
import com.reciperepository.app.media.importer.PhotoLane
import com.reciperepository.app.media.importer.SPEECH_WAITING
import com.reciperepository.app.media.importer.SpeechLane
import com.reciperepository.app.media.importer.VideoImporter
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Startup keeps the jobs and runs WorkManager will finish and fails only the
 * ones nothing is scheduled for; the surviving ones then complete normally.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkResumeTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var drafts: DraftRepository
    private lateinit var jobs: GenerationJobs
    private lateinit var importer: VideoImporter

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        initWorkManager()
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        val recipes = RecipeRepository(db, images)
        drafts = DraftRepository(db, images, recipes)
        val settings = SettingsRepository(db)
        val secrets: SecretStore = TestSecrets.create(context)
        server = MockWebServer().also { it.start() }
        server.dispatcher = aiDispatcher()
        db.endpointDao().insert(
            EndpointEntity(
                id = ENDPOINT_ID,
                name = "Mock AI",
                spec = OPENAI_COMPATIBLE_SPEC,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "mock-model",
                createdAt = stamp(),
                updatedAt = stamp(),
                authFailedAt = null,
            ),
        )
        settings.setAiProvider(ENDPOINT_ID)
        secrets.putApiKey(ENDPOINT_ID, "sk-mock-key")
        val http = OkHttpClient()
        val backends = AiBackends(http, settings, db.endpointDao(), secrets, CodexAuth(http, secrets), ClaudeAuth(http, secrets))
        val calls = AiCalls(db.endpointDao(), db.loginHealthDao())
        val cleaner = MediaCleaner(backends, calls, settings)
        val generator = RecipeGenerator(backends, calls, settings, drafts, images)
        jobs = GenerationJobs(db, { generator }, drafts) { jobId ->
            enqueueMarker(generationWorkName(jobId))
        }
        importer = VideoImporter(
            db = db,
            cacheDir = context.cacheDir,
            lanes = ImportLanes(
                caption = FakeCaptionSource(),
                speech = FakeSpeechLane(),
                onScreenText = FakeOnScreenTextLane(),
                photos = EmptyPhotoLane(),
            ),
            cleaner = { cleaner },
            generator = { generator },
            drafts = drafts,
            schedule = { runId -> enqueueMarker(importWorkName(runId)) },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        clearImages(context)
    }

    @Test
    fun workWorkManagerStillHoldsSurvivesStartupAndCompletes() = runBlocking {
        val jobId = jobs.start("Shakshuka for four")
        val runId = importer.start(URL, "", ImportOptions())
        // A process death in the middle of the run leaves stale progress behind.
        val stored = requireNotNull(db.importRunDao().find(runId))
        db.importRunDao().update(
            stored.copy(
                stage = ImportStage.Clean.db,
                captionState = ImportChannelState.Found.db,
                captionDetail = "4 words",
                details = AppJson.encodeToString(ImportDetails(transcript = "stale words")),
            ),
        )

        jobs.startUp { id -> isWorkScheduled(context, generationWorkName(id)) }
        importer.startUp { id -> isWorkScheduled(context, importWorkName(id)) }

        assertEquals(AiJobStatus.Pending, requireNotNull(jobs.observe(jobId).first()).status)
        val reset = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Running, reset.status)
        assertEquals(ImportStage.Extract, reset.stage)
        assertEquals(ImportChannel(ImportChannelState.Waiting, CAPTION_WAITING), reset.caption)
        assertEquals(ImportDetails(), reset.details)

        jobs.run(jobId)
        importer.run(runId)

        val job = requireNotNull(jobs.observe(jobId).first())
        assertEquals(AiJobStatus.Done, job.status)
        assertNotNull(job.draftId)
        val run = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Done, run.status)
        assertNotNull(run.draftId)
    }

    @Test
    fun orphanedJobAndRunAreFailedWithTheServerMessage() = runBlocking {
        val jobId = insertPendingJob()
        val runId = insertRunningRun()

        jobs.startUp { id -> isWorkScheduled(context, generationWorkName(id)) }
        importer.startUp { id -> isWorkScheduled(context, importWorkName(id)) }

        val job = requireNotNull(jobs.observe(jobId).first())
        assertEquals(AiJobStatus.Failed, job.status)
        assertEquals("The recipe generation was interrupted. Try again.", job.error)
        val run = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Failed, run.status)
        assertEquals("The video import was interrupted. Try again.", run.errorMessage)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), run.caption)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), run.speech)
    }

    private fun initWorkManager() {
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
        } catch (_: IllegalStateException) {
            // An earlier test in this process already installed the test WorkManager.
        }
    }

    private fun enqueueMarker(name: String) {
        // The delay keeps the marker enqueued: the test scheduler would otherwise finish it.
        val request = OneTimeWorkRequestBuilder<MarkerWorker>()
            .setInitialDelay(1, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
    }

    private fun insertPendingJob(): String {
        val id = newId()
        runBlocking {
            db.aiJobDao().insert(
                AiJobEntity(
                    id = id,
                    kind = "generate",
                    status = AiJobStatus.Pending.db,
                    prompt = "Soup",
                    sourceDraftId = null,
                    draftId = null,
                    error = "",
                    createdAt = stamp(),
                ),
            )
        }
        return id
    }

    private fun insertRunningRun(): String {
        val id = newId()
        runBlocking {
            db.importRunDao().insert(
                ImportRunEntity(
                    id = id,
                    sourceUrl = URL,
                    notes = "",
                    options = AppJson.encodeToString(ImportOptions()),
                    stage = ImportStage.Clean.db,
                    status = ImportStatus.Running.db,
                    captionState = ImportChannelState.Waiting.db,
                    captionDetail = CAPTION_WAITING,
                    speechState = ImportChannelState.Waiting.db,
                    speechDetail = SPEECH_WAITING,
                    ocrState = ImportChannelState.Waiting.db,
                    ocrDetail = OCR_WAITING,
                    errorMessage = "",
                    errorSettings = false,
                    warnings = "[]",
                    details = "{}",
                    draftId = null,
                    createdAt = stamp(),
                    updatedAt = stamp(),
                ),
            )
        }
        return id
    }

    private fun aiDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val cleaning = request.body.readUtf8().contains("strict recipe-evidence cleaning filter")
            return MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(completion(if (cleaning) CLEANED_EVIDENCE else recipeReply()))
        }
    }

    private fun recipeReply(): String = buildJsonObject {
        put("recipe", AppJson.encodeToJsonElement(generatedRecipe()))
        put("sources", AppJson.encodeToJsonElement(emptyList<Source>()))
    }.toString()

    private fun completion(content: String): String = buildJsonObject {
        put(
            "choices",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("finish_reason", "stop")
                        put("message", buildJsonObject { put("content", content) })
                    },
                )
            },
        )
    }.toString()

    private class FakeCaptionSource : CaptionSource {
        override suspend fun fetch(
            url: String,
            withCaption: Boolean,
            needsVideo: Boolean,
            workDir: File,
            warnings: MutableList<String>,
        ): ImportedPost {
            val video = File(workDir, "video.mp4").apply { writeText("video") }
            return ImportedPost("Dal reel", "red lentils and cumin", 42, video, video)
        }
    }

    private class FakeSpeechLane : SpeechLane {
        override fun isAvailable(): Boolean = true

        override suspend fun transcribe(source: File, warnings: MutableList<String>): List<TranscriptSegment> =
            listOf(TranscriptSegment(0.0, 2.0, "Warm the ghee"), TranscriptSegment(2.0, 4.0, "Add the dal"))
    }

    private class FakeOnScreenTextLane : OnScreenTextLane {
        override suspend fun read(
            video: File,
            durationSeconds: Long?,
            warnings: MutableList<String>,
        ): OnScreenTextReading = OnScreenTextReading()
    }

    private class EmptyPhotoLane : PhotoLane {
        override suspend fun candidates(
            video: File,
            ocrSeconds: List<Long>,
            durationSeconds: Long?,
            warnings: MutableList<String>,
            analyzedFrames: List<AnalyzedFrame>,
        ): List<ThumbCandidate> = emptyList()
    }

    private companion object {
        const val URL = "https://www.instagram.com/reel/AbCdEf123/"
        const val ENDPOINT_ID = "mock-endpoint"
        const val CLEANED_EVIDENCE =
            """{"title":"Dal","servings":"4","ingredients":["1 cup red lentils"],"steps":["Simmer until soft."],"timings":[],"relevant_notes":[]}"""
    }
}

/** Marker work: the test only asks WorkManager whether work under a name is unfinished. */
class MarkerWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = Result.success()
}
