package com.reciperepository.app.ui.add

import com.reciperepository.app.domain.canonicalSocialUrl
import com.reciperepository.app.domain.isUnicodeSpace
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One link the Add card found in its prompt, as web/src/add-recipe.ts's slips list
 * them: a social video is read from the video, any other link is a page for the
 * recipe model. [key] is what dedupes the slips and what removing one matches: the
 * canonical video URL the server would import, or the page link as typed.
 */
internal sealed interface DetectedLink {
    val word: String
    val key: String

    data class Video(
        override val word: String,
        override val key: String,
        val reel: Boolean,
        val instagram: Boolean,
    ) : DetectedLink

    data class Page(override val word: String, val host: String) : DetectedLink {
        override val key: String get() = word
    }
}

/** The links in [prompt], in order, each once, read exactly as `route_prompt` sorts them. */
internal fun detectLinks(prompt: String): List<DetectedLink> {
    val links = mutableListOf<DetectedLink>()
    val seen = mutableSetOf<String>()
    forEachWord(prompt) { word ->
        val link = promptLink(word)?.let(::detectLink) ?: return@forEachWord
        if (seen.add(link.key)) links.add(link)
    }
    return links
}

/**
 * [prompt] without the words that are [link], as the card's `removeLink` edits the
 * text: only spaces and tabs left doubled are collapsed, and lines elsewhere survive.
 */
internal fun withoutLink(prompt: String, link: DetectedLink): String {
    val kept = StringBuilder()
    var start = -1
    fun flush(end: Int) {
        if (start < 0) return
        val word = prompt.substring(start, end)
        if (linkIdentity(word) != link.key) kept.append(word)
        start = -1
    }
    for (index in prompt.indices) {
        if (prompt[index].isUnicodeSpace()) {
            flush(index)
            kept.append(prompt[index])
        } else if (start < 0) {
            start = index
        }
    }
    flush(prompt.length)
    return kept.toString().replace(DOUBLE_SPACES, " ").trim(' ', '\t')
}

private fun detectLink(link: String): DetectedLink {
    val canonical = canonicalSocialUrl(link).getOrNull()
    if (canonical != null) {
        val url = canonical.toHttpUrlOrNull()
        val path = url?.encodedPath?.lowercase().orEmpty()
        return DetectedLink.Video(
            word = link,
            key = canonical,
            reel = path.contains("/reel/") || path.contains("/reels/"),
            instagram = url?.host?.endsWith("instagram.com") == true,
        )
    }
    return DetectedLink.Page(link, pageHost(link))
}

/** The video a word is, or the page link as typed; the same identity the slips dedupe by. */
private fun linkIdentity(word: String): String? {
    val link = promptLink(word) ?: return null
    return canonicalSocialUrl(link).getOrNull() ?: link
}

// Port of src/ai.rs::prompt_link: the link a word holds, without the punctuation around it.
private fun promptLink(word: String): String? {
    val url = word.trimStart('(', '<', '"', '\'')
        .trimEnd(',', '.', ')', ';', '>', '"', '\'', '!', '?')
    return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
}

private fun pageHost(link: String): String {
    val host = link.toHttpUrlOrNull()?.host
        ?: link.substringAfter("://").substringBefore('/').substringBefore('?')
    return host.removePrefix("www.")
}

private inline fun forEachWord(text: String, action: (String) -> Unit) {
    var start = -1
    for (index in text.indices) {
        if (text[index].isUnicodeSpace()) {
            if (start >= 0) {
                action(text.substring(start, index))
                start = -1
            }
        } else if (start < 0) {
            start = index
        }
    }
    if (start >= 0) action(text.substring(start))
}

private val DOUBLE_SPACES = Regex("[ \\t]{2,}")
