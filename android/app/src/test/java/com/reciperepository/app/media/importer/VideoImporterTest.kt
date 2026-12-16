package com.reciperepository.app.media.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.reciperepository.app.TestSecrets
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiBackends
import com.reciperepository.app.ai.flow.AiCalls
import com.reciperepository.app.ai.flow.MediaCleaner
import com.reciperepository.app.ai.flow.RecipeGenerator
import com.reciperepository.app.ai.oauth.ClaudeAuth
import com.reciperepository.app.ai.oauth.CodexAuth
import com.reciperepository.app.data.clearImages
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.data.db.ImportRunEntity
import com.reciperepository.app.data.fakeJpeg
import com.reciperepository.app.data.generatedRecipe
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.SecretStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.testDatabase
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.media.engine.frames.AnalyzedFrame
import com.reciperepository.app.media.engine.frames.ThumbCandidate
import com.reciperepository.app.media.evidence.DESCRIPTION_MAX_CHARS
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.OCR_MAX_CHARS
import com.reciperepository.app.media.evidence.OcrSnippet
import com.reciperepository.app.media.evidence.TRANSCRIPT_MAX_CHARS
import com.reciperepository.app.media.evidence.TranscriptSegment
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.string
import io.kotest.property.checkAll
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoImporterTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var secrets: SecretStore
    private lateinit var settings: SettingsRepository
    private lateinit var drafts: DraftRepository
    private lateinit var cleaner: MediaCleaner
    private lateinit var generator: RecipeGenerator

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        clearImages(context)
        db = testDatabase(context)
        val images = ImageStore(context)
        val recipes = RecipeRepository(db, images)
        drafts = DraftRepository(db, images, recipes)
        settings = SettingsRepository(db)
        secrets = TestSecrets.create(context)
        server = MockWebServer().also { it.start() }
        val http = OkHttpClient()
        val backends = AiBackends(
            http,
            settings,
            db.endpointDao(),
            secrets,
            CodexAuth(http, secrets),
            ClaudeAuth(http, secrets),
        )
        val calls = AiCalls(db.endpointDao(), db.loginHealthDao())
        cleaner = MediaCleaner(backends, calls, settings)
        generator = RecipeGenerator(backends, calls, settings, drafts, images)
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
        clearImages(context)
    }

    @Test
    fun aFullImportFindsEveryChannelAndStoresTheDraftWithItsPhotos(): Unit = runBlocking {
        connect()
        server.enqueue(jsonResponse(completion(CLEANED_EVIDENCE)))
        server.enqueue(jsonResponse(completion(recipeReply())))
        val importer = importer()

        val runId = importer.start(URL, "extra context", ImportOptions())
        val photosAtDraft = CompletableDeferred<Int>()
        val watcher = launch {
            importer.observe(runId).collect { observed ->
                val draftId = observed?.draftId ?: return@collect
                if (!photosAtDraft.isCompleted) photosAtDraft.complete(drafts.thumbnails(draftId).size)
            }
        }
        importer.run(runId)
        val photosWhenDraftFirstAppeared = withTimeout(5_000) { photosAtDraft.await() }
        watcher.cancel()
        assertEquals(1, photosWhenDraftFirstAppeared)

        val run = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Done, run.status)
        assertEquals(ImportStage.Generate, run.stage)
        assertEquals(ImportChannel(ImportChannelState.Found, "4 words"), run.caption)
        assertEquals(ImportChannel(ImportChannelState.Found, "6 words"), run.speech)
        assertEquals(ImportChannel(ImportChannelState.Found, "1 card"), run.onScreenText)
        assertTrue(run.warnings.isEmpty())
        assertEquals("Warm the ghee Add the dal", run.details.transcript)
        assertEquals(
            listOf(ImportCapture(1, "1 cup red lentils", "1 cup red lentils")),
            run.details.captures,
        )
        assertEquals(CLEANED_TEXT, run.details.cleanedRecipeText)

        val draftId = requireNotNull(run.draftId)
        val draft = drafts.findDraft(draftId)
        assertEquals(listOf(Source("Dal reel", URL)), draft.sources)
        val evidence = AppJson.decodeFromString<MediaEvidence>(draft.evidenceJson)
        assertEquals("red lentils and cumin", evidence.description)
        assertEquals("Warm the ghee Add the dal", evidence.audioTranscript)
        assertEquals(listOf(OcrSnippet(1, "1 cup red lentils")), evidence.ocr)
        assertEquals(CLEANED_TEXT, evidence.cleanedRecipeText)
        val photos = drafts.thumbnails(draftId)
        assertEquals(listOf(2L), photos.map { it.seconds })

        val cleanerRequest = server.takeRequest().body.readUtf8()
        assertTrue(cleanerRequest.contains("strict recipe-evidence cleaning filter"))
        assertTrue(cleanerRequest.contains("POST DESCRIPTION"))
        val generatorRequest = server.takeRequest().body.readUtf8()
        assertTrue(generatorRequest.contains("CLEANED RECIPE-ONLY VIDEO EVIDENCE"))
        assertTrue(generatorRequest.contains("USER'S ADDITIONAL CONTEXT"))
    }

    @Test
    fun captionOnlyImportDoesNotAskForTheVideo() = runBlocking {
        connect()
        serveAi()
        var requestedVideo: Boolean? = null
        val caption = object : CaptionSource {
            override suspend fun fetch(
                url: String,
                withCaption: Boolean,
                needsVideo: Boolean,
                workDir: File,
                warnings: MutableList<String>,
            ): ImportedPost {
                requestedVideo = needsVideo
                return ImportedPost("Dal reel", "red lentils and cumin", 42, video = null, audioSource = null)
            }
        }
        val importer = importer(
            caption = caption,
            speech = FakeSpeechLane(available = false),
            ocr = FakeOnScreenTextLane(),
        )
        val runId = importer.start(
            URL,
            "",
            ImportOptions(caption = true, speech = false, onScreenText = false),
        )
        importer.run(runId)

        val run = requireNotNull(importer.observe(runId).first())
        assertEquals(false, requestedVideo)
        assertEquals(ImportStatus.Done, run.status)
        assertEquals(drafts.thumbnails(requireNotNull(run.draftId)).size, 0)
        assertEquals(ImportChannel(ImportChannelState.Skipped, "Skipped"), run.speech)
        assertEquals(ImportChannel(ImportChannelState.Skipped, "Skipped"), run.onScreenText)
    }

    @Test
    fun audioLaneFailuresAreContainedAndAMissingModelSkipsTheChannel(): Unit = runBlocking {
        connect()
        server.enqueue(jsonResponse(completion(CLEANED_EVIDENCE)))
        server.enqueue(jsonResponse(completion(recipeReply())))
        val importer = importer(
            speech = FakeSpeechLane(failure = IllegalStateException("the decoder stopped")),
        )

        val runId = importer.start(
            URL,
            "",
            ImportOptions(caption = true, speech = true, onScreenText = false),
        )
        importer.run(runId)

        val run = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Done, run.status)
        assertNotNull(run.draftId)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), run.speech)
        assertEquals(ImportChannel(ImportChannelState.Skipped, "Skipped"), run.onScreenText)
        assertEquals(ImportChannel(ImportChannelState.Found, "4 words"), run.caption)
        assertTrue(run.warnings.contains("The audio analysis stopped unexpectedly."))
        assertTrue(
            run.warnings.contains(
                "No local audio transcript was available; the draft uses the description and OCR.",
            ),
        )
        assertTrue(run.details.transcript.isEmpty())
        assertEquals(CLEANED_TEXT, run.details.cleanedRecipeText)

        server.enqueue(jsonResponse(completion(CLEANED_EVIDENCE)))
        server.enqueue(jsonResponse(completion(recipeReply())))
        val noModel = importer(speech = FakeSpeechLane(available = false))
        val skippedId = noModel.start(
            URL,
            "",
            ImportOptions(caption = true, speech = true, onScreenText = false),
        )
        noModel.run(skippedId)

        val skipped = requireNotNull(noModel.observe(skippedId).first())
        assertEquals(ImportStatus.Done, skipped.status)
        assertEquals(ImportChannel(ImportChannelState.Skipped, "Skipped"), skipped.speech)
        assertTrue(
            skipped.warnings.contains(
                "Speech recognition is not installed; the speech channel was skipped.",
            ),
        )
        assertNotNull(skipped.draftId)
    }

    @Test
    fun anUnconfiguredCleanerIsASettingsFailureWhoseRetrySucceeds(): Unit = runBlocking {
        val importer = importer()
        val runId = importer.start(URL, "", ImportOptions())
        importer.run(runId)

        val failed = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Failed, failed.status)
        assertEquals(ImportStage.Clean, failed.stage)
        assertTrue(failed.needsSettings)
        assertEquals(AppError.MediaCleanerNotConfigured().userMessage, failed.errorMessage)
        assertEquals(ImportChannel(ImportChannelState.Found, "6 words"), failed.speech)
        assertEquals(ImportChannel(ImportChannelState.Found, "1 card"), failed.onScreenText)

        connect()
        server.enqueue(jsonResponse(completion(CLEANED_EVIDENCE)))
        server.enqueue(jsonResponse(completion(recipeReply())))
        importer.retry(runId)
        importer.run(runId)

        val retried = requireNotNull(importer.observe(runId).first())
        assertEquals(ImportStatus.Done, retried.status)
        assertFalse(retried.needsSettings)
        assertTrue(retried.errorMessage.isEmpty())
        assertNotNull(retried.draftId)
    }

    @Test
    fun startupFailsOrphanedRunsAndPrunesExpiredOnes(): Unit = runBlocking {
        val importer = importer()
        val runningId = importer.start(URL, "", ImportOptions())
        val expiredId = insertExpiredRun()

        importer.startUp { false }

        val failed = requireNotNull(importer.observe(runningId).first())
        assertEquals(ImportStatus.Failed, failed.status)
        assertEquals("The video import was interrupted. Try again.", failed.errorMessage)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), failed.caption)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), failed.speech)
        assertNull(importer.observe(expiredId).first())
    }

    @Test
    fun theMediaDeadlineBoundsExtractionOnlyAndItsPermitIsReleased(): Unit = runBlocking {
        connect()
        val slow = importer(
            speech = FakeSpeechLane(delayMillis = 10_000),
            analysisTimeoutMillis = 200,
        )
        val timedOut = slow.start(
            URL,
            "",
            ImportOptions(caption = true, speech = true, onScreenText = false),
        )
        slow.run(timedOut)

        val failed = requireNotNull(slow.observe(timedOut).first())
        assertEquals(ImportStatus.Failed, failed.status)
        assertEquals(ImportStage.Extract, failed.stage)
        assertEquals("The local media analysis deadline was reached.", failed.errorMessage)
        assertNull(failed.draftId)
        assertEquals(ImportChannel(ImportChannelState.None, "Not read"), failed.speech)
        assertEquals(0, server.requestCount)

        // The permit is free again, and a slow cleaner is not on the media clock.
        serveAi(cleanerDelayMillis = 1_500)
        val fast = importer(analysisTimeoutMillis = 1_000)
        val runId = fast.start(URL, "", ImportOptions())
        fast.run(runId)

        val done = requireNotNull(fast.observe(runId).first())
        assertEquals(ImportStatus.Done, done.status)
        assertNotNull(done.draftId)
    }

    @Test
    fun localAnalysisRunsOneImportAtATime(): Unit = runBlocking {
        connect()
        serveAi()
        val gate = CompletableDeferred<Unit>()
        val caption = GatedCaptionSource(gate)
        val importer = importer(caption = caption)
        val runIds = List(2) { importer.start(URL, "", ImportOptions()) }
        val jobs = runIds.map { runId -> launch { importer.run(runId) } }

        caption.entered.await()
        delay(100)
        assertEquals(1, caption.peak.get())
        gate.complete(Unit)
        jobs.joinAll()

        assertEquals(1, caption.peak.get())
        for (runId in runIds) {
            assertEquals(ImportStatus.Done, requireNotNull(importer.observe(runId).first()).status)
        }
    }

    @OptIn(ExperimentalKotest::class)
    @Test
    fun arbitraryLaneOutputsNeverBreakARunAndTheEvidenceStaysBounded(): Unit = runBlocking {
        connect()
        serveAi()
        val text = Arb.string(0..5_000)
        val texts = Arb.list(text, 0..6)
        checkAll(PropTestConfig(iterations = 8), text, text, texts, texts) { title, description, speech, ocr ->
            runBlocking {
                val importer = importer(
                    caption = FakeCaptionSource(title, description),
                    speech = FakeSpeechLane(
                        segments = speech.mapIndexed { index, value ->
                            TranscriptSegment(index.toDouble(), index + 1.0, value)
                        },
                    ),
                    ocr = FakeOnScreenTextLane(
                        OnScreenTextReading(
                            snippets = ocr.mapIndexed { index, value -> OcrSnippet(index.toLong(), value) },
                            captures = ocr.mapIndexed { index, value ->
                                ImportCapture(index.toLong(), value, value)
                            },
                        ),
                    ),
                )
                val runId = importer.start(URL, "", ImportOptions())
                importer.run(runId)
                val run = requireNotNull(importer.observe(runId).first())
                assertTrue(run.status != ImportStatus.Running)
                if (run.status == ImportStatus.Done) {
                    val draft = drafts.findDraft(requireNotNull(run.draftId))
                    val evidence = AppJson.decodeFromString<MediaEvidence>(draft.evidenceJson)
                    assertTrue(evidence.description.charCount() <= DESCRIPTION_MAX_CHARS + 1)
                    assertTrue(evidence.title.charCount() <= DESCRIPTION_MAX_CHARS + 1)
                    assertTrue(evidence.audioTranscript.charCount() <= TRANSCRIPT_MAX_CHARS + 1)
                    assertTrue(evidence.ocr.sumOf { it.text.charCount() } <= OCR_MAX_CHARS + 5_000)
                } else {
                    assertTrue(run.errorMessage.isNotEmpty())
                }
            }
        }
    }

    private suspend fun connect() {
        val id = newId()
        db.endpointDao().insert(
            EndpointEntity(
                id = id,
                name = "Mock AI",
                spec = OPENAI_COMPATIBLE_SPEC,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "mock-model",
                createdAt = stamp(),
                updatedAt = stamp(),
                authFailedAt = null,
            ),
        )
        settings.setAiProvider(id)
        secrets.putApiKey(id, "sk-mock-key")
    }

    private fun importer(
        caption: CaptionSource = FakeCaptionSource(),
        speech: SpeechLane = FakeSpeechLane(),
        ocr: OnScreenTextLane = FakeOnScreenTextLane(),
        photos: PhotoLane = FakePhotoLane(),
        analysisTimeoutMillis: Long = LOCAL_ANALYSIS_TIMEOUT_MILLIS,
    ): VideoImporter = VideoImporter(
        db = db,
        cacheDir = context.cacheDir,
        lanes = ImportLanes(caption, speech, ocr, photos),
        cleaner = { cleaner },
        generator = { generator },
        drafts = drafts,
        schedule = { _ -> },
        analysisTimeoutMillis = analysisTimeoutMillis,
    )

    private suspend fun insertExpiredRun(): String {
        val id = newId()
        val old = stamp(Instant.now().minus(Duration.ofHours(25)))
        db.importRunDao().insert(
            ImportRunEntity(
                id = id,
                sourceUrl = URL,
                notes = "",
                options = AppJson.encodeToString(ImportOptions()),
                stage = ImportStage.Extract.db,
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
                createdAt = old,
                updatedAt = old,
            ),
        )
        return id
    }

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

    /** Answers whichever call arrived: the cleaner's or the recipe generator's. */
    private fun serveAi(cleanerDelayMillis: Long = 0) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cleaning = request.body.readUtf8().contains("strict recipe-evidence cleaning filter")
                return if (cleaning) {
                    jsonResponse(completion(CLEANED_EVIDENCE), cleanerDelayMillis)
                } else {
                    jsonResponse(completion(recipeReply()))
                }
            }
        }
    }

    private fun recipeReply(): String = buildJsonObject {
        put("recipe", AppJson.encodeToJsonElement(generatedRecipe()))
        put("sources", AppJson.encodeToJsonElement(emptyList<Source>()))
    }.toString()

    private fun jsonResponse(body: String, delayMillis: Long = 0): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBodyDelay(delayMillis, TimeUnit.MILLISECONDS)
        .setBody(body)

    private class FakeCaptionSource(
        private val title: String = "Dal reel",
        private val description: String = "red lentils and cumin",
        private val durationSeconds: Long? = 42,
    ) : CaptionSource {
        override suspend fun fetch(
            url: String,
            withCaption: Boolean,
            needsVideo: Boolean,
            workDir: File,
            warnings: MutableList<String>,
        ): ImportedPost {
            val video = File(workDir, "video.mp4").apply { writeText("video") }
            return ImportedPost(
                title = if (withCaption) title else "",
                description = if (withCaption) description else "",
                durationSeconds = durationSeconds,
                video = video,
                audioSource = video,
            )
        }
    }

    private class FakeSpeechLane(
        private val segments: List<TranscriptSegment> = listOf(
            TranscriptSegment(0.0, 2.0, "Warm the ghee"),
            TranscriptSegment(2.0, 4.0, "Add the dal"),
        ),
        private val available: Boolean = true,
        private val failure: Exception? = null,
        private val delayMillis: Long = 0,
    ) : SpeechLane {
        override fun isAvailable(): Boolean = available

        override suspend fun transcribe(source: File, warnings: MutableList<String>): List<TranscriptSegment> {
            if (delayMillis > 0) delay(delayMillis)
            failure?.let { throw it }
            return segments
        }
    }

    /** Holds the first caption fetch so a second run can arrive while the permit is taken. */
    private class GatedCaptionSource(private val gate: CompletableDeferred<Unit>) : CaptionSource {
        private val active = AtomicInteger()
        val peak = AtomicInteger()
        val entered = CompletableDeferred<Unit>()

        override suspend fun fetch(
            url: String,
            withCaption: Boolean,
            needsVideo: Boolean,
            workDir: File,
            warnings: MutableList<String>,
        ): ImportedPost {
            val running = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, running) }
            entered.complete(Unit)
            try {
                gate.await()
            } finally {
                active.decrementAndGet()
            }
            val video = File(workDir, "video.mp4").apply { writeText("video") }
            return ImportedPost("Dal reel", "red lentils and cumin", 42, video, video)
        }
    }

    private class FakeOnScreenTextLane(
        private val reading: OnScreenTextReading = OnScreenTextReading(
            snippets = listOf(OcrSnippet(1, "1 cup red lentils")),
            captures = listOf(ImportCapture(1, "1 cup red lentils", "1 cup red lentils")),
        ),
    ) : OnScreenTextLane {
        override suspend fun read(
            video: File,
            durationSeconds: Long?,
            warnings: MutableList<String>,
        ): OnScreenTextReading = reading
    }

    private class FakePhotoLane(
        private val photos: List<ThumbCandidate> = listOf(ThumbCandidate(2, 1f, fakeJpeg(7))),
    ) : PhotoLane {
        override suspend fun candidates(
            video: File,
            ocrSeconds: List<Long>,
            durationSeconds: Long?,
            warnings: MutableList<String>,
            analyzedFrames: List<AnalyzedFrame>,
        ): List<ThumbCandidate> = photos
    }

    private companion object {
        const val URL = "https://www.instagram.com/reel/AbCdEf123/"
        const val CLEANED_TEXT =
            "Dish: Dal\nServings: 4\nIngredients:\n- 1 cup red lentils\nMethod:\n1. Simmer until soft."
        const val CLEANED_EVIDENCE =
            """{"title":"Dal","servings":"4","ingredients":["1 cup red lentils"],"steps":["Simmer until soft."],"timings":[],"relevant_notes":[]}"""
    }
}
