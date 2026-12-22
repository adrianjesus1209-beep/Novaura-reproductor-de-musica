/*
 * Copyright (c) 2021 Auxio Project
 * MediaSessionHolder.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import javax.inject.Inject
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.ForegroundListener
import org.oxycblt.auxio.ForegroundServiceNotification
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.image.BitmapProvider
import org.oxycblt.auxio.image.ImageSettings
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.music.service.MediaSessionUID
import org.oxycblt.auxio.music.service.toMediaDescription
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.playback.state.QueueChange
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.util.newBroadcastPendingIntent
import org.oxycblt.auxio.util.newMainPendingIntent
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A component that mirrors the current playback state into the [MediaSessionCompat] and
 * [PlaybackNotification].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class MediaSessionHolder
private constructor(
    private val context: Context,
    private val foregroundListener: ForegroundListener,
    private val playbackManager: PlaybackStateManager,
    private val bitmapProvider: BitmapProvider,
    private val imageSettings: ImageSettings,
    private val mediaSessionInterface: MediaSessionInterface,
    private val sessionCoordinator: MediaSessionCoordinator,
) : PlaybackStateManager.Listener, ImageSettings.Listener {

    class Factory
    @Inject
    constructor(
        private val playbackManager: PlaybackStateManager,
        private val bitmapProvider: BitmapProvider,
        private val imageSettings: ImageSettings,
        private val mediaSessionInterface: MediaSessionInterface,
        private val sessionCoordinator: MediaSessionCoordinator,
    ) {
        fun create(context: Context, foregroundListener: ForegroundListener) =
            MediaSessionHolder(
                context,
                foregroundListener,
                playbackManager,
                bitmapProvider,
                imageSettings,
                mediaSessionInterface,
                sessionCoordinator,
            )
    }

    private val mediaSession = MediaSessionCompat(context, context.packageName)
    private var currentQueueWindow: IntRange = IntRange.EMPTY
    private var lastUploadedQueueSize: Int = -1
    val token: MediaSessionCompat.Token
        get() = mediaSession.sessionToken

    val notification: ForegroundServiceNotification
        field = PlaybackNotification(context, mediaSession.sessionToken)

    fun attach() {
        playbackManager.addListener(this)
        imageSettings.registerListener(this)
        sessionCoordinator.registerLocal {
            if (playbackManager.progression.isPlaying) {
                playbackManager.playing(false)
            }
            mediaSession.isActive = false
        }
        mediaSession.apply {
            isActive = playbackManager.currentSong != null
            setQueueTitle(context.getString(R.string.lbl_queue))
            setCallback(mediaSessionInterface)
        }
    }

    fun tryMediaButtonIntent(intent: Intent): Boolean =
        MediaButtonReceiver.handleIntent(mediaSession, intent) != null

    /**
     * Release this instance, closing the [MediaSessionCompat] and preventing any further updates to
     * the [PlaybackNotification].
     */
    fun release() {
        sessionCoordinator.unregisterLocal()
        bitmapProvider.release()
        playbackManager.removeListener(this)
        imageSettings.unregisterListener(this)
        mediaSession.apply {
            isActive = false
            release()
        }
    }

    // --- PLAYBACKSTATEMANAGER OVERRIDES ---

    override fun onIndexMoved(index: Int) {
        updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
        val queue = playbackManager.queue
        if (
            shouldRewindowQueue(
                queueSize = queue.size,
                activeIndex = index,
                currentWindow = currentQueueWindow,
            )
        ) {
            updateQueue(queue, index)
        }
        invalidateSessionState()
    }

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        updateQueue(queue, index)
        when (change.type) {
            // Nothing special to do with mapping changes.
            QueueChange.Type.MAPPING -> {}
            // Index changed, ensure playback state's index changes.
            QueueChange.Type.INDEX -> invalidateSessionState()
            // Song changed, ensure metadata changes.
            QueueChange.Type.SONG ->
                updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
        }
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        updateQueue(queue, index)
        invalidateSessionState()
        mediaSession.setShuffleMode(
            if (isShuffled) {
                PlaybackStateCompat.SHUFFLE_MODE_ALL
            } else {
                PlaybackStateCompat.SHUFFLE_MODE_NONE
            }
        )
        invalidateNotificationActions()
    }

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        sessionCoordinator.activateLocal()
        mediaSession.isActive = true
        updateMediaMetadata(playbackManager.currentSong, parent)
        updateQueue(queue, index)
        invalidateSessionState()
    }

    override fun onSessionEnded() {
        L.d("Session ended, resetting media session")
        currentQueueWindow = IntRange.EMPTY
        lastUploadedQueueSize = -1
        mediaSession.setQueue(emptyList())
        mediaSession.setMetadata(emptyMetadata)
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder().setState(PlaybackStateCompat.STATE_NONE, 0, 0f).build()
        )
        mediaSession.isActive = false
    }

    override fun onProgressionChanged(progression: Progression) {
        if (progression.isPlaying) {
            sessionCoordinator.activateLocal()
            mediaSession.isActive = true
        }
        invalidateSessionState()
        notification.updatePlaying(playbackManager.progression.isPlaying)
        foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
    }

    override fun onRepeatModeChanged(repeatMode: RepeatMode) {
        mediaSession.setRepeatMode(
            when (repeatMode) {
                RepeatMode.NONE -> PlaybackStateCompat.REPEAT_MODE_NONE
                RepeatMode.TRACK -> PlaybackStateCompat.REPEAT_MODE_ONE
                RepeatMode.ALL -> PlaybackStateCompat.REPEAT_MODE_ALL
            }
        )

        invalidateNotificationActions()
    }

    // --- SETTINGS OVERRIDES ---

    override fun onImageSettingsChanged() {
        // Need to reload the metadata cover.
        updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
    }

    // --- MEDIASESSION OVERRIDES ---

    // --- INTERNAL ---

    /**
     * Upload a new [MediaMetadataCompat] based on the current playback state to the
     * [MediaSessionCompat] and [PlaybackNotification].
     *
     * @param song The current [Song] to create the [MediaMetadataCompat] from, or null if no [Song]
     *   is currently playing.
     * @param parent The current [MusicParent] to create the [MediaMetadataCompat] from, or null if
     *   playback is currently occuring from all songs.
     */
    private fun updateMediaMetadata(song: Song?, parent: MusicParent?) {
        L.d("Updating media metadata to $song with $parent")
        if (song == null) {
            // Nothing playing, reset the MediaSession and close the notification.
            L.d("Nothing playing, resetting media session")
            mediaSession.setMetadata(emptyMetadata)
            return
        }

        // Populate MediaMetadataCompat. For efficiency, cache some fields that are re-used
        // several times.
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        val album = song.album.name.resolve(context)
        val builder =
            MediaMetadataCompat.Builder()
                .putText(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putText(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                // Note: We would leave the artist field null if it didn't exist and let downstream
                // consumers handle it, but that would break the notification display.
                .putText(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putText(
                    MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST,
                    song.album.artists.resolveNames(context),
                )
                .putText(MediaMetadataCompat.METADATA_KEY_AUTHOR, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_COMPOSER, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_WRITER, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_GENRE, song.genres.resolveNames(context))
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, song.durationMs)
                .putText(
                    PlaybackNotification.KEY_PARENT,
                    parent?.name?.resolve(context) ?: context.getString(R.string.lbl_all_songs),
                )
                .apply {
                    song.artists.firstOrNull()?.uid?.let { artistUid ->
                        putText(
                            KEY_SUBTITLE_LINK_MEDIA_ID,
                            MediaSessionUID.SingleItem(artistUid).toString(),
                        )
                    }
                }
                .putText(
                    KEY_DESCRIPTION_LINK_MEDIA_ID,
                    MediaSessionUID.SingleItem(song.album.uid).toString(),
                )
        // These fields are nullable and so we must check first before adding them to the fields.
        song.track?.let {
            L.d("Adding track information")
            builder.putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, it.toLong())
        }
        song.disc?.let {
            L.d("Adding disc information")
            builder.putLong(MediaMetadataCompat.METADATA_KEY_DISC_NUMBER, it.number.toLong())
        }
        song.date?.let {
            L.d("Adding date information")
            builder.putString(MediaMetadataCompat.METADATA_KEY_DATE, it.toString())
            builder.putLong(MediaMetadataCompat.METADATA_KEY_YEAR, it.year.toLong())
        }

        // We are normally supposed to use URIs for album art, but that removes some of the
        // nice things we can do like square cropping (we crop at runtime since it lets us avoid
        // heavy image processing pipelines) or high quality covers (the default lower downsamples
        // much more than the runtime bitmap downsampler). Instead, we load a full-size bitmap into
        // the media session and take the performance hit.
        bitmapProvider.load(
            song,
            object : BitmapProvider.Target {
                override fun onConfigRequest(builder: ImageRequest.Builder): ImageRequest.Builder =
                    // MediaMetadataCompat and Notification bitmaps must be software-backed because
                    // SystemUI/Bluetooth Binder IPC and remote views reject HARDWARE Bitmaps.
                    builder
                        .size(MediaSessionCompat.getBitmapDimensionLimit())
                        .memoryCachePolicy(CachePolicy.READ_ONLY)
                        .allowHardware(false)

                override fun onCompleted(bitmap: Bitmap?) {
                    L.d("Bitmap loaded, applying media session and posting notification")
                    if (bitmap != null) {
                        builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bitmap)
                        builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bitmap)
                    }
                    val metadata = builder.build()
                    mediaSession.setMetadata(metadata)
                    notification.updateMetadata(metadata)
                    foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
                }
            },
        )
    }

    /**
     * Upload a bounded window of the queue around [activeIndex] to the [MediaSessionCompat] to keep
     * Binder IPC transactions fast and safely below the 1 MB parcel limit on large libraries.
     */
    private fun updateQueue(queue: List<Song>, activeIndex: Int) {
        val window = computeQueueWindow(queue.size, activeIndex)
        currentQueueWindow = window
        lastUploadedQueueSize = queue.size
        if (window.isEmpty()) {
            mediaSession.setQueue(emptyList())
            return
        }
        val queueItems =
            ArrayList<MediaSessionCompat.QueueItem>(window.last - window.first + 1).apply {
                for (i in window) {
                    val song = queue[i]
                    val description =
                        song.toMediaDescription(
                            context,
                            { putInt(MediaSessionInterface.KEY_QUEUE_POS, i) },
                        )
                    add(MediaSessionCompat.QueueItem(description, i.toLong()))
                }
            }
        L.d("Uploading ${queueItems.size}/${queue.size} songs ($window) to MediaSession queue")
        mediaSession.setQueue(queueItems)
    }

    /** Invalidate the current [MediaSessionCompat]'s [PlaybackStateCompat]. */
    private fun invalidateSessionState() {
        L.d("Updating media session playback state")

        val state =
            // InternalPlayer.State handles position/state information.
            playbackManager.progression
                .intoPlaybackState(PlaybackStateCompat.Builder())
                .setActions(MediaSessionInterface.ACTIONS)
                // Active queue ID corresponds to the indices we populated prior, use them here.
                .setActiveQueueItemId(playbackManager.index.toLong())

        // Android 13+ relies on custom actions in the notification.
        // Action 1 (far left): Shuffle toggle
        val shuffleAction =
            PlaybackStateCompat.CustomAction.Builder(
                    PlaybackActions.ACTION_INVERT_SHUFFLE,
                    context.getString(R.string.desc_shuffle),
                    if (playbackManager.isShuffled) {
                        R.drawable.ic_shuffle_on_24
                    } else {
                        R.drawable.ic_shuffle_off_24
                    },
                )
                .build()
        state.addCustomAction(shuffleAction)

        // Action 2 (far right): Close playback ("X")
        val closeAction =
            PlaybackStateCompat.CustomAction.Builder(
                    PlaybackActions.ACTION_EXIT,
                    context.getString(R.string.desc_exit),
                    R.drawable.ic_close_24,
                )
                .build()
        state.addCustomAction(closeAction)

        // Action 3 (overflow / fallback): Repeat toggle
        val repeatAction =
            PlaybackStateCompat.CustomAction.Builder(
                    PlaybackActions.ACTION_INC_REPEAT_MODE,
                    context.getString(R.string.desc_change_repeat),
                    playbackManager.repeatMode.icon,
                )
                .build()
        state.addCustomAction(repeatAction)

        mediaSession.setPlaybackState(state.build())
    }

    /** Invalidate the repeat and shuffle notification actions. */
    private fun invalidateNotificationActions() {
        L.d("Invalidating notification actions")
        invalidateSessionState()

        notification.updateShuffled(playbackManager.isShuffled)
        foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
    }

    companion object {
        private const val KEY_SUBTITLE_LINK_MEDIA_ID =
            "androidx.car.app.mediaextensions.KEY_SUBTITLE_LINK_MEDIA_ID"
        private const val KEY_DESCRIPTION_LINK_MEDIA_ID =
            "androidx.car.app.mediaextensions.KEY_DESCRIPTION_LINK_MEDIA_ID"
        internal const val MAX_SESSION_QUEUE_ITEMS = 100
        internal const val SESSION_QUEUE_LEADING_ITEMS = 25
        internal const val SESSION_QUEUE_REWINDOW_MARGIN = 10
        private val emptyMetadata = MediaMetadataCompat.Builder().build()

        internal fun computeQueueWindow(
            queueSize: Int,
            activeIndex: Int,
            maxWindowSize: Int = MAX_SESSION_QUEUE_ITEMS,
            leadingCount: Int = SESSION_QUEUE_LEADING_ITEMS,
        ): IntRange {
            if (queueSize <= 0 || maxWindowSize <= 0) {
                return IntRange.EMPTY
            }
            if (queueSize <= maxWindowSize) {
                return 0 until queueSize
            }
            val clampedIndex = activeIndex.coerceIn(0, queueSize - 1)
            val maxStart = (queueSize - maxWindowSize).coerceAtLeast(0)
            val start = (clampedIndex - leadingCount).coerceIn(0, maxStart)
            val endInclusive = (start + maxWindowSize - 1).coerceAtMost(queueSize - 1)
            return start..endInclusive
        }

        internal fun shouldRewindowQueue(
            queueSize: Int,
            activeIndex: Int,
            currentWindow: IntRange,
            margin: Int = SESSION_QUEUE_REWINDOW_MARGIN,
        ): Boolean {
            if (queueSize <= 0) return !currentWindow.isEmpty()
            if (currentWindow.isEmpty()) return true
            if (currentWindow.first == 0 && currentWindow.last >= queueSize - 1) return false
            if (activeIndex !in currentWindow) return true
            val nearStart = currentWindow.first > 0 && activeIndex - currentWindow.first <= margin
            val nearEnd =
                currentWindow.last < queueSize - 1 && currentWindow.last - activeIndex <= margin
            return nearStart || nearEnd
        }
    }
}

/**
 * The playback notification component. Due to race conditions regarding notification updates, this
 * component is not self-sufficient. [MediaSessionHolder] should be used instead of manage it.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@SuppressLint("RestrictedApi")
private class PlaybackNotification(
    private val context: Context,
    sessionToken: MediaSessionCompat.Token,
) : ForegroundServiceNotification(context, CHANNEL_INFO) {
    init {
        setSmallIcon(R.drawable.ic_novaura_stat_24)
        setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        setShowWhen(false)
        setSilent(true)
        setContentIntent(context.newMainPendingIntent())
        setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        addAction(
            buildAction(context, PlaybackActions.ACTION_SKIP_PREV, R.drawable.ic_skip_prev_24)
        )
        addAction(buildPlayPauseAction(context, true))
        addAction(
            buildAction(context, PlaybackActions.ACTION_SKIP_NEXT, R.drawable.ic_skip_next_24)
        )
        addAction(buildShuffleAction(context, false))
        addAction(buildAction(context, PlaybackActions.ACTION_EXIT, R.drawable.ic_close_24))

        setStyle(
            MediaStyle(this).setMediaSession(sessionToken).setShowActionsInCompactView(0, 1, 2, 4)
        )
    }

    override val code: Int
        get() = IntegerTable.PLAYBACK_NOTIFICATION_CODE

    // --- STATE FUNCTIONS ---

    /**
     * Update the currently shown metadata in this notification.
     *
     * @param metadata The [MediaMetadataCompat] to display in this notification.
     */
    fun updateMetadata(metadata: MediaMetadataCompat) {
        L.d("Updating shown metadata")
        val albumArt = metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
        if (albumArt != null) {
            setLargeIcon(albumArt)
        } else {
            // setLargeIcon(null) doesn't reliably clear the icon on all devices.
            // Use a transparent 1x1 bitmap instead.
            setLargeIcon(EMPTY_BITMAP)
        }
        setContentTitle(metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
        setContentText(metadata.getText(MediaMetadataCompat.METADATA_KEY_ARTIST))
        setSubText(metadata.getText(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION))
    }

    /**
     * Update the playing state shown in this notification.
     *
     * @param isPlaying Whether playback should be indicated as ongoing or paused.
     */
    fun updatePlaying(isPlaying: Boolean) {
        L.d("Updating playing state: $isPlaying")
        mActions[1] = buildPlayPauseAction(context, isPlaying)
    }

    /**
     * Update the secondary action in this notification to show the current shuffle state.
     *
     * @param isShuffled Whether the queue is currently shuffled or not.
     */
    fun updateShuffled(isShuffled: Boolean) {
        L.d("Applying shuffle action: $isShuffled")
        mActions[3] = buildShuffleAction(context, isShuffled)
    }

    // --- NOTIFICATION ACTION BUILDERS ---

    private fun buildPlayPauseAction(
        context: Context,
        isPlaying: Boolean,
    ): NotificationCompat.Action {
        val drawableRes =
            if (isPlaying) {
                R.drawable.ic_pause_24
            } else {
                R.drawable.ic_play_24
            }
        return buildAction(context, PlaybackActions.ACTION_PLAY_PAUSE, drawableRes)
    }

    private fun buildShuffleAction(
        context: Context,
        isShuffled: Boolean,
    ): NotificationCompat.Action {
        val drawableRes =
            if (isShuffled) {
                R.drawable.ic_shuffle_on_24
            } else {
                R.drawable.ic_shuffle_off_24
            }
        return buildAction(context, PlaybackActions.ACTION_INVERT_SHUFFLE, drawableRes)
    }

    private fun buildAction(context: Context, actionName: String, @DrawableRes iconRes: Int) =
        NotificationCompat.Action.Builder(
                iconRes,
                actionName,
                context.newBroadcastPendingIntent(actionName),
            )
            .build()

    companion object {
        const val KEY_PARENT = BuildConfig.APPLICATION_ID + ".metadata.PARENT"

        /** Notification channel used by solely the playback notification. */
        private val CHANNEL_INFO =
            ChannelInfo(
                id = BuildConfig.APPLICATION_ID + ".channel.PLAYBACK",
                nameRes = R.string.lbl_playback,
            )

        /** Cached 2x2 transparent bitmap. 2x2 to stop palette extraction blowing up the app */
        private val EMPTY_BITMAP: Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    }
}
