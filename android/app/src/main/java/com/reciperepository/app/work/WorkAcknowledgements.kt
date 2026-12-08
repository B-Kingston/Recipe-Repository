package com.reciperepository.app.work

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext

internal const val WORK_PREFS = "active_work"
private const val SEEN_KEY = "seen"

/**
 * Which finished work the cook has already opened or dismissed. It is this
 * device's reading state, not library data, so it lives in preferences; a
 * key names the row and the state that was seen, so a later retry shows again.
 */
class WorkAcknowledgements(context: Context) {
    private val appContext = context.applicationContext

    /* Read on first use, which is always off the main thread: see [seen] and [markSeen]. */
    private val prefs by lazy { appContext.getSharedPreferences(WORK_PREFS, Context.MODE_PRIVATE) }
    private val ids by lazy { MutableStateFlow(load()) }

    val seen: Flow<List<String>> = flow { emitAll(ids) }.flowOn(Dispatchers.IO)

    suspend fun markSeen(id: String) = withContext(Dispatchers.IO) {
        val next = ids.updateAndGet { current -> (listOf(id) + current).distinct().take(MAX_SEEN) }
        prefs.edit().putString(SEEN_KEY, next.joinToString("\n")).apply()
    }

    private fun load(): List<String> =
        prefs.getString(SEEN_KEY, "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()

    private companion object {
        /** The strip is a queue, not a history; old ids only need to stay long enough to outlive their rows. */
        const val MAX_SEEN = 200
    }
}
