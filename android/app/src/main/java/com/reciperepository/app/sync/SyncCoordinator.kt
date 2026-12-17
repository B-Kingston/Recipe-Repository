package com.reciperepository.app.sync

import android.content.Context
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.repo.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Watches the local change feed and the link state for the app: schedules the
 * periodic and one-shot WorkManager jobs, and keeps the live connection open
 * while the app is in the foreground.
 */
class SyncCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val db: AppDatabase,
    http: OkHttpClient,
    secrets: SecretStore,
    private val engine: SyncEngine,
) {
    private val live = LiveUpdates(http, secrets, scope) { next ->
        scope.launch {
            val link = db.syncDao().linkState()
            if (link != null && next > link.lastRev) SyncWorker.requestNow(context)
        }
    }

    @Volatile
    private var foreground = false
    private var currentLink: Pair<HubKind, String>? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            engine.observeLinkState().collectLatest { state ->
                if (state == null) {
                    currentLink = null
                    live.stop()
                    SyncWorker.cancelPeriodic(context)
                } else {
                    val hub = HubKind.parse(state.hub)
                    if (hub != null) {
                        currentLink = hub to state.hubUrl
                        SyncWorker.schedulePeriodic(context)
                        if (foreground) live.start(hub, state.hubUrl)
                    }
                }
            }
        }
        scope.launch {
            var first = true
            db.syncDao().observeMaxSeq().distinctUntilChanged().collect {
                if (first) {
                    first = false
                } else if (db.syncDao().linkState() != null) {
                    SyncWorker.requestDebounced(context)
                }
            }
        }
    }

    /** Called from Activity.onStart: app start and resume both trigger an immediate pass. */
    fun onAppForeground() {
        foreground = true
        val link = currentLink
        if (link != null) {
            SyncWorker.schedulePeriodic(context)
            SyncWorker.requestNow(context)
            live.start(link.first, link.second)
        } else {
            scope.launch {
                val state = db.syncDao().linkState() ?: return@launch
                val hub = HubKind.parse(state.hub) ?: return@launch
                currentLink = hub to state.hubUrl
                SyncWorker.schedulePeriodic(context)
                SyncWorker.requestNow(context)
                live.start(hub, state.hubUrl)
            }
        }
    }

    fun onAppBackground() {
        foreground = false
        live.stop()
    }
}
