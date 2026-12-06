package com.reciperepository.app.data.repo

/**
 * What a data-layer operation refused. The app-wide AppError is built from
 * these later; messages keep the server's wording.
 */
sealed class DataError(message: String) : Exception(message) {

    /** The recipe, draft, note, version, or chat answer is not there. */
    data object NotFound : DataError("That page was not found.") {
        // The singleton is thrown for many operations; a captured stack trace
        // would show whichever one first materialised it.
        override fun fillInStackTrace(): Throwable = this
    }

    /** A chat proposal was read before a later change to the recipe. */
    data object Stale : DataError(
        "The recipe changed since this was proposed, so it was not saved. " +
            "Ask again for a fresh proposal.",
    ) {
        override fun fillInStackTrace(): Throwable = this
    }

    /** Input the user can fix; [message] is shown to them. */
    class Invalid(override val message: String) : DataError(message)
}
