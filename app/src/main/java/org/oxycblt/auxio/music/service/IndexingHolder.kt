/*
 * Copyright (c) 2024 Auxio Project
 * IndexingHolder.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.music.service

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import coil3.ImageLoader
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.ForegroundListener
import org.oxycblt.auxio.ForegroundServiceNotification
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.music.MusicSettings
import org.oxycblt.auxio.music.locations.LocationMode
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.util.getSystemServiceCompat
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.fs.saf.SAF
import timber.log.Timber as L

class IndexingHolder
private constructor(
    private val workerContext: Context,
    private val foregroundListener: ForegroundListener,
    private val playbackManager: PlaybackStateManager,
    private val musicRepository: MusicRepository,
    private val musicSettings: MusicSettings,
    private val imageLoader: ImageLoader,
) :
    MusicRepository.IndexingWorker,
    MusicRepository.IndexingListener,
    MusicRepository.UpdateListener,
    MusicSettings.Listener {
    class Factory
    @Inject
    constructor(
        private val playbackManager: PlaybackStateManager,
        private val musicRepository: MusicRepository,
        private val musicSettings: MusicSettings,
        private val imageLoader: ImageLoader,
    ) {
        fun create(context: Context, listener: ForegroundListener) =
            IndexingHolder(
                context,
                listener,
                playbackManager,
                musicRepository,
                musicSettings,
                imageLoader,
            )
    }

    private val indexJob = SupervisorJob()
    private val indexScope = CoroutineScope(indexJob + Dispatchers.IO)
    @Volatile private var currentIndexJob: Job? = null
    val isIndexing: Boolean
        get() = currentIndexJob?.isActive == true

    private val indexingNotification by lazy { IndexingNotification(workerContext) }
    private val wakeLockLazy = lazy {
        workerContext
            .getSystemServiceCompat(PowerManager::class)
            .newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                BuildConfig.APPLICATION_ID + ":IndexingComponent",
            )
    }
    private val wakeLock by wakeLockLazy
    private var trackingJob: Job? = null

    fun attach() {
        musicSettings.registerListener(this)
        musicRepository.addUpdateListener(this)
        musicRepository.addIndexingListener(this)
        musicRepository.registerWorker(this)
        startTracking()
    }

    fun release() {
        stopTracking()
        cancelIndexing()
        indexJob.cancel()
        musicRepository.unregisterWorker(this)
        musicRepository.removeIndexingListener(this)
        musicRepository.removeUpdateListener(this)
        musicSettings.unregisterListener(this)
    }

    fun cancelIndexing() {
        currentIndexJob?.cancel()
        currentIndexJob = null
        if (wakeLockLazy.isInitialized()) {
            wakeLock.releaseSafe()
        }
    }

    private var lastAutoScanUptime = 0L

    fun start() {
        if (isIndexing) {
            return
        }
        val now = SystemClock.uptimeMillis()
        val state = musicRepository.indexingState
        if (
            !shouldTriggerAutoScan(
                state = state,
                nowUptimeMs = now,
                lastAutoScanUptimeMs = lastAutoScanUptime,
            )
        ) {
            return
        }
        lastAutoScanUptime = now
        val isInitialOrRecovery =
            state == null ||
                (state is IndexingState.Completed &&
                    (state.error != null || state.diagnostics?.songs == 0))
        requestIndex(
            withCache = true,
            forceStorageScan = true,
            silent = if (isInitialOrRecovery) musicSettings.isInitialScanCompleted else true,
        )
    }

    fun createNotification(
        force: Boolean = false,
        post: (ForegroundServiceNotification?) -> Unit,
    ) {
        val state = musicRepository.indexingState
        if (state is IndexingState.Indexing) {
            val changed = indexingNotification.updateIndexingState(state.progress, force = force)
            if (changed || force) {
                post(indexingNotification)
            }
        } else {
            indexingNotification.reset()
            L.d("Exiting indexer foreground")
            post(null)
        }
    }

    override fun requestIndex(
        withCache: Boolean,
        forceStorageScan: Boolean,
        silent: Boolean,
    ) {
        L.d(
            "Starting new indexing job (previous=${currentIndexJob?.hashCode()}, cache=$withCache, forceScan=$forceStorageScan, silent=$silent)"
        )
        // Cancel the previous music loading job.
        currentIndexJob?.cancel()
        // Start a new music loading job on a co-routine.
        currentIndexJob = indexScope.launch {
            musicRepository.index(
                this@IndexingHolder,
                withCache,
                forceStorageScan,
                silent,
            )
        }
    }

    override fun onIndexingStateChanged() {
        foregroundListener.updateForeground(ForegroundListener.Change.INDEXER)
        val state = musicRepository.indexingState
        if (state is IndexingState.Indexing) {
            wakeLock.acquireSafe()
        } else if (wakeLockLazy.isInitialized()) {
            wakeLock.releaseSafe()
        }
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        val library = musicRepository.library ?: return
        L.d("Music changed, updating shared objects")
        // Wipe possibly-invalidated outdated covers
        imageLoader.memoryCache?.clear()
        // Clear invalid models from PlaybackStateManager. This is not connected
        // to a listener as it is bad practice for a shared object to attach to
        // the listener system of another.
        playbackManager.toSavedState()?.let { savedState ->
            playbackManager.applySavedState(
                savedState.copy(
                    parent =
                        savedState.parent?.let { musicRepository.find(it.uid) as? MusicParent? },
                    heap = savedState.heap.map { song -> song?.let { library.findSong(it.uid) } },
                ),
                true,
            )
        }
    }

    private fun startTracking() {
        stopTracking()
        // Only observe when the user asked for it. Registering the ContentObserver regardless made
        // every MediaStore change trigger a full re-index with automatic rescanning switched off.
        if (!musicSettings.shouldBeObserving) {
            L.d("Not observing media changes")
            return
        }
        val fs =
            when (musicSettings.locationMode) {
                LocationMode.MEDIA_STORE ->
                    MediaStore.from(workerContext, musicSettings.mediaStoreQuery)
                LocationMode.SAF -> SAF.from(workerContext, musicSettings.safQuery)
            }
        trackingJob = indexScope.launch { fs.track().collect { requestIndex(true) } }
    }

    private fun stopTracking() {
        trackingJob?.cancel()
        trackingJob = null
    }

    override fun onMusicLocationsChanged() {
        super.onMusicLocationsChanged()
        startTracking()
        musicRepository.requestIndex(true)
    }

    override fun onIndexingSettingChanged() {
        super.onIndexingSettingChanged()
        musicRepository.requestIndex(true)
    }

    override fun onObservingChanged() {
        super.onObservingChanged()
        // The observer is now gated on this setting, so it has to be (re)registered either way.
        startTracking()
        // Make sure we don't override the service state with the observing
        // notification if we were actively loading when the automatic rescanning
        // setting changed. In such a case, the state will still be updated when
        // the music loading process ends.
        if (musicRepository.indexingState == null) {
            L.d("Not loading, updating idle session")
            foregroundListener.updateForeground(ForegroundListener.Change.INDEXER)
        }
    }

    /** Utility to safely acquire a [PowerManager.WakeLock] without crashes/inefficiency. */
    private fun PowerManager.WakeLock.acquireSafe() {
        // Avoid unnecessary acquire calls.
        if (!wakeLock.isHeld) {
            L.d("Acquiring wake lock")
            // Time out after a minute, which is the average music loading time for a medium-sized
            // library. If this runs out, we will re-request the lock, and if music loading is
            // shorter than the timeout, it will be released early.
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    /** Utility to safely release a [PowerManager.WakeLock] without crashes/inefficiency. */
    private fun PowerManager.WakeLock.releaseSafe() {
        // Avoid unnecessary release calls.
        if (wakeLock.isHeld) {
            L.d("Releasing wake lock")
            release()
        }
    }

    companion object {
        const val WAKELOCK_TIMEOUT_MS = 60 * 1000L
        internal const val AUTO_SCAN_DEBOUNCE_MS = 5_000L

        internal fun shouldTriggerAutoScan(
            state: IndexingState?,
            nowUptimeMs: Long,
            lastAutoScanUptimeMs: Long,
        ): Boolean {
            if (state is IndexingState.Indexing) return false
            if (state == null) return true
            if (state is IndexingState.Completed) {
                if (state.error != null) return true
                if (state.diagnostics?.songs == 0) return true
            }
            return (nowUptimeMs - lastAutoScanUptimeMs) >= AUTO_SCAN_DEBOUNCE_MS
        }
    }
}
