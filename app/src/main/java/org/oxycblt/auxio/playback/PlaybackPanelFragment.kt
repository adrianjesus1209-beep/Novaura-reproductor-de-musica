/*
 * Copyright (c) 2021 Auxio Project
 * PlaybackPanelFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.updatePadding
import androidx.dynamicanimation.animation.SpringForce
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil3.ImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.abs
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentPlaybackPanelBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.image.coil.BlurTransformation
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.music.decision.AddToPlaylistDialogArgs
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.playback.audio.AudioLevelProcessor
import org.oxycblt.auxio.playback.queue.QueueViewModel
import org.oxycblt.auxio.playback.session.SessionPlaylistManager
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.auxio.playback.stats.PlaybackStatsManager
import org.oxycblt.auxio.playback.ui.StyledSeekBar
import org.oxycblt.auxio.playback.ui.stepper.Direction
import org.oxycblt.auxio.playback.ui.stepper.StepperOverlay
import org.oxycblt.auxio.playback.ui.swiper.CarouselTransformer
import org.oxycblt.auxio.playback.ui.swiper.CoverPagerAdapter
import org.oxycblt.auxio.playback.ui.swiper.UserAwarePagerCallback
import org.oxycblt.auxio.playback.ui.tracklist.PlaybackTrackAdapter
import org.oxycblt.auxio.ui.PressPreset
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.ui.animateTabEntrance
import org.oxycblt.auxio.ui.applyPressFeedback
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.dampen
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.recycler
import org.oxycblt.auxio.util.smoothScrollByPageTo
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] more information about the currently playing song, alongside all
 * available controls.
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Improve flickering situation on play button
 */
@AndroidEntryPoint
class PlaybackPanelFragment :
    ViewBindingFragment<FragmentPlaybackPanelBinding>(),
    Toolbar.OnMenuItemClickListener,
    StyledSeekBar.Listener,
    StepperOverlay.Listener {
    @Inject lateinit var audioLevelProcessor: AudioLevelProcessor
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var favoritesManager: org.oxycblt.auxio.music.FavoritesManager
    @Inject lateinit var sessionPlaylistManager: SessionPlaylistManager
    @Inject lateinit var playbackStatsManager: PlaybackStatsManager

    private enum class QueueFilterMode {
        ALL,
        RECENT,
        POPULAR,
        DISCOVER,
    }

    private var currentFilterMode = QueueFilterMode.ALL
    private var displayedTracks: List<Song> = emptyList()

    private val audioLevelProvider = { audioLevelProcessor.level }
    private val audioReactivityProvider = { audioLevelProcessor.strength }

    private val coverPagerAdapter by lazy {
        CoverPagerAdapter(this, audioLevelProvider, audioReactivityProvider, favoritesManager)
    }
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val queueModel: QueueViewModel by viewModels()
    private var blurDisposable: Disposable? = null
    private var trackTouchHelper: ItemTouchHelper? = null
    private val trackAdapter =
        PlaybackTrackAdapter(
            onTrackClick = { index, song ->
                val queue = queueModel.queue.value
                if (
                    currentFilterMode == QueueFilterMode.ALL &&
                        queue.size > 1 &&
                        queue.getOrNull(index)?.uid == song.uid
                ) {
                    queueModel.goto(index)
                } else if (displayedTracks.isNotEmpty()) {
                    playbackModel.playFromSongList(song, displayedTracks)
                } else {
                    queueModel.goto(index)
                }
            },
            onTrackLongClick = { song ->
                listModel.openMenu(R.menu.song, song, PlaySong.ByItself)
            },
            onStartDrag = { holder ->
                if (currentFilterMode == QueueFilterMode.ALL && queueModel.queue.value.size > 1) {
                    trackTouchHelper?.startDrag(holder)
                }
            },
        )
    private var userAwarePagerCallback: UserAwarePagerCallback? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackPanelBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackPanelBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.systemBarInsetsCompat
            val tracklist = binding.playbackTracklist
            if (tracklist != null) {
                view.updatePadding(bottom = 0)
                val spacingLarge = view.context.getDimenPixels(R.dimen.spacing_large)
                tracklist.updatePadding(bottom = bars.bottom + (spacingLarge * 3))
            } else {
                view.updatePadding(bottom = bars.bottom)
            }
            insets
        }

        binding.playbackToolbar.apply {
            setNavigationOnClickListener { playbackModel.openMain() }
            setOnMenuItemClickListener(this@PlaybackPanelFragment)
            setOnOverflowMenuClick {
                playbackModel.song.value?.let { currentSong ->
                    listModel.openMenu(R.menu.song, currentSong, PlaySong.ByItself)
                }
            }
        }

        binding.playbackPager.apply {
            // intentional LTR override since thepager is a chronological element
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            adapter = coverPagerAdapter
            userAwarePagerCallback =
                UserAwarePagerCallback(this) {
                        // Posting the queue goto command prevents the seekbar pos from desyncing
                        // from the song's duration, which creates a visual flicker in the seekbar.
                        post { queueModel.goto(it) }
                    }
                    .also { it.attach() }
            setPageTransformer(CarouselTransformer())
            // Only the visible cover animates its glow, so the adapter needs to follow the pager.
            registerOnPageChangeCallback(
                object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageSelected(position: Int) {
                        coverPagerAdapter.setSelectedPosition(position)
                    }
                }
            )
            coverPagerAdapter.setSelectedPosition(currentItem)
            recycler().apply {
                // Make it possible to collapse the bottom sheet from the ViewPager's touch area.
                isNestedScrollingEnabled = false
                // Visual effect consistency
                // TODO: Custom overscroll?
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            // Make it easier to collapse the bottom sheet
            dampen()
            offscreenPageLimit = 2
        }

        // Set up fast seek overlay
        binding.playbackSong.apply {
            isSelected = true
            setOnClickListener { navigateToCurrentSong() }
        }
        binding.playbackArtist.apply {
            isSelected = true
            setOnClickListener { navigateToCurrentArtist() }
        }
        binding.playbackAlbum?.apply {
            isSelected = true
            setOnClickListener { navigateToCurrentAlbum() }
        }

        binding.playbackSeekBar?.listener = this
        // Hand the seek bar the same audio sources the cover glow uses. These are read on each
        // drawn frame rather than pushed, so neither the audio thread nor the settings need to
        // notify anything here.
        binding.playbackSeekBar?.apply {
            setAudioLevelProvider(audioLevelProvider)
            setAudioReactivityProvider(audioReactivityProvider)
        }

        // Set up actions
        // TODO: Add better playback button accessibility
        binding.playbackRepeat.setOnClickListener { playbackModel.toggleRepeatMode() }
        binding.playbackSkipPrev.setOnClickListener { playbackModel.prev() }
        binding.playbackPlayPause.apply {
            @SuppressLint("RestrictedApi")
            setCornerSpringForce(
                SpringForce().apply {
                    stiffness = 700f
                    dampingRatio = 0.9f
                }
            )
            setOnClickListener { playbackModel.togglePlaying() }
        }
        binding.playbackSkipNext.setOnClickListener { playbackModel.next() }
        binding.playbackShuffle.setOnClickListener { playbackModel.toggleShuffled() }
        binding.btnPlaybackSave?.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                val song = playbackModel.song.value ?: return@setOnClickListener
                openAddToPlaylistDialog(listOf(song))
            }
        }
        binding.btnQueueSave?.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                openAddToPlaylistDialog(resolveSongsToSave())
            }
        }
        setupQueueFilterChips(binding)
        binding.playbackMore?.setOnClickListener {
            playbackModel.song.value?.let {
                listModel.openMenu(R.menu.song, it, PlaySong.ByItself)
            }
        }
        binding.playbackTracklist?.apply {
            adapter = trackAdapter
            val dragCallback =
                object :
                    ItemTouchHelper.SimpleCallback(
                        ItemTouchHelper.UP or ItemTouchHelper.DOWN,
                        0,
                    ) {
                    override fun onMove(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                        target: RecyclerView.ViewHolder,
                    ): Boolean {
                        if (
                            currentFilterMode != QueueFilterMode.ALL ||
                                queueModel.queue.value.size <= 1
                        ) {
                            return false
                        }
                        val from = viewHolder.bindingAdapterPosition
                        val to = target.bindingAdapterPosition
                        if (
                            from == RecyclerView.NO_POSITION ||
                                to == RecyclerView.NO_POSITION ||
                                from == to
                        ) {
                            return false
                        }
                        trackAdapter.moveItem(from, to)
                        queueModel.moveQueueDataItems(from, to)
                        return true
                    }

                    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

                    override fun isLongPressDragEnabled(): Boolean = false

                    override fun onSelectedChanged(
                        viewHolder: RecyclerView.ViewHolder?,
                        actionState: Int,
                    ) {
                        super.onSelectedChanged(viewHolder, actionState)
                        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                            viewHolder
                                ?.itemView
                                ?.animate()
                                ?.scaleX(1.02f)
                                ?.scaleY(1.02f)
                                ?.alpha(0.85f)
                                ?.setDuration(120)
                                ?.start()
                        }
                    }

                    override fun clearView(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) {
                        super.clearView(recyclerView, viewHolder)
                        viewHolder.itemView
                            .animate()
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .alpha(1.0f)
                            .setDuration(120)
                            .start()
                    }
                }
            val helper = ItemTouchHelper(dragCallback)
            trackTouchHelper = helper
            helper.attachToRecyclerView(this)
        }

        // --- VIEWMODEL SETUP --
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.parent, ::updateParent)
        collectImmediately(playbackModel.positionDs, ::updatePosition)
        collectImmediately(playbackModel.repeatMode, ::updateRepeat)
        collectImmediately(playbackModel.isPlaying, ::updatePlaying)
        collectImmediately(playbackModel.isShuffled, ::updateShuffled)
        collectImmediately(playbackModel.pagerQueue, ::updatePager)
        collectImmediately(queueModel.queue) { refreshDisplayedTracks() }
        collectImmediately(sessionPlaylistManager.sessionSongs) {
            refreshDisplayedTracks()
            updatePlayingFromTitle()
        }
        collectImmediately(queueModel.index) {
            refreshDisplayedTracks()
            scrollToCurrentTrack()
        }
        collectImmediately(favoritesManager.favoriteUids) { uids ->
            val recycler =
                binding.playbackPager.getChildAt(0) as? RecyclerView ?: return@collectImmediately
            val songs = coverPagerAdapter.currentList
            for (i in 0 until recycler.childCount) {
                val child = recycler.getChildAt(i)
                val holder =
                    recycler.getChildViewHolder(child)
                        as? org.oxycblt.auxio.playback.ui.swiper.CoverViewHolder ?: continue
                val adapterPos = holder.bindingAdapterPosition
                val itemSong = songs.getOrNull(adapterPos) ?: playbackModel.song.value ?: continue
                holder.updateFavoriteUI(uids.contains(itemSong.uid.toString()))
            }
        }
    }

    // FIXME: Old code!! Maybe not necessary anymore?
    //    override fun onStart() {
    //        super.onStart()
    //        playbackModel.song.value?.let { requireBinding().playbackCover.bind(it) }
    //        requireBinding().root.viewTreeObserver.addOnGlobalLayoutListener(this)
    //    }

    //    override fun onStop() {
    //        super.onStop()
    //        requireBinding().root.viewTreeObserver.removeOnGlobalLayoutListener(this)
    //    }

    //    override fun onGlobalLayout() {
    //        if (binding == null || lastCoverWidth < 0) {
    //            return
    //        }
    // Hacky workaround for cover radius not being preserved in between sizing changes
    // (i.e split screen or landscape mode)
    // For some reason ConstraintLayout does several passes on 1:1 elements that causes their
    // size to radically change, so we wait until it stabilizes and then force an image
    // reload if needed. Optimistically this is a no-op from coil caching, but when the cover
    // did accidentally load the wrong image (with weird corner radius intended for bigger
    // covers) we can force it to reload.
    // If this breaks, it's fine since we also started a load as we normally did w/state
    // updates, so the cover will not break.
    //        val binding = requireBinding()
    //        val coverWidth = binding.playbackCover.width
    //        if (lastCoverWidth != coverWidth) {
    //            lastCoverWidth = coverWidth
    //        } else {
    //            playbackModel.song.value?.let { binding.playbackCover.bind(it) }
    //            lastCoverWidth = -1
    //        }
    //    }

    override fun onDestroyBinding(binding: FragmentPlaybackPanelBinding) {
        blurDisposable?.dispose()
        blurDisposable = null
        binding.playbackRepeat.clearPendingIcon()
        binding.playbackSong.isSelected = false
        binding.playbackArtist.isSelected = false
        binding.playbackAlbum?.isSelected = false
        binding.playbackToolbar.setOnMenuItemClickListener(null)
        userAwarePagerCallback?.release()
        userAwarePagerCallback = null
        trackTouchHelper?.attachToRecyclerView(null)
        trackTouchHelper = null
        binding.playbackPager.adapter = null
        binding.playbackTracklist?.adapter = null
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_search -> {
                playbackModel.openSearch()
                true
            }
            R.id.action_playback_more -> {
                playbackModel.song.value?.let {
                    listModel.openMenu(R.menu.song, it, PlaySong.ByItself)
                }
                true
            }
            R.id.action_close_playback -> {
                playbackModel.closePlayback()
                true
            }
            else -> false
        }
    }

    override fun onSeekConfirmed(positionDs: Long) {
        playbackModel.seekTo(positionDs)
    }

    private fun updateSong(song: Song?) {
        if (song == null) {
            // Nothing to do.
            return
        }

        val binding = requireBinding()
        val context = requireContext()
        L.d("Updating song display: $song")
        binding.playbackSong.text = song.name.resolve(context)
        binding.playbackArtist.text = song.artists.resolveNames(context)
        binding.playbackAlbum?.text = song.album.name.resolve(context)
        binding.playbackSeekBar?.durationDs = song.durationMs.msToDs()

        // Update waveform profile deterministically for this song
        val songSeed = song.durationMs xor song.name.hashCode().toLong()
        binding.playbackSeekBar?.setSongSeed(songSeed)

        blurDisposable?.dispose()
        blurDisposable = null
        val cover = song.cover
        if (cover != null) {
            val request =
                ImageRequest.Builder(context)
                    .data(cover)
                    .transformations(BlurTransformation.DEFAULT)
                    .target(binding.playbackBlurBackground)
                    .build()
            blurDisposable = imageLoader.enqueue(request)
        } else {
            binding.playbackBlurBackground.setImageDrawable(null)
        }

        updatePlayingFromTitle()
        refreshDisplayedTracks()
    }

    private fun updateParent(parent: MusicParent?) {
        val binding = requireBinding()
        val context = requireContext()
        binding.playbackToolbar.subtitle =
            parent?.run { name.resolve(context) } ?: context.getString(R.string.lbl_all_songs)
        updatePlayingFromTitle()
        updateSaveButtonState()
    }

    private fun updatePosition(positionDs: Long) {
        requireBinding().playbackSeekBar?.positionDs = positionDs
    }

    private fun updateRepeat(repeatMode: RepeatMode) {
        val repeatButton = requireBinding().playbackRepeat
        repeatButton.isChecked = repeatMode != RepeatMode.NONE
        repeatButton.setIconResource(repeatMode.icon)
    }

    private fun updatePlaying(isPlaying: Boolean) {
        requireBinding().playbackPlayPause.isChecked = isPlaying
        requireBinding().playbackSeekBar?.setWaveEnabled(isPlaying)
        trackAdapter.isPlaying = isPlaying
        if (!isPlaying) {
            // Pausing leaves the audio pipeline intact, so the last measured level would otherwise
            // be held and the wave and cover glow would keep pulsing over a stopped track. The
            // processors read this on their next frame, so both settle immediately.
            audioLevelProcessor.resetLevel()
        }
    }

    private fun updateShuffled(isShuffled: Boolean) {
        requireBinding().playbackShuffle.isChecked = isShuffled
    }

    private fun updatePager(queue: PagerQueue) {
        // Right now there's easily 140ms of frame skipping when going next/prev. This is primarily
        // the fault of specifically the nested bottom sheet UI setup, which is intractable to
        // optimize. If I don't do multiple remeasures/relayouts on every slightest state
        // instability
        // I will suddenly encounter insane issues where the sheet fails to measure, appears below
        // the sidebar, flies away, not changing with ui scale, etc, often only on third-party OEM
        // ROMs that randomly mangle  SDK APIs and the SystemUI chrome for no reason.
        //
        // Historically this was not an issue, as I did not animate next/prev. Now I do, and it's
        // highly noticeable. So at least for plain next/prev I have to hack around it, do not
        // execute any transition until the state has fully adjudicated and laid out the UI. It's
        // not effective for swiping but there's nothing I can do there.
        //
        // Eventually one day Claude Fable 6.7 will probably be able to figure out that you need to
        // reflect into System.FoobaCrumbo::beegieConnector(GoolaUtils.PlubBud) and call it
        // specifically with 0x189B31FA alongside disabling the AndroidX Helpo SuperCharge by
        // manually clobbering `BottomSheetM2InternalBoogieCompat::scrimbloManager` to null for it
        // to not actually randomly mangle the sheets and do it in 1 clean layout, but for now I
        // must do this to keep my sanity.
        //
        // Actual snippet here was codex, just cleaned & adapted it / cognitive ownership
        requireBinding().playbackPager.apply {
            if (!isAttachedToWindow) {
                post { updatePagerImpl(queue) }
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isHardwareAccelerated) {
                // New version using post-Q frame hooks
                viewTreeObserver.registerFrameCommitCallback {
                    post { postOnAnimation { updatePagerImpl(queue) } }
                }
                postInvalidateOnAnimation()
            } else {
                // Let current layout happen, then wait for the next to conclude
                postOnAnimation { postOnAnimation { updatePagerImpl(queue) } }
            }
        }
    }

    private fun updatePagerImpl(queue: PagerQueue) {
        // Android insanity means this may be executed after view destruction
        // but only on some devices.
        val binding = binding ?: return

        val command = playbackModel.pagerCommand.consume()
        if (command == null) {
            // This probably shouldn't happen in practice, as QueueViewModel directly
            // attaches to PlaybackStateManager and will basically always initialize
            // with a command as a result.
            //
            // If it does happen we should just make sure the UI state is aligned. Don't
            // want broken UI.
            coverPagerAdapter.update(queue.queue, null)
            binding.playbackPager.setCurrentItem(queue.index, false)
            return
        }

        if (command.update != null) {
            // queue needs to be updated.
            coverPagerAdapter.update(queue.queue, command.update)
        }

        if (command.scroll != null) {
            // we need to scroll, however the smooth scroll only really looks best
            // when we are only doing next/prev due to various factors. better to
            // just not animate on outright gotos or queue updates
            val delta = binding.playbackPager.currentItem - command.scroll
            if (delta == 0) {
                // user scroll, carry on
                return
            }
            if (command.update == null && abs(delta) == 1) {
                binding.playbackPager.smoothScrollByPageTo(command.scroll)
            } else {
                binding.playbackPager.setCurrentItem(command.scroll, false)
            }
        }
    }

    private fun navigateToCurrentSong() {
        playbackModel.song.value?.let(detailModel::showAlbum)
    }

    private fun navigateToCurrentArtist() {
        playbackModel.song.value?.let(detailModel::showArtist)
    }

    private fun navigateToCurrentAlbum() {
        playbackModel.song.value?.let { detailModel.showAlbum(it.album) }
    }

    override fun seek(direction: Direction) {
        when (direction) {
            Direction.FORWARDS -> playbackModel.stepForward()
            Direction.BACKWARDS -> playbackModel.stepBackwards()
        }
    }

    private fun openAddToPlaylistDialog(songs: List<Song>) {
        if (songs.isEmpty()) return
        try {
            val navController =
                requireActivity().findViewById<View>(R.id.explore_nav_host)?.findNavController()
                    ?: findNavController()
            navController.navigate(
                R.id.add_to_playlist_dialog,
                AddToPlaylistDialogArgs(songs.map { it.uid }.toTypedArray()).toBundle(),
            )
        } catch (e: Exception) {
            L.w(e, "Failed to navigate to AddToPlaylistDialog")
        }
    }

    private fun queueChips(
        binding: FragmentPlaybackPanelBinding
    ): List<Pair<TextView, QueueFilterMode>> =
        listOfNotNull(
            binding.chipQueueAll?.let { it to QueueFilterMode.ALL },
            binding.chipQueueRecent?.let { it to QueueFilterMode.RECENT },
            binding.chipQueuePopular?.let { it to QueueFilterMode.POPULAR },
            binding.chipQueueDiscover?.let { it to QueueFilterMode.DISCOVER },
        )

    private fun setupQueueFilterChips(binding: FragmentPlaybackPanelBinding) {
        val chips = queueChips(binding)
        for ((chip, mode) in chips) {
            chip.applyPressFeedback(PressPreset.PILL_BUTTON)
            chip.setOnClickListener {
                if (currentFilterMode != mode) {
                    currentFilterMode = mode
                    updateChipStyles(chips)
                    refreshDisplayedTracks()
                    binding.playbackTracklist?.animateTabEntrance(offsetDp = 5f, durationMs = 140L)
                }
            }
        }
        updateChipStyles(chips)
    }

    private fun updateChipStyles(chips: List<Pair<TextView, QueueFilterMode>>) {
        for ((chip, mode) in chips) {
            val selected = mode == currentFilterMode
            chip.setBackgroundResource(
                if (selected) R.drawable.bg_ytm_chip_selected else R.drawable.bg_ytm_chip_unselected
            )
            chip.setTextColor(if (selected) Color.BLACK else Color.WHITE)
        }
    }

    private fun refreshDisplayedTracks() {
        val queue = queueModel.queue.value
        val session = sessionPlaylistManager.sessionSongs.value
        val tracks =
            when (currentFilterMode) {
                QueueFilterMode.ALL -> {
                    if (queue.size <= 1 && session.size > 1) {
                        session
                    } else {
                        queue
                    }
                }
                QueueFilterMode.RECENT -> session.ifEmpty { queue }
                QueueFilterMode.POPULAR ->
                    (session + queue)
                        .distinctBy { it.uid }
                        .sortedByDescending { playbackStatsManager.getPlayCount(it) }
                QueueFilterMode.DISCOVER ->
                    (session + queue)
                        .distinctBy { it.uid }
                        .sortedBy { playbackStatsManager.getPlayCount(it) }
            }
        displayedTracks = tracks
        val currentSong = playbackModel.song.value
        trackAdapter.submitList(tracks)
        trackAdapter.currentSongUid = currentSong?.uid
        val activeIndex =
            if (currentFilterMode == QueueFilterMode.ALL && tracks === queue) {
                queueModel.index.value.takeIf { it in tracks.indices } ?: -1
            } else if (currentSong != null) {
                tracks.indexOfFirst { it.uid == currentSong.uid }
            } else {
                queueModel.index.value
            }
        trackAdapter.currentIndex = activeIndex
        updateSaveButtonState()
    }

    private fun resolveSongsToSave(): List<Song> {
        val session = sessionPlaylistManager.sessionSongs.value
        return when (currentFilterMode) {
            QueueFilterMode.RECENT -> session.ifEmpty { displayedTracks }
            QueueFilterMode.POPULAR,
            QueueFilterMode.DISCOVER -> displayedTracks
            QueueFilterMode.ALL -> {
                if (playbackModel.parent.value == null && session.isNotEmpty()) {
                    session
                } else {
                    displayedTracks
                }
            }
        }
    }

    private fun updateSaveButtonState() {
        val hasSongs = resolveSongsToSave().isNotEmpty()
        binding?.btnQueueSave?.apply {
            isEnabled = hasSongs
            alpha = if (hasSongs) 1.0f else 0.5f
        }
    }

    private fun updatePlayingFromTitle() {
        val title =
            sessionPlaylistManager.generateMixTitle(
                playbackModel.parent.value,
                playbackModel.song.value,
            )
        binding?.playbackPlayingFromTitle?.text = title
    }

    private fun scrollToCurrentTrack() {
        val activeIndex = trackAdapter.currentIndex
        if (activeIndex < 0) return
        val tracklist = binding?.playbackTracklist ?: return
        val lm = tracklist.layoutManager as? LinearLayoutManager
        if (lm != null) {
            lm.scrollToPositionWithOffset(activeIndex, 0)
        } else {
            tracklist.smoothScrollToPosition(activeIndex)
        }
    }
}
