package com.reciperepository.app.domain

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/*
 * Where an Add-recipe prompt sends the cook: a social video link starts a video
 * import, anything else is researched as written. Port of src/ai.rs::route_prompt
 * and the social-URL gate in src/media.rs. OkHttp's HttpUrl follows the same
 * WHATWG parsing as the Rust url crate (default ports, dot segments, percent
 * encoding, trailing-dot hosts), which this SSRF boundary depends on.
 */

/** Longest video URL the importer accepts. */
const val MAX_IMPORT_URL_CHARS = 2_000

/** Longest notes text around a video link. */
const val MAX_IMPORT_NOTES_CHARS = 4_000

private const val HTTPS_PORT = 443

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
    for (line in prompt.rustLines()) {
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
/** The link a prompt word holds, without the punctuation around it; the Add card detects links with it too. */
fun promptLink(word: String): String? {
    val url = word.trimStart('(', '<', '"', '\'')
        .trimEnd(',', '.', ')', ';', '>', '"', '\'', '!', '?')
    return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}

/**
 * Rust's `str::lines`: split at '\n', dropping one '\r' before it, no final empty line.
 * Kotlin's `lines()` also splits at a lone '\r', which a prompt keeps in its notes.
 */
private fun String.rustLines(): List<String> {
    val lines = mutableListOf<String>()
    var start = 0
    for (index in indices) {
        if (this[index] == '\n') {
            val end = if (index > start && this[index - 1] == '\r') index - 1 else index
            lines.add(substring(start, end))
            start = index + 1
        }
    }
    if (start < length) {
        lines.add(substring(start))
    }
    return lines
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
    // The url crate parses any scheme and then refuses a non-https one; HttpUrl only
    // parses http(s), so catch the other schemes first to keep the server's message.
    val declared = SCHEME.find(trimmed)?.value?.dropLast(1)?.lowercase()
    if (declared != null && declared != "https") {
        return badRequest("Use an https:// Facebook or Instagram URL.")
    }
    val url = trimmed.toHttpUrlOrNull() ?: return badRequest("Paste a valid Facebook or Instagram URL.")
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != HTTPS_PORT) {
        return badRequest("The social URL cannot contain login details or a custom port.")
    }
    val host = socialHost(url) ?: return badRequest("Paste a Facebook Reel or an Instagram post/reel URL.")
    val path = url.encodedPath.lowercase()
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
        url.queryParameterValues("v").filterNotNull().firstOrNull { value ->
            value.isNotEmpty() && value.byteCount() <= 100 && value.all(::isSafeVideoIdChar)
        }
    } else {
        null
    }
    // Share links sometimes carry tracking or short-lived access tokens. Keep only the
    // opaque Facebook /watch video id; discard every other query parameter.
    val canonical = url.newBuilder().fragment(null).query(null)
    if (safeVideoId != null) {
        canonical.addQueryParameter("v", safeVideoId)
    }
    return Result.success(canonical.build().toString())
}

private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

private fun isSafeVideoIdChar(c: Char): Boolean =
    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'

private fun badRequest(message: String): Result<String> = Result.failure(AppError.BadRequest(message))

// Port of src/media.rs::social_host
/** The lower-cased host when it is one of the social sites the importer accepts. */
fun socialHost(url: HttpUrl): String? {
    val host = url.host.trimEnd('.').lowercase()
    return host.takeIf { it in SOCIAL_HOSTS }
}

private val SOCIAL_HOSTS = setOf(
    "facebook.com", "www.facebook.com", "m.facebook.com",
    "fb.watch", "www.fb.watch",
    "instagram.com", "www.instagram.com", "m.instagram.com",
)

// Port of src/media.rs::is_safe_social_url
/** Whether a redirect may be followed: https, no credentials or port, and a known social host. */
fun isSafeSocialUrl(url: HttpUrl): Boolean =
    url.scheme == "https" &&
        url.username.isEmpty() &&
        url.password.isEmpty() &&
        url.port == HTTPS_PORT &&
        socialHost(url) != null
