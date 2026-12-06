package com.reciperepository.app.work

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

internal const val WORK_PREFS = "active_work"
private const val SEEN_KEY = "seen"

/**
 * Which finished work the cook has already opened or dismissed. It is this
 * device's reading state, not library data, so it lives in preferences; a
 * key names the row and the state that was seen, so a later retry shows again.
 */
class WorkAcknowledgements(context: Context) {
    private val prefs = context.getSharedPreferences(WORK_PREFS, Context.MODE_PRIVATE)
    private val ids = MutableStateFlow(load())

    val seen: StateFlow<List<String>> = ids.asStateFlow()

    fun markSeen(id: String) {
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
