package com.reciperepository.app.ai

/**
 * A failed model call, mapped from the Node worker's WorkerError codes
 * (pi/recipe-worker.ts). [retryable] follows its `workerFailure`: output
 * problems are worth one retry, a refused login never is.
 */
sealed class AiFailure(message: String, val retryable: Boolean, cause: Throwable? = null) :
    Exception(message, cause) {

    /** The provider refused the login: an expired subscription or a rejected key. */
    class Auth(message: String, cause: Throwable? = null) : AiFailure(message, false, cause)

    /** The request cannot run as configured: no key, no model, an unknown provider. */
    class Configuration(message: String, cause: Throwable? = null) :
        AiFailure(message, false, cause)

    /** The provider answered, but not with the JSON the caller needs. */
    class Output(message: String, cause: Throwable? = null) : AiFailure(message, true, cause)

    /** A provider or transport failure; [retryable] marks a transient one. */
    class Worker(message: String, retryable: Boolean = false, cause: Throwable? = null) :
        AiFailure(message, retryable, cause)
}

/**
 * [text] with every copy of a secret replaced, so an error that quotes a key or
 * token never carries it into a message. Real keys are long; redacting a short
 * string would mangle ordinary words.
 */
fun redact(text: String, secret: String): String =
    if (secret.length >= 8) text.replace(secret, "[key]") else text

/**
 * Whether [text] names a refused login, copied from the worker's
 * AUTH_FAILURE_PATTERNS (pi/recipe-worker.ts:321-334) with its flags. The last
 * pattern is the app's one extension: Gemini is a preset here, so its bad-key
 * wording reaches the compatible client, which the server never uses.
 */
internal fun isAuthFailureText(text: String): Boolean =
    AUTH_FAILURE_PATTERNS.any { it.containsMatchIn(text) }

private val AUTH_FAILURE_PATTERNS: List<Regex> = listOf(
    Regex("OAuth refresh failed", RegexOption.IGNORE_CASE),
    Regex("invalid_grant", RegexOption.IGNORE_CASE),
    Regex("\\bHTTP 401\\b"),
    Regex("\\bstatus[=: ]+401\\b", RegexOption.IGNORE_CASE),
    Regex("authentication_error", RegexOption.IGNORE_CASE),
    Regex("invalid[ _-]?(?:x-)?api[ _-]?key", RegexOption.IGNORE_CASE),
    Regex("incorrect api key", RegexOption.IGNORE_CASE),
    Regex("\\b401\\b[^\\n]{0,40}unauthori[sz]ed", RegexOption.IGNORE_CASE),
    Regex("unauthori[sz]ed[^\\n]{0,40}\\b401\\b", RegexOption.IGNORE_CASE),
    Regex("\\btoken_expired\\b", RegexOption.IGNORE_CASE),
    Regex("authentication token (?:is expired|has been invalidated)", RegexOption.IGNORE_CASE),
    Regex("try signing in again", RegexOption.IGNORE_CASE),
    // Extension: Gemini's OpenAI-compatible endpoint reports a bad key this way.
    Regex("API key not valid|API_KEY_INVALID", RegexOption.IGNORE_CASE),
)
