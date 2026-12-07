package com.reciperepository.app.ai

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ApiHttpTest {

    @Test
    fun cancellingABlockedBodyReadStopsTheRequest() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("x".repeat(1000))
                    .throttleBody(1, 1, TimeUnit.SECONDS),
            )
            server.start()
            val http = ApiHttp(OkHttpClient())

            val request = launch(Dispatchers.IO) {
                http.postForText(server.url("/slow").toString(), emptyMap(), buildJsonObject {}, "secret")
            }
            assertNotNull("the server never saw the request", server.takeRequest(5, TimeUnit.SECONDS))
            // The headers arrive at once; the body then trickles at one byte
            // a second, so the request is blocked inside body.string() here.
            delay(200)
            val cancelledAt = System.nanoTime()
            request.cancelAndJoin()
            val elapsedMs = (System.nanoTime() - cancelledAt) / 1_000_000
            assertTrue("cancelling took $elapsedMs ms", elapsedMs < 2_000)
        }
    }

    @Test
    fun aMidStreamDisconnectIsARetryableWorkerFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("x".repeat(1000))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            server.start()
            val http = ApiHttp(OkHttpClient())

            var failure: AiFailure.Worker? = null
            try {
                http.postForText(server.url("/drop").toString(), emptyMap(), buildJsonObject {}, "secret")
                fail("a mid-stream disconnect was accepted")
            } catch (e: AiFailure.Worker) {
                failure = e
            }
            val error = checkNotNull(failure)
            assertTrue("a transport failure must be retryable", error.retryable)
            assertTrue(
                "unexpected message: ${error.message}",
                error.message.orEmpty().startsWith("API request failed: "),
            )
        }
    }

    @Test
    fun aRefusedLoginKeepsItsStatusWhenTheErrorBodyDrops() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setBody("x".repeat(1000))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            server.start()
            val http = ApiHttp(OkHttpClient())

            var failure: AiFailure.Auth? = null
            try {
                http.postForText(server.url("/denied").toString(), emptyMap(), buildJsonObject {}, "secret")
                fail("a refused login was accepted")
            } catch (e: AiFailure.Auth) {
                failure = e
            }
            val error = checkNotNull(failure)
            assertTrue("unexpected message: ${error.message}", error.message.orEmpty().contains("HTTP 401"))
        }
    }

    @Test
    fun aBodyReadTimeoutIsFinal() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("x".repeat(1000))
                    .throttleBody(1, 1, TimeUnit.SECONDS),
            )
            server.start()
            val http = ApiHttp(OkHttpClient())

            var failure: AiFailure.Worker? = null
            try {
                http.postForText(
                    server.url("/timeout").toString(),
                    emptyMap(),
                    buildJsonObject {},
                    "secret",
                    timeoutMs = 1_000,
                )
                fail("a timed-out body read was accepted")
            } catch (e: AiFailure.Worker) {
                failure = e
            }
            val error = checkNotNull(failure)
            assertFalse("a timeout must not be retried", error.retryable)
            assertEquals("API request timed out.", error.message)
        }
    }
}
