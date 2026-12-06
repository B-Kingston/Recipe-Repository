package com.reciperepository.app.media.engine.page

import com.reciperepository.app.media.evidence.HTML_MAX_BYTES
import com.reciperepository.app.media.engine.await
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Fetches a public social post page and reads its Open Graph metadata. The
 * page fetch is a cheap first pass: a platform that blocks the video download
 * may still leave a usable caption here.
 */
class PageMetadataFetcher(
    private val client: OkHttpClient = defaultClient(),
) {
    /** Fetches [url]; any failure yields [PageMetadata.EMPTY]. */
    suspend fun fetch(url: String): PageMetadata = try {
        fetchPage(url)
    } catch (_: IOException) {
        PageMetadata.EMPTY
    } catch (_: IllegalArgumentException) {
        PageMetadata.EMPTY
    }

    private suspend fun fetchPage(url: String): PageMetadata {
        var current = url
        var redirects = 0
        while (true) {
            val request = Request.Builder()
                .url(current)
                .header("User-Agent", UserAgent)
                .build()
            client.newCall(request).await().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: return PageMetadata.EMPTY
                    val next = response.request.url.resolve(location) ?: return PageMetadata.EMPTY
                    if (redirects >= MAX_REDIRECTS || !next.isSafeSocialPage()) return PageMetadata.EMPTY
                    current = next.toString()
                    redirects++
                } else {
                    return readMetadata(response)
                }
            }
        }
    }

    private suspend fun readMetadata(response: Response): PageMetadata {
        if (!response.isSuccessful) return PageMetadata.EMPTY
        val body = response.body
        if (body.contentLength() > HTML_MAX_BYTES) return PageMetadata.EMPTY
        val html = withContext(Dispatchers.IO) {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            body.byteStream().use { stream ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (bytes.size() + read > HTML_MAX_BYTES) return@withContext null
                    bytes.write(buffer, 0, read)
                }
            }
            bytes.toString(Charsets.UTF_8.name())
        } ?: return PageMetadata.EMPTY

        val page = PageHtml(html)
        fun meta(vararg names: String): String? = names.firstNotNullOfOrNull { page.meta(it) }
            ?.let { boundedText(decodeEntities(it)) }
        return PageMetadata(
            title = meta("og:title", "twitter:title") ?: page.title().orEmpty(),
            description = meta("og:description", "description", "twitter:description").orEmpty(),
        )
    }

    companion object {
        private const val MAX_REDIRECTS = 5

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            // Redirects are followed by hand so each hop can be checked.
            .followRedirects(false)
            .build()
    }
}

private const val UserAgent = "Recipe Repository/1.0 (recipe video importer)"

/** The hosts the importer accepts; redirects must stay on them and on https. */
private fun HttpUrl.isSafeSocialPage(): Boolean {
    if (!isHttps || username.isNotEmpty() || password.isNotEmpty()) return false
    if (port != 443) return false
    return host in SocialHosts
}

private val SocialHosts = setOf(
    "facebook.com",
    "www.facebook.com",
    "m.facebook.com",
    "fb.watch",
    "www.fb.watch",
    "instagram.com",
    "www.instagram.com",
    "m.instagram.com",
)
