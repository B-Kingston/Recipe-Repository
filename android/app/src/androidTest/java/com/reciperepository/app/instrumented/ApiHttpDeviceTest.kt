package com.reciperepository.app.instrumented

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.reciperepository.app.ai.ApiHttp
import com.reciperepository.app.ai.array
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A device enforces StrictMode's main-thread network ban, which Robolectric does
 * not: a body past OkHttp's read buffer must still be read when the call runs on
 * the main dispatcher, as Settings' model lists and the Codex sign-in do.
 */
@RunWith(AndroidJUnit4::class)
class ApiHttpDeviceTest {

    @Test
    fun aModelsBodyTooBigForTheSocketBufferIsReadOffTheMainThread() {
        val entries = (0 until ENTRIES).joinToString(",") { """{"id":"m$it"}""" }
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"data":[$entries]}"""),
            )
            // The server starts on the test thread; only the client call runs on Main.
            server.start()
            val url = server.url("/models").toString()

            val json = runBlocking(Dispatchers.Main) {
                ApiHttp(OkHttpClient()).getJson(url, emptyMap(), "k")
            }

            assertEquals(ENTRIES, (json as JsonObject).array("data").orEmpty().size)
        }
    }

    private companion object {
        /** The body is well past 256 KiB, so OkHttp cannot have buffered it whole. */
        const val ENTRIES = 20_000
    }
}
