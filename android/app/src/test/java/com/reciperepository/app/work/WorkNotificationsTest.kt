package com.reciperepository.app.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.reciperepository.app.ai.flow.GenerationWorker
import com.reciperepository.app.media.importer.ImportChannel
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportDetails
import com.reciperepository.app.media.importer.ImportOptions
import com.reciperepository.app.media.importer.ImportRun
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking

/** A finished import notifies only while the app is away, and every notification opens its screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkNotificationsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)

    @Test
    fun aFinishedImportNotifiesOnlyInTheBackgroundAndOpensItsDraft() {
        var appVisible = true
        val notifications = WorkNotifications(context) { appVisible }
        val run = run(ImportStatus.Done, draftId = "draft-1")

        notifications.importFinished(run, "Dal")
        assertTrue(shadowOf(manager).allNotifications.isEmpty())

        appVisible = false
        notifications.importFinished(run, "Dal")
        val ready = shadowOf(manager).allNotifications.single()
        assertEquals(READY_CHANNEL, ready.channelId)
        assertEquals("Your recipe is ready", ready.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Dal", ready.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(WorkDestination.Draft("draft-1"), contentDestination(ready))

        notifications.clearFinished(run.id)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun aStoppedImportCarriesTheServerMessageAndTheImportScreen() {
        val notifications = WorkNotifications(context) { false }
        val run = run(ImportStatus.Failed, error = "The video cleaner's AI provider is not connected.")

        notifications.importFinished(run, null)

        val stopped = shadowOf(manager).allNotifications.single()
        assertEquals(READY_CHANNEL, stopped.channelId)
        assertEquals("Import stopped", stopped.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "The video cleaner's AI provider is not connected.",
            stopped.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertEquals(WorkDestination.ImportRun(run.id), contentDestination(stopped))
        assertEquals(
            NotificationManager.IMPORTANCE_LOW,
            manager.getNotificationChannel(PROGRESS_CHANNEL).importance,
        )
    }

    @Test
    fun importProgressShowsTheStageAndNamesAQueuedRun() {
        val notifications = WorkNotifications(context) { true }
        val info = notifications.importProgress(
            runId = "run-2",
            run = run(ImportStatus.Running, stage = ImportStage.Clean),
            waiting = false,
        )

        assertEquals("Importing the recipe", title(info.notification))
        assertEquals("Picking out the recipe…", text(info.notification))
        assertEquals(66, info.notification.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(WorkDestination.ImportRun("run-2"), contentDestination(info.notification))

        val queued = notifications.importProgress(
            runId = "run-3",
            run = run(ImportStatus.Running, stage = ImportStage.Extract),
            waiting = true,
        )
        assertEquals("Waiting for the previous import", text(queued.notification))
        assertEquals(0, queued.notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
    }

    @Test
    fun generationProgressIsIndeterminateAndPerJob() {
        val notifications = WorkNotifications(context) { true }
        val first = notifications.generationProgress("job-1")
        val second = notifications.generationProgress("job-2")

        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, first.foregroundServiceType)
        assertEquals("Writing your recipe…", title(first.notification))
        assertEquals(WorkDestination.AddRecipe("job-1"), contentDestination(first.notification))
        assertNotEquals(first.notificationId, second.notificationId)
    }

    @Test
    fun theGenerationWorkerItselfSuppliesAWorkingForegroundInfo() = runBlocking {
        // WorkManager calls this for expedited work; the worker must name its own job.
        val worker = TestListenableWorkerBuilder<GenerationWorker>(context)
            .setInputData(workDataOf("job_id" to "job-9"))
            .build()

        val info = worker.getForegroundInfo()

        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
        assertEquals("Writing your recipe…", title(info.notification))
        assertEquals(WorkDestination.AddRecipe("job-9"), contentDestination(info.notification))
    }

    @Test
    @Config(sdk = [35])
    fun androidFifteenImportsUseTheMediaProcessingForegroundType() {
        val notifications = WorkNotifications(context) { true }
        val info = notifications.importProgress("run-4", null, waiting = false)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, info.foregroundServiceType)
    }

    private fun title(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun text(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    private fun contentDestination(notification: Notification): WorkDestination? =
        shadowOf(notification.contentIntent).savedIntent.workDestination()

    private fun run(
        status: ImportStatus,
        stage: ImportStage = ImportStage.Generate,
        draftId: String? = null,
        error: String = "",
    ): ImportRun = ImportRun(
        id = "run-1",
        sourceUrl = "https://www.instagram.com/reel/AbCdEf123/",
        notes = "",
        options = ImportOptions(),
        stage = stage,
        status = status,
        caption = ImportChannel(ImportChannelState.Found, "4 words"),
        speech = ImportChannel(ImportChannelState.Found, "6 words"),
        onScreenText = ImportChannel(ImportChannelState.Found, "1 card"),
        errorMessage = error,
        needsSettings = false,
        warnings = emptyList(),
        details = ImportDetails(),
        draftId = draftId,
        createdAt = "2026-12-06T09:00:00.000000Z",
        updatedAt = "2026-12-06T09:00:00.000000Z",
    )
}
