package com.reciperepository.app.instrumented

import android.Manifest
import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.reciperepository.app.ai.OPENAI_COMPATIBLE_SPEC
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.data.db.EndpointEntity
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generation through the real WorkManager, not a Robolectric stand-in: the
 * expedited GenerationWorker wakes up, calls the OpenAI-compatible endpoint
 * over HTTP, and writes the draft.
 */
@RunWith(AndroidJUnit4::class)
class GenerationJobTest {

    @get:Rule
    val notifications: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    // The app sets no network security config, so Android's default cleartext
    // policy (targetSdk 28+) refuses an OpenAI-compatible server on localhost or
    // a LAN. Remove this once the app permits local/LAN HTTP endpoints.
    @Ignore("bug: cleartext HTTP is blocked, so a local OpenAI-compatible endpoint cannot be reached")
    @Test
    fun generationRunsAsAForegroundWorkManagerJob() = runBlocking {
        clearDatabase()
        val container = recipeApp.container
        val server = MockWebServer().also { it.start() }
        try {
            assertTrue(
                "cleartext to localhost is blocked by the app's network security policy",
                NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("localhost"),
            )
            val endpointId = newId()
            container.db.endpointDao().insert(
                EndpointEntity(
                    id = endpointId,
                    name = "Device mock AI",
                    spec = OPENAI_COMPATIBLE_SPEC,
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    model = "mock-model",
                    createdAt = stamp(),
                    updatedAt = stamp(),
                    authFailedAt = null,
                ),
            )
            container.settings.setAiProvider(endpointId)
            container.secrets.putApiKey(endpointId, "sk-device-test")
            server.enqueueRecipe(generatedRecipe(title = "WorkManager shakshuka"))

            val jobId = container.generationJobs.start("Shakshuka for four")
            val job = withTimeout(WORK_TIMEOUT) {
                container.generationJobs.observe(jobId)
                    .filterNotNull()
                    .first { it.status != AiJobStatus.Pending }
            }
            assertEquals(
                "requests=${server.requestCount}, error=${job.error}",
                AiJobStatus.Done,
                job.status,
            )
            val draft = container.drafts.findDraft(checkNotNull(job.draftId))
            assertEquals("WorkManager shakshuka", draft.recipe.title)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private companion object {
        const val WORK_TIMEOUT = 90_000L
    }
}
