package com.reciperepository.app.domain

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException

/*
 * Where an Add-recipe prompt sends the cook: a social video link starts a video
 * import, anything else is researched as written. Port of src/ai.rs::route_prompt
 * and the social-URL gate in src/media.rs.
 */

/** Longest video URL the importer accepts. */
const val MAX_IMPORT_URL_CHARS = 2_000

/** Longest notes text around a video link. */
const val MAX_IMPORT_NOTES_CHARS = 4_000

/** What an Add-recipe prompt starts. */
sealed interface PromptRoute {
    /** No video link: research the prompt as written. */
    data object Research : PromptRoute

    /** One Facebook or Instagram video, read from the video; the rest of the text becomes its notes. */
    data class Video(val url: String, val notes: String) : PromptRoute

    /** More than one different video link. */
    data class TooManyVideos(val count: Int) : PromptRoute
}

// Port of src/ai.rs::route_prompt
/**
 * Sorts the links in a prompt: a link [canonicalSocialUrl] accepts is a video, any other
 * is a page for the recipe model. The video link can sit anywhere; the same video pasted
 * twice counts once.
 */
fun routePrompt(prompt: String): PromptRoute {
    val videos = mutableListOf<String>()
    val lines = mutableListOf<String>()
    for (line in prompt.lines()) {
        val kept = mutableListOf<String>()
        for (word in line.splitWhitespace()) {
            val video = promptLink(word)?.let { canonicalSocialUrl(it).getOrNull() }
            if (video != null) {
                if (video !in videos) {
                    videos.add(video)
                }
            } else {
                kept.add(word)
            }
        }
        if (kept.isNotEmpty()) {
            lines.add(kept.joinToString(" "))
        }
    }
    return when (videos.size) {
        0 -> PromptRoute.Research
        1 -> PromptRoute.Video(videos[0], lines.joinToString("\n"))
        else -> PromptRoute.TooManyVideos(videos.size)
    }
}

// Port of src/ai.rs::prompt_link
/** The link a prompt word holds, without the punctuation around it. */
private fun promptLink(word: String): String? {
    val url = word.trimStart('(', '<', '"', '\'')
        .trimEnd(',', '.', ')', ';', '>', '"', '\'', '!', '?')
    return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}

// Port of src/media.rs::canonical_social_url
/**
 * Accept only social URLs that the media extractor knows how to handle. This is both a
 * useful user-facing validation and an SSRF boundary: arbitrary URLs never reach the
 * downloader or the page fetch.
 */
fun canonicalSocialUrl(raw: String): Result<String> {
    val trimmed = raw.trimUnicode()
    if (trimmed.charCount() > MAX_IMPORT_URL_CHARS) {
        return badRequest("Keep the URL under $MAX_IMPORT_URL_CHARS characters.")
    }
    val url = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return badRequest("Paste a valid Facebook or Instagram URL.")
    }
    val scheme = url.scheme ?: return badRequest("Paste a valid Facebook or Instagram URL.")
    if (!scheme.equals("https", ignoreCase = true)) {
        return badRequest("Use an https:// Facebook or Instagram URL.")
    }
    if (url.userInfo != null || url.port != -1) {
        return badRequest("The social URL cannot contain login details or a custom port.")
    }
    val host = socialHost(url) ?: return badRequest("Paste a Facebook Reel or an Instagram post/reel URL.")
    val path = (url.rawPath ?: "").lowercase()
    val valid = when (host) {
        "facebook.com", "www.facebook.com", "m.facebook.com" ->
            path.contains("/reel/") || path.contains("/reels/") || path.contains("/watch") ||
                path.contains("/videos/") || path.contains("/share/")
        "fb.watch", "www.fb.watch" -> path.trim('/').isNotEmpty()
        "instagram.com", "www.instagram.com", "m.instagram.com" ->
            path.contains("/p/") || path.contains("/reel/") || path.contains("/reels/") || path.contains("/tv/")
        else -> false
    }
    if (!valid) {
        return badRequest("Paste a Facebook Reel or an Instagram post/reel URL.")
    }
    val safeVideoId = if (host.endsWith("facebook.com") && path.contains("/watch")) {
        queryPairs(url.rawQuery).firstOrNull { (key, value) ->
            key == "v" && value.isNotEmpty() && value.length <= 100 &&
                value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
        }?.second
    } else {
        null
    }
    // Share links sometimes carry tracking or short-lived access tokens. Keep only the
    // opaque Facebook /watch video id; discard every other query parameter.
    val canonicalPath = url.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
    val query = safeVideoId?.let { "?v=$it" } ?: ""
    return Result.success("https://${host.lowercase()}$canonicalPath$query")
}

private fun badRequest(message: String): Result<String> = Result.failure(AppError.BadRequest(message))

// Port of src/media.rs::social_host
/** The lower-cased host when it is one of the social sites the importer accepts. */
fun socialHost(url: URI): String? {
    val host = url.host?.trimEnd('.')?.lowercase() ?: return null
    return host.takeIf { it in SOCIAL_HOSTS }
}

private val SOCIAL_HOSTS = setOf(
    "facebook.com", "www.facebook.com", "m.facebook.com",
    "fb.watch", "www.fb.watch",
    "instagram.com", "www.instagram.com", "m.instagram.com",
)

// Port of src/media.rs::is_safe_social_url
/** Whether a redirect may be followed: https, no credentials or port, and a known social host. */
fun isSafeSocialUrl(url: URI): Boolean =
    url.scheme.equals("https", ignoreCase = true) &&
        url.userInfo == null &&
        url.port == -1 &&
        socialHost(url) != null

/** The decoded `key=value` pairs of a URL query, as `Url::query_pairs` reads them. */
private fun queryPairs(rawQuery: String?): List<Pair<String, String>> {
    if (rawQuery.isNullOrEmpty()) {
        return emptyList()
    }
    return rawQuery.split('&').map { pair ->
        val separator = pair.indexOf('=')
        if (separator < 0) {
            decodeFormComponent(pair) to ""
        } else {
            decodeFormComponent(pair.substring(0, separator)) to decodeFormComponent(pair.substring(separator + 1))
        }
    }
}

private fun decodeFormComponent(value: String): String {
    val bytes = ByteArrayOutputStream(value.length)
    var index = 0
    while (index < value.length) {
        val c = value[index]
        if (c == '+') {
            bytes.write(' '.code)
            index++
        } else if (c == '%' && index + 2 < value.length) {
            val hex = value.substring(index + 1, index + 3).toIntOrNull(16)
            if (hex == null) {
                bytes.write(c.code)
                index++
            } else {
                bytes.write(hex)
                index += 3
            }
        } else {
            bytes.write(c.code)
            index++
        }
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}
