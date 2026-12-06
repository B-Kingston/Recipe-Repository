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
