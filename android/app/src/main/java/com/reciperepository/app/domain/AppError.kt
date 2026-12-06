package com.reciperepository.app.domain

/** What the reader is told in place of any internal detail for a server-side failure. */
const val GENERIC_FAILURE: String = "Something went wrong on our side. Please try again."

/*
 * The one error type the app surfaces, ported from src/main.rs's AppError. Account,
 * session, cross-origin, rate-limit, group, database and template variants do not
 * exist on a single-user phone. `userMessage` is the text the reader sees; `message`
 * may carry the detail for the log. Variants are thrown fresh so each keeps its own
 * stack trace.
 */
sealed class AppError(
    /** What the reader is told. */
    val userMessage: String,
    message: String = userMessage,
) : Exception(message) {
    class NotFound : AppError("That page was not found.")

    class BadRequest(message: String) : AppError(message)

    class Internal(detail: String) : AppError(GENERIC_FAILURE, detail)

    class AiNotConfigured : AppError(
        "The AI service is not configured. Authorise Codex, connect your Claude subscription, or add an API endpoint from the Settings page.",
    )

    class MediaCleanerNotConfigured : AppError(
        "The video cleaner's AI provider is not connected. Choose one in Settings before importing a video.",
    )

    class Ai : AppError("The AI service could not prepare the recipe. Please try again.")

    /** The provider refused the login: an expired subscription sign-in or a rejected API key. */
    class AiLoginRefused(message: String) : AppError(message)

    class CodexAuth(detail: String) : AppError(
        GENERIC_FAILURE,
        "Codex authorisation failed: $detail",
    )

    class ClaudeAuth(detail: String) : AppError(
        GENERIC_FAILURE,
        "Claude authorisation failed: $detail",
    )
}
