/*
 * Copyright (c) 2023 Auxio Project
 * MusicRepository.kt is part of Auxio.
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
 
package org.oxycblt.auxio.music

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.oxycblt.auxio.AuxioService
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.image.CoverMode
import org.oxycblt.auxio.image.ImageSettings
import org.oxycblt.auxio.image.covers.SettingCovers
import org.oxycblt.auxio.music.MusicRepository.IndexingWorker
import org.oxycblt.auxio.music.locations.LocationMode
import org.oxycblt.auxio.music.shim.WriteOnlyMutableCache
import org.oxycblt.auxio.search.SearchIndex
import org.oxycblt.auxio.util.getSystemServiceCompat
import org.oxycblt.musikr.Config
import org.oxycblt.musikr.IndexingProgress
import org.oxycblt.musikr.Interpretation
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Musikr
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.Storage
import org.oxycblt.musikr.cache.MutableCache
import org.oxycblt.musikr.fs.ExcludedPaths
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.fs.saf.SAF
import org.oxycblt.musikr.pipeline.ScanReport
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.tag.interpret.Naming
import org.oxycblt.musikr.tag.interpret.Separators
import timber.log.Timber as L

/**
 * Primary manager of music information and loading.
 *
 * Music information is loaded in-memory by this repository using an [IndexingWorker]. Changes in
 * music (loading) can be reacted to with [UpdateListener] and [IndexingListener].
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Switch listeners to set when you can confirm there are no order-dependent listener
 *   configurations
 */
interface MusicRepository {
    /** The current library */
    val library: Library?

    /** The current state of music loading. Null if no load has occurred yet. */
    val indexingState: IndexingState?

    /**
     * Add an [UpdateListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addUpdateListener(listener: UpdateListener)

    /**
     * Remove an [UpdateListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [UpdateListener] to remove.
     */
    fun removeUpdateListener(listener: UpdateListener)

    /**
     * Add an [IndexingListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addIndexingListener(listener: IndexingListener)

    /**
     * Remove an [IndexingListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [IndexingListener] to remove.
     */
    fun removeIndexingListener(listener: IndexingListener)

    /**
     * Register an [IndexingWorker] to handle loading operations. Will do nothing if one is already
     * registered.
     *
     * @param worker The [IndexingWorker] to register.
     */
    fun registerWorker(worker: IndexingWorker)

    /**
     * Unregister an [IndexingWorker] and drop any work currently being done by it. Does nothing if
     * given [IndexingWorker] is not the currently registered instance.
     *
     * @param worker The [IndexingWorker] to unregister.
     */
    fun unregisterWorker(worker: IndexingWorker)

    /**
     * Generically search for the [Music] associated with the given [Music.UID]. Note that this
     * method is much slower that type-specific find implementations, so this should only be used if
     * the type of music being searched for is entirely unknown.
     *
     * @param uid The [Music.UID] to search for.
     * @return The expected [Music] information, or null if it could not be found.
     */
    fun find(uid: Music.UID): Music?

    /**
     * Create a new [Playlist] of the given [Song]s.
     *
     * @param name The name of the new [Playlist].
     * @param songs The songs to populate the new [Playlist] with.
     */
    suspend fun createPlaylist(name: String, songs: List<Song>)

    /**
     * Rename a [Playlist].
     *
     * @param playlist The [Playlist] to rename.
     * @param name The name of the new [Playlist].
     */
    suspend fun renamePlaylist(playlist: Playlist, name: String)

    /**
     * Delete a [Playlist].
     *
     * @param playlist The playlist to delete.
     */
    suspend fun deletePlaylist(playlist: Playlist)

    /**
     * Delete a [Song] and its backing file from disk.
     *
     * @param song The song to delete.
     * @return Whether the song was successfully deleted.
     */
    suspend fun deleteSong(song: Song): Boolean

    /**
     * Delete the given [Song]s and their backing files from disk.
     *
     * @param songs The songs to delete.
     * @return Whether any song was successfully deleted.
     */
    suspend fun deleteSongs(songs: List<Song>): Boolean

    /**
     * Add the given [Song]s to a [Playlist].
     *
     * @param songs The [Song]s to add to the [Playlist].
     * @param playlist The [Playlist] to add to.
     */
    suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist)

    /**
     * Update the [Song]s of a [Playlist].
     *
     * @param playlist The [Playlist] to update.
     * @param songs The new [Song]s to be contained in the [Playlist].
     */
    suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>)

    /**
     * Request that a music loading operation is started by the current [IndexingWorker]. Does
     * nothing if one is not available.
     *
     * @param withCache Whether to load with the music cache or not.
     */
    fun requestIndex(withCache: Boolean)

    /** Request a music loading operation with optional silent execution and forced storage scan. */
    fun requestIndex(withCache: Boolean, forceStorageScan: Boolean, silent: Boolean)

    /**
     * Load the music library. Any prior loads will be canceled.
     *
     * @param worker The [IndexingWorker] to perform the work with.
     * @param withCache Whether to load with the music cache or not.
     * @return The top-level music loading [Job] started.
     */
    suspend fun index(
        worker: IndexingWorker,
        withCache: Boolean,
        forceStorageScan: Boolean = false,
        silent: Boolean = false,
    )

    /** A listener for changes to the stored music information. */
    interface UpdateListener {
        /**
         * Called when a change to the stored music information occurs.
         *
         * @param changes The [Changes] that have occurred.
         */
        fun onMusicChanges(changes: Changes)
    }

    /**
     * Flags indicating which kinds of music information changed.
     *
     * @param deviceLibrary Whether the current songs/albums/artists/genres has changed.
     * @param userLibrary Whether the current playlists have changed.
     */
    data class Changes(val deviceLibrary: Boolean, val userLibrary: Boolean)

    /** A listener for events in the music loading process. */
    interface IndexingListener {
        /** Called when the music loading state changed. */
        fun onIndexingStateChanged()
    }

    /** A persistent worker that can load music in the background. */
    interface IndexingWorker {
        /**
         * Request that the music loading process ([index]) should be started. Any prior loads
         * should be canceled.
         *
         * @param withCache Whether to use the music cache when loading.
         */
        fun requestIndex(
            withCache: Boolean,
            forceStorageScan: Boolean = false,
            silent: Boolean = false,
        )
    }
}

/**
 * Represents the current state of the music loader.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface IndexingState {
    /**
     * Music loading is on-going.
     *
     * @param progress The current progress of the music loading.
     */
    data class Indexing(val progress: IndexingProgress) : IndexingState

    /**
     * Music loading has completed.
     *
     * @param error If music loading has failed, the error that occurred will be here. Otherwise, it
     *   will be null.
     * @param diagnostics The tally of why files were dropped this run, when one was recorded. Null
     *   when loading aborted before the pipeline finished. When the error is null this still being
     *   present means the run completed; use it to explain an empty library.
     */
    data class Completed(val error: Exception?, val diagnostics: ScanReport?) : IndexingState
}

class MusicRepositoryImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val cache: MutableCache,
    private val storedPlaylists: StoredPlaylists,
    private val settingCovers: SettingCovers,
    private val musicSettings: MusicSettings,
    private val imageSettings: ImageSettings,
    private val searchIndex: SearchIndex,
    private val downloadRepository:
        javax.inject.Provider<org.oxycblt.auxio.download.DownloadRepository>,
) : MusicRepository {
    private val updateListeners = mutableListOf<MusicRepository.UpdateListener>()
    private val indexingListeners = mutableListOf<MusicRepository.IndexingListener>()
    private val playlistMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var backfillJob: Job? = null
    private val attemptedCoverKeys = ConcurrentHashMap.newKeySet<String>()

    private data class PendingIndexRequest(
        val withCache: Boolean,
        val forceStorageScan: Boolean,
        val silent: Boolean,
    )

    @Volatile private var pendingIndexRequest: PendingIndexRequest? = null
    @Volatile private var indexingWorker: IndexingWorker? = null

    @Volatile override var library: MutableLibrary? = null
    @Volatile private var previousCompletedState: IndexingState.Completed? = null
    @Volatile private var currentIndexingState: IndexingState? = null

    /** Rate limiting for indexing progress dispatches, see [emitIndexingProgress]. */
    @Volatile private var lastIndexingProgressEmitUptime = 0L

    /** Guards the one-shot MediaProvider rescan, see [requestMediaRescan]. */
    @Volatile private var mediaRescanRequested = false

    override val indexingState: IndexingState?
        get() = currentIndexingState ?: previousCompletedState

    @Synchronized
    override fun addUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Adding $listener to update listeners")
        updateListeners.add(listener)
        listener.onMusicChanges(MusicRepository.Changes(deviceLibrary = true, userLibrary = true))
    }

    @Synchronized
    override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Removing $listener to update listeners")
        if (!updateListeners.remove(listener)) {
            L.w("Update listener $listener was not added prior, cannot remove")
        }
    }

    @Synchronized
    override fun addIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Adding $listener to indexing listeners")
        indexingListeners.add(listener)
        listener.onIndexingStateChanged()
    }

    @Synchronized
    override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Removing $listener from indexing listeners")
        if (!indexingListeners.remove(listener)) {
            L.w("Indexing listener $listener was not added prior, cannot remove")
        }
    }

    @Synchronized
    override fun registerWorker(worker: IndexingWorker) {
        if (indexingWorker != null) {
            L.w("Worker is already registered")
            return
        }
        L.d("Registering worker $worker")
        indexingWorker = worker
        val pending = pendingIndexRequest
        pendingIndexRequest = null
        if (pending != null) {
            worker.requestIndex(
                withCache = pending.withCache,
                forceStorageScan = pending.forceStorageScan,
                silent = pending.silent,
            )
        }
    }

    @Synchronized
    override fun unregisterWorker(worker: IndexingWorker) {
        if (indexingWorker !== worker) {
            L.w("Given worker did not match current worker")
            return
        }
        L.d("Unregistering worker $worker")
        indexingWorker = null
        currentIndexingState = null
    }

    @Synchronized
    override fun find(uid: Music.UID) =
        (library?.run {
            findSong(uid)
                ?: findAlbum(uid)
                ?: findArtist(uid)
                ?: findGenre(uid)
                ?: findPlaylist(uid)
        })

    override suspend fun createPlaylist(name: String, songs: List<Song>) = playlistMutex.withLock {
        val library = synchronized(this) { library ?: return }
        L.d("Creating playlist $name with ${songs.size} songs")
        val newLibrary = library.createPlaylist(name, songs)
        synchronized(this) { this.library = newLibrary }
        searchIndex.build(newLibrary)
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String) = playlistMutex.withLock {
        val library = synchronized(this) { library ?: return }
        L.d("Renaming $playlist to $name")
        val newLibrary = library.renamePlaylist(playlist, name)
        synchronized(this) { this.library = newLibrary }
        searchIndex.build(newLibrary)
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun deletePlaylist(playlist: Playlist) = playlistMutex.withLock {
        val library = synchronized(this) { library ?: return }
        L.d("Deleting $playlist")
        val newLibrary = library.deletePlaylist(playlist)
        synchronized(this) { this.library = newLibrary }
        searchIndex.build(newLibrary)
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun deleteSong(song: Song): Boolean = deleteSongs(listOf(song))

    override suspend fun deleteSongs(songs: List<Song>): Boolean {
        var anyDeleted = false
        val deletedUris = mutableListOf<Uri>()
        for (song in songs) {
            L.d("Deleting $song")
            val uri = song.uri
            val deleted =
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    // Deletion via SAF tree grants does not need additional write permissions.
                    runCatching {
                            DocumentsContract.deleteDocument(context.contentResolver, uri)
                        }
                        .isSuccess
                } else {
                    val rowsDeleted =
                        runCatching { context.contentResolver.delete(uri, null, null) }
                            .getOrDefault(0)
                    if (rowsDeleted > 0) {
                        true
                    } else {
                        // On Android 11+, MediaStore.createDeleteRequest may have already deleted
                        // the file before this repository call. Check if the file is indeed gone.
                        val stillExists =
                            runCatching {
                                    context.contentResolver.openFileDescriptor(uri, "r")?.use {
                                        true
                                    } ?: false
                                }
                                .getOrDefault(false)
                        !stillExists
                    }
                }
            if (deleted) {
                anyDeleted = true
                deletedUris.add(uri)
            }
        }

        if (anyDeleted) {
            // Delete from database cache immediately so runFromCache() will not return them
            cache.delete(deletedUris)
            // Reload the library using the cache so the deleted song disappears everywhere.
            requestIndex(true)
        }
        return anyDeleted
    }

    override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) =
        playlistMutex.withLock {
            val library = synchronized(this) { library ?: return }
            L.d("Adding ${songs.size} songs to $playlist")
            val newLibrary = library.addToPlaylist(playlist, songs)
            synchronized(this) { this.library = newLibrary }
            searchIndex.build(newLibrary)
            withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
        }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) =
        playlistMutex.withLock {
            val library = synchronized(this) { library ?: return }
            L.d("Rewriting $playlist with ${songs.size} songs")
            val newLibrary = library.rewritePlaylist(playlist, songs)
            synchronized(this) { this.library = newLibrary }
            searchIndex.build(newLibrary)
            withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
        }

    @Synchronized
    override fun requestIndex(withCache: Boolean) {
        requestIndex(
            withCache,
            forceStorageScan = true,
            silent = musicSettings.isInitialScanCompleted,
        )
    }

    @Synchronized
    override fun requestIndex(withCache: Boolean, forceStorageScan: Boolean, silent: Boolean) {
        L.d(
            "Requesting index operation [cache=$withCache, forceStorageScan=$forceStorageScan, silent=$silent]"
        )
        val worker = indexingWorker
        if (worker != null) {
            pendingIndexRequest = null
            worker.requestIndex(withCache, forceStorageScan, silent)
        } else {
            val prev = pendingIndexRequest
            pendingIndexRequest =
                if (prev == null) {
                    PendingIndexRequest(withCache, forceStorageScan, silent)
                } else {
                    PendingIndexRequest(
                        withCache = prev.withCache && withCache,
                        forceStorageScan = prev.forceStorageScan || forceStorageScan,
                        silent = prev.silent && silent,
                    )
                }
            // If AuxioService is not currently alive, try waking it so manual rescans or folder
            // changes do not stay parked indefinitely in pendingIndexRequest.
            runCatching {
                val intent = Intent(context, AuxioService::class.java)
                intent.action = AuxioService.ACTION_START
                intent.putExtra(AuxioService.INTENT_KEY_START_ID, IntegerTable.START_ID_ACTIVITY)
                context.startService(intent)
            }
        }
    }

    override suspend fun index(
        worker: IndexingWorker,
        withCache: Boolean,
        forceStorageScan: Boolean,
        silent: Boolean,
    ) {
        L.d("Begin index [cache=$withCache, forceStorageScan=$forceStorageScan, silent=$silent]")
        try {
            indexImpl(withCache, forceStorageScan, silent)
        } catch (e: CancellationException) {
            // Got cancelled, propagate upwards to top-level co-routine.
            L.d("Loading routine was cancelled")
            throw e
        } catch (e: Exception) {
            // Music loading process failed due to something we have not handled.
            L.e("Music indexing failed")
            L.e(e.stackTraceToString())
            emitIndexingCompletion(e, null, silent)
        }
    }

    private suspend fun indexImpl(
        withCache: Boolean,
        forceStorageScan: Boolean = false,
        silent: Boolean = false,
    ) {
        L.d("Index requested, initializing")
        // Obtain configuration information
        val separators = Separators.from(musicSettings.separators)
        L.d("Separators: $separators")
        val nameFactory =
            if (musicSettings.intelligentSorting) {
                Naming.intelligent()
            } else {
                Naming.simple()
            }
        L.d("Names: $nameFactory")
        val purgedSharedCovers =
            withContext(Dispatchers.IO) { downloadRepository.get().purgeSharedFolderCovers() }
        val effectiveWithCache = withCache && !purgedSharedCovers
        val currentRevision = musicSettings.revision
        val newRevision = currentRevision?.takeIf { effectiveWithCache } ?: UUID.randomUUID()
        L.d("Revisions: cur=$currentRevision, new=$newRevision (purged=$purgedSharedCovers)")
        val cache = if (effectiveWithCache) cache else WriteOnlyMutableCache(cache)
        L.d("Cache: $cache")
        val covers = settingCovers.mutate(context, newRevision)
        L.d("Covers: $covers")
        val fs =
            when (musicSettings.locationMode) {
                LocationMode.SAF -> SAF.from(context, musicSettings.safQuery)
                LocationMode.MEDIA_STORE -> MediaStore.from(context, musicSettings.mediaStoreQuery)
            }
        L.d("FS: $fs")
        val storage = Storage(cache, covers, storedPlaylists)
        val interpretation = Interpretation(nameFactory, separators)
        val config = Config(fs, storage, interpretation)
        L.d("Running index...")
        val start = System.currentTimeMillis()
        val musikrInstance = Musikr.new(context, config)

        // Instant UI Presentation: If library is not yet loaded in memory and we have
        // cached music, load and emit from cache first so the UI is immediately populated (~15ms).
        if (library == null && withCache && musicSettings.isInitialScanCompleted) {
            try {
                L.d("Fast load directly from local cache database for instant startup...")
                val cachedResult = musikrInstance.runFromCache()
                if (cachedResult != null && cachedResult.library.songs.isNotEmpty()) {
                    L.d(
                        "Emitting cached library immediately (${cachedResult.library.songs.size} songs)"
                    )
                    emitLibrary(cachedResult.library)
                }
            } catch (e: Exception) {
                L.w("Failed to load initial cache: $e")
            }
        }

        // Fast scan of common music and download directories into MediaScanner to ensure external
        // downloads (Chrome, Telegram, WhatsApp, third-party downloaders) are registered in
        // MediaStore before indexing runs.
        val missingMediaStorePermission =
            musicSettings.locationMode == LocationMode.MEDIA_STORE && !hasStoragePermission()
        if (forceStorageScan && !missingMediaStorePermission) {
            val libraryCurrentlyEmpty = synchronized(this) { library?.songs.isNullOrEmpty() }
            withContext(Dispatchers.IO) { scanExternalAudioDirectories(libraryCurrentlyEmpty) }
        }

        val progressCallback: suspend (IndexingProgress) -> Unit =
            if (silent) {
                {}
            } else {
                { progress -> emitIndexingProgress(progress) }
            }

        L.d("Performing storage scan (withCache=$withCache, silent=$silent)...")
        val result = musikrInstance.run(progressCallback)

        L.d("Index finished in ${System.currentTimeMillis() - start}ms")
        // Music loading completed, update the revision right now so we re-use this work
        // later (skip revision advance & destructive cover cleanup if permission was not granted).
        if (!missingMediaStorePermission) {
            L.d("Revisioning from $currentRevision -> $newRevision")
            musicSettings.revision = newRevision
        }
        if (result.library.songs.isNotEmpty()) {
            musicSettings.isInitialScanCompleted = true
        }
        // Deliver the library to the rest of the app
        // This will more or less block until all required item translation and
        // cleanup finishes.
        L.d("Emitting new library")
        emitLibrary(result.library)

        // Asynchronously backfill missing covers for Novaura downloads only after a non-silent
        // scan so follow-up silent refreshes never loop or disrupt active browsing/playback.
        if (
            !silent && imageSettings.coverMode != CoverMode.OFF && result.library.songs.isNotEmpty()
        ) {
            backfillJob?.cancel()
            backfillJob = ioScope.launch { backfillNovauraCovers(result.library.songs) }
        }

        // An empty library right after a fresh query almost always means MediaProvider has not
        // indexed the files yet, so give the platform a chance to catch up and re-read it.
        if (
            result.library.songs.isEmpty() &&
                musicSettings.locationMode == LocationMode.MEDIA_STORE &&
                !missingMediaStorePermission
        ) {
            requestMediaRescan()
        }
        // Clean up old data that is now impossible for the app to be using.
        if (!missingMediaStorePermission) {
            L.d("Cleanup")
            result.cleanup()
        }
        // Finish up loading.
        L.d("Indexing complete")
        emitIndexingCompletion(null, result.diagnostics, silent)
    }

    private suspend fun backfillNovauraCovers(songs: Collection<Song>) {
        try {
            if (imageSettings.coverMode == CoverMode.OFF) return
            val novauraSongsWithoutCover = songs.filter { song ->
                song.cover == null && song.path.components.unixString.contains("Novaura")
            }
            if (novauraSongsWithoutCover.isEmpty()) return

            // Let the UI settle after initial scan before doing network/disk backfill work.
            delay(BACKFILL_START_DELAY_MS)

            var backfilledAny = false
            for (song in novauraSongsWithoutCover.take(10)) {
                val folderName = song.path.directory.name ?: continue
                val displayName = song.path.name ?: continue
                val key = "$folderName/$displayName"
                if (key in attemptedCoverKeys) continue
                attemptedCoverKeys.add(key)

                val songTitle = song.name.resolve(context)
                val songArtist = song.artists.resolveNames(context)

                val success =
                    downloadRepository
                        .get()
                        .backfillCoverForSong(
                            songTitle = songTitle,
                            songArtist = songArtist,
                            folderName = folderName,
                            displayName = displayName,
                        )
                if (success) {
                    backfilledAny = true
                }
            }

            if (backfilledAny) {
                delay(BACKFILL_REFRESH_DEBOUNCE_MS)
                if (currentIndexingState == null) {
                    L.d("Backfilled covers for Novaura downloads, requesting silent index update")
                    requestIndex(withCache = false, forceStorageScan = false, silent = true)
                } else {
                    L.d("Skipping silent backfill refresh because another index is in progress")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w("Error during backfillNovauraCovers: $e")
        }
    }

    /**
     * Fast scan of common music and download directories into MediaScanner so that external
     * downloads from browsers, Telegram, WhatsApp, USB/MTP, etc. are registered in MediaStore
     * before Musikr queries it.
     */
    private suspend fun scanExternalAudioDirectories(libraryCurrentlyEmpty: Boolean) {
        if (!hasStoragePermission()) return
        try {
            val filesToScan = mutableListOf<String>()
            val now = System.currentTimeMillis()
            val cutoff = now - RecentlyAddedHelper.EXPIRATION_WINDOW_MS
            val maxFiles = if (libraryCurrentlyEmpty) 500 else 250

            val targetDirs =
                buildList {
                        add(
                            Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_MUSIC
                            )
                        )
                        add(
                            Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS
                            )
                        )
                        add(
                            Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_PODCASTS
                            )
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            add(
                                Environment.getExternalStoragePublicDirectory(
                                    Environment.DIRECTORY_AUDIOBOOKS
                                )
                            )
                        }
                    }
                    .filterNotNull()

            outer@ for (dir in targetDirs) {
                if (!dir.exists() || !dir.isDirectory) continue
                for (file in dir.walkTopDown().maxDepth(4)) {
                    if (filesToScan.size >= maxFiles) break@outer
                    if (!file.isFile) continue
                    val ext = file.extension.lowercase(Locale.ROOT)
                    if (ext !in SCANNER_AUDIO_EXTENSIONS) continue
                    if (ExcludedPaths.isExcluded(file.absolutePath)) continue
                    if (libraryCurrentlyEmpty || file.lastModified() >= cutoff) {
                        filesToScan.add(file.absolutePath)
                    }
                }
            }

            if (filesToScan.isNotEmpty()) {
                L.d(
                    "Found ${filesToScan.size} external audio files (empty=$libraryCurrentlyEmpty), awaiting MediaScannerConnection"
                )
                awaitMediaScan(filesToScan.toTypedArray(), timeoutMs = 4_000L)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w("scanExternalAudioDirectories caught exception: $e")
        }
    }

    private suspend fun awaitMediaScan(paths: Array<String>, timeoutMs: Long): Int {
        if (paths.isEmpty()) return 0
        val indexedCount = AtomicInteger(0)
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Unit> { cont ->
                val remaining = AtomicInteger(paths.size)
                val resumed = AtomicBoolean(false)
                try {
                    MediaScannerConnection.scanFile(context, paths, null) { _, uri ->
                        if (uri != null) {
                            indexedCount.incrementAndGet()
                        }
                        if (
                            remaining.decrementAndGet() <= 0 &&
                                resumed.compareAndSet(false, true) &&
                                cont.isActive
                        ) {
                            cont.resume(Unit)
                        }
                    }
                } catch (e: Exception) {
                    L.w("MediaScannerConnection.scanFile threw exception: $e")
                    if (resumed.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(Unit)
                    }
                }
            }
        }
        return indexedCount.get()
    }

    /**
     * Ask the platform media scanner to re-index audio files across mounted volumes, once per
     * process, and trigger a follow-up index if new MediaStore rows are registered.
     */
    private fun hasStoragePermission(): Boolean {
        val permission =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestMediaRescan() {
        if (!hasStoragePermission()) {
            L.d("Skipping media rescan request while storage permission is missing")
            return
        }
        if (mediaRescanRequested) {
            return
        }
        mediaRescanRequested = true
        val storageManager = context.getSystemServiceCompat(StorageManager::class)
        val roots =
            storageManager.storageVolumes.mapNotNull { volume ->
                resolveVolumeDirectoryPath(volume)
            }
        if (roots.isEmpty()) {
            L.w("No mounted volume directory to rescan")
            return
        }
        ioScope.launch {
            try {
                val discoveredFiles = mutableListOf<String>()
                outer@ for (rootPath in roots) {
                    val rootDir = java.io.File(rootPath)
                    if (!rootDir.exists() || !rootDir.isDirectory) continue
                    val walker =
                        rootDir.walkTopDown().maxDepth(5).onEnter { dir ->
                            val name = dir.name
                            !name.startsWith(".") &&
                                !name.equals("Android", ignoreCase = true) &&
                                !ExcludedPaths.isExcluded(dir.absolutePath)
                        }
                    for (file in walker) {
                        if (discoveredFiles.size >= 1_000) break@outer
                        if (
                            file.isFile &&
                                file.extension.lowercase(Locale.ROOT) in SCANNER_AUDIO_EXTENSIONS &&
                                !ExcludedPaths.isExcluded(file.absolutePath)
                        ) {
                            discoveredFiles.add(file.absolutePath)
                        }
                    }
                }
                val targets =
                    if (discoveredFiles.isNotEmpty()) {
                        discoveredFiles.toTypedArray()
                    } else {
                        roots.toTypedArray()
                    }
                L.d(
                    "Library is empty, asking MediaScannerConnection to rescan ${targets.size} paths"
                )
                val newlyIndexed = awaitMediaScan(targets, timeoutMs = 12_000L)
                if (
                    newlyIndexed > 0 &&
                        synchronized(this@MusicRepositoryImpl) { library?.songs.isNullOrEmpty() }
                ) {
                    L.d(
                        "MediaScanner registered $newlyIndexed audio URIs; scheduling follow-up index"
                    )
                    requestIndex(withCache = true, forceStorageScan = false, silent = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mediaRescanRequested = false
                L.e("Media rescan request failed")
                L.e(e.stackTraceToString())
            }
        }
    }

    private suspend fun emitIndexingProgress(progress: IndexingProgress) {
        // Musikr reports progress once per song, so a large library produces tens of thousands of
        // callbacks. Each one used to take the lock and fan out to every listener, which is far
        // more
        // often than a progress bar can actually be seen changing. Coalescing to a fixed rate keeps
        // the bar smooth and drops the dispatch count by orders of magnitude. Safe to drop events
        // here because the terminal state is delivered separately by emitIndexingCompletion.
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastIndexingProgressEmitUptime
        if (elapsed < INDEXING_PROGRESS_INTERVAL_MS) {
            // Still yield even when skipping, otherwise the tight indexing loop stops cooperating
            // with the rest of the coroutine.
            yield()
            return
        }
        lastIndexingProgressEmitUptime = now

        yield()
        synchronized(this) {
            currentIndexingState = IndexingState.Indexing(progress)
            for (listener in indexingListeners) {
                listener.onIndexingStateChanged()
            }
        }
    }

    private suspend fun emitLibrary(newLibrary: MutableLibrary) {
        val deviceLibraryChanged: Boolean
        val userLibraryChanged: Boolean
        // We want to make sure that all reads and writes are synchronized due to the sheer
        // amount of consumers of MusicRepository.
        synchronized(this) {
            val prevSongs = this.library?.songs?.size
            val nextSongs = newLibrary.songs.size
            // It's possible that this reload might have changed nothing, so make sure that
            // hasn't happened before dispatching a change to all consumers.

            // This is an old compat shim back when device library and user library were different
            // thinks. For the sake of avoiding drastic changes, it sticks around.
            // TODO: Remove this once you start work on kindred.
            deviceLibraryChanged =
                this.library?.songs != newLibrary.songs ||
                    this.library?.albums != newLibrary.albums ||
                    this.library?.artists != newLibrary.artists ||
                    this.library?.genres != newLibrary.genres
            if (deviceLibraryChanged && prevSongs != null && prevSongs != nextSongs) {
                L.d("Library song count changed: $prevSongs -> $nextSongs")
            }
            userLibraryChanged = this.library?.playlists != newLibrary.playlists
            if (!deviceLibraryChanged && !userLibraryChanged) {
                L.d("Library has not changed, skipping update")
                return
            }

            this.library = newLibrary
        }

        // Pre-build the in-memory SearchIndex before notifying listeners so SearchViewModel,
        // MainActivity, and MediaBrowserService never query a stale or empty snapshot.
        searchIndex.build(newLibrary)

        // Consumers expect their updates to be on the main thread (notably PlaybackService),
        // so switch to it.
        withContext(Dispatchers.Main) {
            dispatchLibraryChange(deviceLibraryChanged, userLibraryChanged)
        }
    }

    private suspend fun emitIndexingCompletion(
        error: Exception?,
        diagnostics: ScanReport? = null,
        silent: Boolean = false,
    ) {
        yield()
        synchronized(this) {
            if (!silent) {
                previousCompletedState = IndexingState.Completed(error, diagnostics)
            }
            currentIndexingState = null
            L.d("Dispatching completion state [error=$error, silent=$silent]")
            for (listener in indexingListeners) {
                listener.onIndexingStateChanged()
            }
        }
    }

    private fun resolveVolumeDirectoryPath(volume: StorageVolume): String? =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                volume.directory?.absolutePath
            } else {
                val state = volume.state
                if (
                    state == Environment.MEDIA_MOUNTED ||
                        state == Environment.MEDIA_MOUNTED_READ_ONLY
                ) {
                    @Suppress("DiscouragedPrivateApi")
                    StorageVolume::class.java.getMethod("getPath").invoke(volume) as? String
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            L.w("Could not resolve directory of volume: $e")
            null
        }

    @Synchronized
    private fun dispatchLibraryChange(device: Boolean, user: Boolean) {
        val changes = MusicRepository.Changes(device, user)
        L.d("Dispatching library change [changes=$changes]")
        for (listener in updateListeners) {
            listener.onMusicChanges(changes)
        }
    }

    private companion object {
        /**
         * Minimum gap between indexing progress dispatches. 10Hz is already faster than a progress
         * bar can be perceived to move, so nothing is lost visually.
         */
        const val INDEXING_PROGRESS_INTERVAL_MS = 100L

        const val BACKFILL_START_DELAY_MS = 2_500L
        const val BACKFILL_REFRESH_DEBOUNCE_MS = 1_500L

        val SCANNER_AUDIO_EXTENSIONS =
            setOf(
                "mp3",
                "m4a",
                "flac",
                "ogg",
                "oga",
                "opus",
                "wav",
                "aac",
                "webm",
                "mka",
                "wma",
                "aiff",
                "aif",
                "ape",
                "wv",
                "dsf",
                "dff",
                "m4b",
                "alac",
            )
    }
}
