/*
 * Copyright (c) 2021 Auxio Project
 * MainFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.fragment.app.activityViewModels
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import coil3.ImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import com.google.android.material.R as MR
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.transition.MaterialFadeThrough
import com.leinardi.android.speeddial.SpeedDialActionItem
import com.leinardi.android.speeddial.SpeedDialView
import dagger.hilt.android.AndroidEntryPoint
import java.lang.reflect.Method
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import org.oxycblt.auxio.databinding.FragmentMainBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.Show
import org.oxycblt.auxio.download.DownloadViewModel
import org.oxycblt.auxio.home.HomeViewModel
import org.oxycblt.auxio.home.Outer
import org.oxycblt.auxio.image.coil.BlurTransformation
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.OpenPanel
import org.oxycblt.auxio.playback.PlaybackBottomSheetBehavior
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.queue.QueueBottomSheetBehavior
import org.oxycblt.auxio.ui.DialogAwareNavigationListener
import org.oxycblt.auxio.ui.Effect
import org.oxycblt.auxio.ui.PressPreset
import org.oxycblt.auxio.ui.Spatial
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.ui.WallpaperHelper
import org.oxycblt.auxio.ui.applyPressFeedback
import org.oxycblt.auxio.ui.areSystemAnimationsEnabled
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.coordinatorLayoutBehavior
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getDimen
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.lazyReflectedMethod
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.scale
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.auxio.util.unlikelyToBeNull
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A wrapper around the home fragment that shows the playback fragment and high-level navigation.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class MainFragment :
    ViewBindingFragment<FragmentMainBinding>(),
    ViewTreeObserver.OnPreDrawListener,
    SpeedDialView.OnActionSelectedListener,
    UISettings.Listener {
    private val musicModel: MusicViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val downloadModel: DownloadViewModel by activityViewModels()
    private var sheetBackCallback: SheetBackPressedCallback? = null
    private var detailBackCallback: DetailBackPressedCallback? = null
    private var selectionBackCallback: SelectionBackPressedCallback? = null
    private var speedDialBackCallback: SpeedDialBackPressedCallback? = null
    private var navTabBackCallback: NavTabBackPressedCallback? = null
    private var navigationListener: DialogAwareNavigationListener? = null
    private var lastInsets: WindowInsets? = null
    private var elevationNormal = 0f
    private var normalCornerSize = 0f
    private var maxScaleXDistance = 0f
    private var sheetRising: Boolean? = null
    private var isAtHome = true
    private var lastTabletCornerRadius = -1f
    private var lastCornerSize = -1f
    private var lastTranslationZ = Float.NaN
    private var lastScrimAlpha = -1f
    private var lastSheetBgAlpha = -1
    private var lastPlaybackDraggable: Boolean? = null
    private var lastRenderedNavTab: Int? = null
    private var navBarVisibilityAlpha = 1f
    private var navBarVisibilityAnimator: ValueAnimator? = null
    private var mainBlurDisposable: Disposable? = null
    private val navTabSprings = mutableListOf<SpringAnimation>()
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var imageLoader: ImageLoader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentMainBinding.inflate(inflater)

    @SuppressLint("PrivateResource")
    override fun onBindingCreated(binding: FragmentMainBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        uiSettings.registerListener(this)
        applyCustomWallpaper(binding)

        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        playbackSheetBehavior.uiSettings = uiSettings
        playbackSheetBehavior.makeBackgroundDrawable(requireContext())
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
        queueSheetBehavior?.uiSettings = uiSettings

        playbackSheetBehavior.addBottomSheetCallback(
            object : BackportBottomSheetBehavior.BottomSheetCallback() {
                override fun onStateChanged(bottomSheet: View, newState: Int) {
                    sheetBackCallback?.invalidateEnabled()
                    if (newState == BackportBottomSheetBehavior.STATE_COLLAPSED) {
                        binding.exploreNavHost.isInvisible = false
                        binding.playbackSheet.background?.mutate()?.alpha = 0
                        lastSheetBgAlpha = 0
                        if (playbackModel.song.value != null) {
                            binding.playbackBarFragment.alpha = 1f
                            binding.playbackBarFragment.isInvisible = false
                        }
                    } else if (newState == BackportBottomSheetBehavior.STATE_HIDDEN) {
                        binding.exploreNavHost.isInvisible = false
                        binding.playbackSheet.background?.mutate()?.alpha = 0
                        lastSheetBgAlpha = 0
                    }
                    binding.playbackSheet.invalidate()
                }

                override fun onSlide(bottomSheet: View, slideOffset: Float) {
                    sheetBackCallback?.invalidateEnabled()
                    binding.playbackSheet.invalidate()
                }
            }
        )
        queueSheetBehavior?.addBottomSheetCallback(
            object : BackportBottomSheetBehavior.BottomSheetCallback() {
                override fun onStateChanged(bottomSheet: View, newState: Int) {
                    sheetBackCallback?.invalidateEnabled()
                }

                override fun onSlide(bottomSheet: View, slideOffset: Float) {
                    sheetBackCallback?.invalidateEnabled()
                }
            }
        )

        elevationNormal = binding.context.getDimen(MR.dimen.m3_sys_elevation_level1)

        // Currently all back press callbacks are handled in MainFragment, as it's not guaranteed
        // that instantiating these callbacks in their respective fragments would result in the
        // correct order.
        sheetBackCallback =
            SheetBackPressedCallback(
                playbackSheetBehavior = playbackSheetBehavior,
                queueSheetBehavior = queueSheetBehavior,
            )
        val detailBackCallback =
            DetailBackPressedCallback(detailModel).also { detailBackCallback = it }
        val selectionBackCallback =
            SelectionBackPressedCallback(listModel).also { selectionBackCallback = it }
        speedDialBackCallback = SpeedDialBackPressedCallback()
        navTabBackCallback = NavTabBackPressedCallback()

        navigationListener = DialogAwareNavigationListener(::onExploreNavigate)

        // --- UI SETUP ---
        val context = requireActivity()

        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            lastInsets = insets
            val systemBars = insets.systemBarInsetsCompat
            val bottomMargin = requireContext().getDimenPixels(R.dimen.bottom_nav_bar_margin_bottom)
            binding.homeBottomBar.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                this.bottomMargin = bottomMargin + systemBars.bottom
            }
            insets
        }

        // Send meaningful accessibility events for bottom sheets
        ViewCompat.setAccessibilityPaneTitle(
            binding.playbackSheet,
            context.getString(R.string.lbl_playback),
        )
        ViewCompat.setAccessibilityPaneTitle(
            binding.queueSheet,
            context.getString(R.string.lbl_queue),
        )

        if (queueSheetBehavior != null) {
            // In portrait mode, set up click listeners on the stacked sheets.
            L.d("Configuring stacked bottom sheets")
            unlikelyToBeNull(binding.queueHandleWrapper).setOnClickListener {
                playbackModel.openQueue()
            }
        } else {
            // Dual-pane mode, manually style the static queue sheet.
            L.d("Configuring dual-pane bottom sheet")
            binding.queueSheet.apply {
                // Emulate the elevated bottom sheet style.
                background =
                    MaterialShapeDrawable.createWithElevationOverlay(context).apply {
                        shapeAppearanceModel =
                            ShapeAppearanceModel.builder(
                                    context,
                                    MR.style.ShapeAppearance_Material3_Corner_ExtraLarge,
                                    MR.style.ShapeAppearanceOverlay_Material3_Corner_Top,
                                )
                                .build()
                        fillColor = context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
                    }
            }
        }

        normalCornerSize = playbackSheetBehavior.sheetBackgroundDrawable.topLeftCornerResolvedSize
        maxScaleXDistance =
            context.getDimen(MR.dimen.m3_back_progress_bottom_container_max_scale_x_distance)

        binding.playbackSheet.elevation = 0f

        binding.mainScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.sheetScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.homeShuffleFab.setOnClickListener { playbackModel.shuffleAll() }
        binding.homeNewPlaylistFab.apply {
            inflate(R.menu.new_playlist_actions)
            setOnActionSelectedListener(this@MainFragment)
            setChangeListener(::updateSpeedDial)
        }

        forceHideAllFabs()
        updateSpeedDial(false)
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )

        // --- VIEWMODEL SETUP ---
        // This has to be done here instead of the playback panel to make sure that it's prioritized
        // by StateFlow over any detail fragment.
        // FIXME: This is a consequence of sharing events across several consumers. There has to be
        //  a better way of doing this.
        collect(detailModel.toShow.flow, ::handleShow)
        collectImmediately(detailModel.editedPlaylist, detailBackCallback::invalidateEnabled)
        collectImmediately(homeModel.showOuter.flow, ::handleShowOuter)
        collectImmediately(homeModel.currentTabType, ::updateCurrentTab)
        collectImmediately(
            homeModel.songList,
            homeModel.isFastScrolling,
            homeModel.isFabScrollHidden,
            ::updateFab,
        )
        collectImmediately(musicModel.indexingState, ::updateIndexerState)
        collectImmediately(listModel.selected, selectionBackCallback::invalidateEnabled)
        collectImmediately(playbackModel.song, ::updateSong)
        collect(playbackModel.playbackError.flow, ::handlePlaybackError)
        collectImmediately(downloadModel.playerState) { syncLocalSheetForDestination() }
        collectImmediately(playbackModel.openPanel.flow, ::handlePanel)

        binding.homeBottomBar.apply {
            navItemHome.apply {
                applyPressFeedback(PressPreset.NAV_TAB)
                setOnClickListener { onNavTabClicked(HomeViewModel.NAV_TAB_HOME) }
            }
            navItemSongs.apply {
                applyPressFeedback(PressPreset.NAV_TAB)
                setOnClickListener { onNavTabClicked(HomeViewModel.NAV_TAB_SONGS) }
            }
            navItemAlbums.apply {
                applyPressFeedback(PressPreset.NAV_TAB)
                setOnClickListener { onNavTabClicked(HomeViewModel.NAV_TAB_ALBUMS) }
            }
            navItemArtists.apply {
                applyPressFeedback(PressPreset.NAV_TAB)
                setOnClickListener { onNavTabClicked(HomeViewModel.NAV_TAB_ARTISTS) }
            }
            navItemPlaylists.apply {
                applyPressFeedback(PressPreset.NAV_TAB)
                setOnClickListener { onNavTabClicked(HomeViewModel.NAV_TAB_PLAYLISTS) }
            }
        }

        collectImmediately(homeModel.currentNavTab) { tab ->
            updateBottomBarUI(tab)
            navTabBackCallback?.invalidateEnabled()
        }
        collectImmediately(homeModel.tabTypes) { tabs ->
            binding.homeBottomBar.apply {
                navItemSongs.isVisible = org.oxycblt.auxio.music.MusicType.SONGS in tabs
                navItemAlbums.isVisible = org.oxycblt.auxio.music.MusicType.ALBUMS in tabs
                navItemArtists.isVisible = org.oxycblt.auxio.music.MusicType.ARTISTS in tabs
                navItemPlaylists.isVisible = org.oxycblt.auxio.music.MusicType.PLAYLISTS in tabs
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val binding = requireBinding()
        isAtHome =
            try {
                binding.exploreNavHost.findNavController().currentDestination?.id ==
                    R.id.home_fragment
            } catch (_: Exception) {
                true
            }
        // Once we add the destination change callback, we will receive another initialization call,
        // so handle that by resetting the flag.
        requireNotNull(navigationListener) { "NavigationListener was not available" }
            .attach(binding.exploreNavHost.findNavController())
        // Listener could still reasonably fire even if we clear the binding, attach/detach
        // our pre-draw listener our listener in onStart/onStop respectively.
        binding.playbackSheet.viewTreeObserver.addOnPreDrawListener(this@MainFragment)
    }

    override fun onResume() {
        super.onResume()
        // Override the back pressed listener so we can map back navigation to collapsing
        // navigation, navigation out of detail views, etc. We have to do this here in
        // onResume or otherwise the FragmentManager will have precedence. Remove any prior
        // registration first so repeated onResume calls never create duplicates.
        val navTabCb = requireNotNull(navTabBackCallback).also { it.remove() }
        val speedDialCb = requireNotNull(speedDialBackCallback).also { it.remove() }
        val selectionCb = requireNotNull(selectionBackCallback).also { it.remove() }
        val detailCb = requireNotNull(detailBackCallback).also { it.remove() }
        val sheetCb = requireNotNull(sheetBackCallback).also { it.remove() }
        requireActivity().onBackPressedDispatcher.apply {
            addCallback(viewLifecycleOwner, navTabCb)
            addCallback(viewLifecycleOwner, speedDialCb)
            addCallback(viewLifecycleOwner, selectionCb)
            addCallback(viewLifecycleOwner, detailCb)
            addCallback(viewLifecycleOwner, sheetCb)
        }
        navTabBackCallback?.invalidateEnabled()
        sheetBackCallback?.invalidateEnabled()
    }

    override fun onStop() {
        super.onStop()
        val binding = requireBinding()
        requireNotNull(navigationListener) { "NavigationListener was not available" }
            .release(binding.exploreNavHost.findNavController())
        binding.playbackSheet.viewTreeObserver.removeOnPreDrawListener(this)
    }

    override fun onDestroyBinding(binding: FragmentMainBinding) {
        super.onDestroyBinding(binding)
        uiSettings.unregisterListener(this)
        speedDialBackCallback?.remove()
        sheetBackCallback?.remove()
        detailBackCallback?.remove()
        selectionBackCallback?.remove()
        navTabBackCallback?.remove()
        speedDialBackCallback = null
        sheetBackCallback = null
        detailBackCallback = null
        selectionBackCallback = null
        navTabBackCallback = null
        navigationListener = null
        lastTabletCornerRadius = -1f
        lastCornerSize = -1f
        lastTranslationZ = Float.NaN
        lastScrimAlpha = -1f
        lastSheetBgAlpha = -1
        lastPlaybackDraggable = null
        lastRenderedNavTab = null
        navBarVisibilityAlpha = 1f
        navBarVisibilityAnimator?.cancel()
        navBarVisibilityAnimator = null
        mainBlurDisposable?.dispose()
        mainBlurDisposable = null
        navTabSprings.forEach { it.cancel() }
        navTabSprings.clear()
        binding.homeBottomBar.root.animate().cancel()
        binding.homeNewPlaylistFab.setChangeListener(null)
        binding.homeNewPlaylistFab.setOnActionSelectedListener(null)
    }

    override fun onPreDraw(): Boolean {
        // This is where I shove literally all the UI logic that won't behave any callback
        // or "normal" method I've tried. Surely running this on every frame will actually cause
        // it to work properly!

        // We overload CoordinatorLayout far too much to rely on any of it's typical
        // listener functionality. Just update all transitions before every draw. Should
        // probably be cheap enough.
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
        val isAtHome = this.isAtHome
        playbackSheetBehavior.showWithNavBar = isAtHome

        val rawOffset = playbackSheetBehavior.calculateSlideOffset()
        val playbackRatio =
            if (playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED) {
                0f
            } else {
                max(rawOffset, 0f)
            }
        // If there is no active song, the mini bar must be hidden regardless of sheet state.
        val playbackBarAlphaMultiplier = if (playbackModel.song.value != null) 1f else 0f
        // Stupid hack to prevent you from sliding the sheet up without closing the speed
        // dial. Filtering out ACTION_MOVE events will cause back gestures to close the
        // speed dial, which is super finicky behavior.
        val rising = playbackRatio > 0f
        if (rising != sheetRising) {
            sheetRising = rising
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }

        val playbackOutRatio = 1 - min(playbackRatio * 2, 1f)
        val playbackInRatio = max(playbackRatio - 0.5f, 0f) * 2

        val playbackMaxXScaleDelta = maxScaleXDistance / binding.playbackSheet.width
        val playbackEdgeRatio = max(playbackRatio - 0.9f, 0f) / 0.1f
        val playbackBackRatio =
            max(1 - ((1 - binding.playbackSheet.scaleX) / playbackMaxXScaleDelta), 0f)
        val playbackLastStretchRatio = min(playbackEdgeRatio * playbackBackRatio, 1f)
        if (lastScrimAlpha != playbackLastStretchRatio) {
            lastScrimAlpha = playbackLastStretchRatio
            binding.mainSheetScrim.alpha = playbackLastStretchRatio
        }

        val targetCornerSize = normalCornerSize * (1 - playbackLastStretchRatio)
        if (lastCornerSize != targetCornerSize) {
            lastCornerSize = targetCornerSize
            playbackSheetBehavior.sheetBackgroundDrawable.setCornerSize(targetCornerSize)
        }
        val targetSheetBgAlpha = ((playbackRatio / 0.15f).coerceIn(0f, 1f) * 255f).toInt()
        if (lastSheetBgAlpha != targetSheetBgAlpha) {
            lastSheetBgAlpha = targetSheetBgAlpha
            binding.playbackSheet.background?.mutate()?.alpha = targetSheetBgAlpha
        }
        val hideExplore =
            playbackLastStretchRatio >= 0.999f &&
                playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED
        if (binding.exploreNavHost.isInvisible != hideExplore) {
            binding.exploreNavHost.isInvisible = hideExplore
        }
        val targetTranslationZ = (1 - playbackLastStretchRatio) * elevationNormal
        if (lastTranslationZ != targetTranslationZ) {
            lastTranslationZ = targetTranslationZ
            binding.playbackSheet.translationZ = targetTranslationZ
        }

        if (queueSheetBehavior != null) {
            val queueRatio = max(queueSheetBehavior.calculateSlideOffset(), 0f)
            val queueInRatio = max(queueRatio - 0.5f, 0f) * 2

            val queueMaxXScaleDelta = maxScaleXDistance / binding.queueSheet.width
            val queueBackRatio =
                max(1 - ((1 - binding.queueSheet.scaleX) / queueMaxXScaleDelta), 0f)

            val queueEdgeRatio = max(queueRatio - 0.9f, 0f) / 0.1f

            val queueBarEdgeRatio = max(queueEdgeRatio - 0.5f, 0f) * 2
            val queueBarBackRatio = max(queueBackRatio - 0.5f, 0f) * 2
            val queueBarRatio = min(queueBarEdgeRatio * queueBarBackRatio, 1f)

            val queuePanelEdgeRatio = min(queueEdgeRatio * 2, 1f)
            val queuePanelBackRatio = min(queueBackRatio * 2, 1f)
            val queuePanelRatio = 1 - min(queuePanelEdgeRatio * queuePanelBackRatio, 1f)

            binding.playbackBarFragment.alpha =
                max(playbackOutRatio, queueBarRatio) * playbackBarAlphaMultiplier
            binding.playbackPanelFragment.alpha = min(playbackInRatio, queuePanelRatio)
            binding.queueFragment.alpha = queueInRatio

            if (playbackModel.song.value != null) {
                // Queue sheet defaults to STATE_HIDDEN (skipCollapsed = true). Allow dragging
                // the playback sheet whenever the queue sheet is not expanded.
                val canDragPlayback =
                    queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_HIDDEN ||
                        queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED
                if (lastPlaybackDraggable != canDragPlayback) {
                    lastPlaybackDraggable = canDragPlayback
                    playbackSheetBehavior.isDraggable = canDragPlayback
                }
            }
        } else {
            // No queue sheet, fade normally based on the playback sheet
            binding.playbackBarFragment.alpha = playbackOutRatio * playbackBarAlphaMultiplier
            binding.playbackPanelFragment.alpha = playbackInRatio
            val topRightCornerSize = normalCornerSize * (1 - playbackLastStretchRatio)
            if (topRightCornerSize != lastTabletCornerRadius) {
                lastTabletCornerRadius = topRightCornerSize
                (binding.queueSheet.background as MaterialShapeDrawable).shapeAppearanceModel =
                    ShapeAppearanceModel.builder()
                        .setTopLeftCornerSize(normalCornerSize)
                        .setTopRightCornerSize(topRightCornerSize)
                        .build()
            }
        }
        // Fade out the playback bar and bottom bar as the panel expands.
        binding.playbackBarFragment.apply {
            // Prevent interactions when the playback bar fully fades out.
            val hideBar = alpha == 0f
            if (isInvisible != hideBar) {
                isInvisible = hideBar
            }
        }
        val barRoot = binding.homeBottomBar.root
        val effectiveBarAlpha = playbackOutRatio * navBarVisibilityAlpha
        if (!isAtHome && navBarVisibilityAlpha <= 0.001f) {
            if (barRoot.isVisible) {
                barRoot.isVisible = false
            }
        } else {
            if (!barRoot.isVisible) {
                barRoot.isVisible = true
            }
            if (barRoot.alpha != effectiveBarAlpha) {
                barRoot.alpha = effectiveBarAlpha
            }
            val hideNavBar = effectiveBarAlpha <= 0.001f
            if (barRoot.isInvisible != hideNavBar) {
                barRoot.isInvisible = hideNavBar
            }
        }

        // Prevent interactions when the playback panel fully fades out.
        binding.playbackPanelFragment.isInvisible = binding.playbackPanelFragment.alpha == 0f

        binding.queueSheet.apply {
            // Queue sheet (not queue content) should fade out with the playback panel.
            alpha = playbackInRatio
            // Prevent interactions when the queue sheet fully fades out.
            binding.queueSheet.isInvisible = alpha == 0f
        }

        // Prevent interactions when the queue content fully fades out.
        binding.queueFragment.isInvisible = binding.queueFragment.alpha == 0f

        if (playbackModel.song.value == null) {
            // Sometimes lingering drags can un-hide the playback sheet even when we intend to
            // hide it, make sure we keep it hidden.
            tryHideAllSheets()
        }

        // Since the navigation listener is also reliant on the bottom sheets, we must also update
        // it every frame.
        requireNotNull(sheetBackCallback) { "SheetBackPressedCallback was not available" }
            .invalidateEnabled()

        // Stop the FrameLayout containing the fabs from eating touch events elsewhere
        binding.mainFabContainer.isVisible =
            binding.homeNewPlaylistFab.mainFab.isVisible || binding.homeShuffleFab.isVisible

        return true
    }

    override fun onActionSelected(actionItem: SpeedDialActionItem): Boolean {
        when (actionItem.id) {
            R.id.action_new_playlist -> {
                L.d("Creating playlist")
                musicModel.createPlaylist()
            }
            R.id.action_import_playlist -> {
                L.d("Importing playlist")
                musicModel.importPlaylist()
            }
            else -> {}
        }
        // Returning false to close the speed dial results in no animation, manually close instead.
        // Adapted from Material Files: https://github.com/zhanghai/MaterialFiles
        requireBinding().homeNewPlaylistFab.close()
        return true
    }

    private fun onExploreNavigate() {
        val binding = requireBinding()
        listModel.dropSelection()
        val isAtHome =
            binding.exploreNavHost.findNavController().currentDestination?.id == R.id.home_fragment
        this.isAtHome = isAtHome
        animateBottomBarVisibility(binding.homeBottomBar.root, isAtHome)
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        playbackSheetBehavior.showWithNavBar = isAtHome

        syncLocalSheetVisibility(binding)

        binding.playbackSheet.requestLayout()
        binding.playbackSheet.invalidate()
        binding.exploreNavHost.requestApplyInsets()

        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )
        navTabBackCallback?.invalidateEnabled()
    }

    private fun onNavTabClicked(tabId: Int) {
        val binding = requireBinding()
        val navController = binding.exploreNavHost.findNavController()
        if (navController.currentDestination?.id != R.id.home_fragment) {
            navController.popBackStack(R.id.home_fragment, false)
        }
        homeModel.selectNavTab(tabId)
        navTabBackCallback?.invalidateEnabled()
    }

    private fun animateBottomBarVisibility(barRoot: View, visible: Boolean) {
        navBarVisibilityAnimator?.cancel()
        navBarVisibilityAnimator = null
        barRoot.animate().cancel()
        val targetAlpha = if (visible) 1f else 0f
        if (!areSystemAnimationsEnabled(barRoot.context)) {
            navBarVisibilityAlpha = targetAlpha
            barRoot.translationY = 0f
            barRoot.isVisible = visible
            return
        }
        val slideOffsetPx = 14f * barRoot.resources.displayMetrics.density
        val startAlpha = navBarVisibilityAlpha
        if (visible) {
            barRoot.isVisible = true
        }
        if (startAlpha == targetAlpha) {
            barRoot.translationY = 0f
            if (!visible) {
                barRoot.isVisible = false
            }
            return
        }
        navBarVisibilityAnimator =
            ValueAnimator.ofFloat(startAlpha, targetAlpha).apply {
                duration = if (visible) 180L else 140L
                addUpdateListener { anim ->
                    val fraction = anim.animatedValue as Float
                    navBarVisibilityAlpha = fraction
                    barRoot.translationY = slideOffsetPx * (1f - fraction)
                    if (!visible && fraction <= 0.001f && !this@MainFragment.isAtHome) {
                        barRoot.isVisible = false
                        barRoot.translationY = 0f
                    }
                    barRoot.invalidate()
                }
                start()
            }
    }

    private fun updateBottomBarUI(selectedTab: Int) {
        val bar = requireBinding().homeBottomBar
        val context = requireContext()
        val primaryColor =
            context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val inactiveColor = context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor
        val activeIndicatorColor = ColorUtils.setAlphaComponent(primaryColor, 46)
        val pillCornerRadius = context.getDimen(R.dimen.m3_shape_corners_full)
        val activeIconLiftPx = -1.5f * context.resources.displayMetrics.density

        val shouldAnimate =
            lastRenderedNavTab != null &&
                lastRenderedNavTab != selectedTab &&
                areSystemAnimationsEnabled(context)
        lastRenderedNavTab = selectedTab

        navTabSprings.forEach { it.cancel() }
        navTabSprings.clear()

        val activeTypeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        val inactiveTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        fun ensureIndicatorDrawable(indicator: View) {
            val existing = indicator.background as? GradientDrawable
            if (existing != null) {
                existing.cornerRadius = pillCornerRadius
                existing.setColor(activeIndicatorColor)
            } else {
                indicator.background =
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = pillCornerRadius
                        setColor(activeIndicatorColor)
                    }
            }
        }

        fun updateItem(
            indicator: View,
            icon: ImageView,
            label: TextView,
            isSelected: Boolean,
        ) {
            ensureIndicatorDrawable(indicator)
            val tint = if (isSelected) primaryColor else inactiveColor
            icon.isVisible = true
            icon.alpha = 1f
            icon.imageTintList = ColorStateList.valueOf(tint)
            label.setTextColor(tint)
            label.typeface = if (isSelected) activeTypeface else inactiveTypeface

            if (shouldAnimate) {
                if (isSelected) {
                    if (indicator.alpha < 0.1f || indicator.isInvisible) {
                        indicator.scaleX = 0.55f
                        indicator.isInvisible = false
                    }
                    navTabSprings += Spatial.FAST.scaleX(indicator, 1.0f)
                    navTabSprings += Effect.FAST.alpha(indicator, 1.0f)
                    navTabSprings += Spatial.FAST.scale(icon, 1.08f)
                    navTabSprings += Spatial.FAST.translateY(icon, activeIconLiftPx)
                } else {
                    navTabSprings += Spatial.FAST.scaleX(indicator, 0.72f)
                    navTabSprings += Effect.FAST.alpha(indicator, 0.0f)
                    navTabSprings += Spatial.FAST.scale(icon, 1.0f)
                    navTabSprings += Spatial.FAST.translateY(icon, 0f)
                }
            } else {
                indicator.scaleX = if (isSelected) 1.0f else 0.72f
                indicator.alpha = if (isSelected) 1.0f else 0.0f
                indicator.isInvisible = !isSelected
                icon.scale = if (isSelected) 1.08f else 1.0f
                icon.translationY = if (isSelected) activeIconLiftPx else 0f
            }
        }

        updateItem(
            bar.navIndicatorHome,
            bar.navIconHome,
            bar.navLabelHome,
            selectedTab == HomeViewModel.NAV_TAB_HOME,
        )
        updateItem(
            bar.navIndicatorSongs,
            bar.navIconSongs,
            bar.navLabelSongs,
            selectedTab == HomeViewModel.NAV_TAB_SONGS,
        )
        updateItem(
            bar.navIndicatorAlbums,
            bar.navIconAlbums,
            bar.navLabelAlbums,
            selectedTab == HomeViewModel.NAV_TAB_ALBUMS,
        )
        updateItem(
            bar.navIndicatorArtists,
            bar.navIconArtists,
            bar.navLabelArtists,
            selectedTab == HomeViewModel.NAV_TAB_ARTISTS,
        )
        updateItem(
            bar.navIndicatorPlaylists,
            bar.navIconPlaylists,
            bar.navLabelPlaylists,
            selectedTab == HomeViewModel.NAV_TAB_PLAYLISTS,
        )
    }

    private fun updateCurrentTab(tabType: MusicType) {
        val binding = requireBinding()
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            tabType,
        )
    }

    private fun updateIndexerState(state: IndexingState?) {
        if (state is IndexingState.Completed && state.error == null) {
            L.d("Received ok response")
            val binding = requireBinding()
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }
    }

    private fun updateFab(songs: List<Song>, isFastScrolling: Boolean, isFabScrollHidden: Boolean) {
        val binding = requireBinding()
        updateFabVisibility(
            binding,
            songs,
            isFastScrolling,
            homeModel.currentTabType.value,
            isFabScrollHidden,
        )
    }

    private fun updateFabVisibility(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
        tabType: MusicType,
        isFabScrollHidden: Boolean = homeModel.isFabScrollHidden.value,
    ) {
        // If there are no songs, it's likely that the library has not been loaded, so
        // displaying the shuffle FAB makes no sense. We also don't want the fast scroll
        // popup to overlap with the FAB, so we hide the FAB when fast scrolling too.
        if (shouldHideAllFabs(binding, songs, isFastScrolling, isFabScrollHidden)) {
            L.d(
                "Hiding fab: [empty: ${songs.isEmpty()} scrolling: $isFastScrolling scrollHidden: $isFabScrollHidden]"
            )
            forceHideAllFabs()
        } else {
            if (tabType != MusicType.PLAYLISTS) {
                if (binding.homeShuffleFab.isOrWillBeShown) {
                    return
                }

                if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                    L.d("Animating transition")
                    binding.homeNewPlaylistFab.hide(
                        object : FloatingActionButton.OnVisibilityChangedListener() {
                            override fun onHidden(fab: FloatingActionButton) {
                                super.onHidden(fab)
                                val currentBinding = this@MainFragment.binding ?: return
                                if (currentBinding !== binding) return
                                if (
                                    shouldHideAllFabs(
                                        currentBinding,
                                        homeModel.songList.value,
                                        homeModel.isFastScrolling.value,
                                    )
                                ) {
                                    return
                                }
                                currentBinding.homeShuffleFab.show()
                            }
                        }
                    )
                } else {
                    L.d("Showing immediately")
                    binding.homeShuffleFab.show()
                }
            } else {
                L.d("Showing playlist button")
                if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                    return
                }

                if (binding.homeShuffleFab.isOrWillBeShown) {
                    L.d("Animating transition")
                    binding.homeShuffleFab.hide(
                        object : FloatingActionButton.OnVisibilityChangedListener() {
                            override fun onHidden(fab: FloatingActionButton) {
                                super.onHidden(fab)
                                val currentBinding = this@MainFragment.binding ?: return
                                if (currentBinding !== binding) return
                                if (
                                    shouldHideAllFabs(
                                        currentBinding,
                                        homeModel.songList.value,
                                        homeModel.isFastScrolling.value,
                                    )
                                ) {
                                    return
                                }
                                currentBinding.homeNewPlaylistFab.show()
                            }
                        }
                    )
                } else {
                    L.d("Showing immediately")
                    binding.homeNewPlaylistFab.show()
                }
            }
        }
    }

    private fun shouldHideAllFabs(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
        isFabScrollHidden: Boolean = homeModel.isFabScrollHidden.value,
    ) =
        binding.exploreNavHost.findNavController().currentDestination?.id != R.id.home_fragment ||
            sheetRising == true ||
            songs.isEmpty() ||
            isFastScrolling ||
            isFabScrollHidden

    private fun forceHideAllFabs() {
        val binding = requireBinding()
        if (binding.homeShuffleFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeShuffleFab, null, false)
        }
        if (binding.homeNewPlaylistFab.isOpen) {
            binding.homeNewPlaylistFab.close()
        }
        if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeNewPlaylistFab.mainFab, null, false)
        }
    }

    private fun updateSpeedDial(open: Boolean) {
        requireNotNull(speedDialBackCallback) { "SpeedDialBackPressedCallback was not available" }
            .invalidateEnabled(open)
        val binding = requireBinding()
        binding.mainScrim.isInvisible = !open
        binding.sheetScrim.isInvisible = !open
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongAlbumDetails,
            is Show.ArtistDetails,
            is Show.AlbumDetails -> playbackModel.openMain()
            is Show.SongDetails,
            is Show.SongArtistDecision,
            is Show.AlbumArtistDecision,
            is Show.GenreDetails,
            is Show.PlaylistDetails,
            null -> {}
        }
    }

    private fun handleShowOuter(outer: Outer?) {
        val directions =
            when (outer) {
                is Outer.Settings -> MainFragmentDirections.preferences()
                is Outer.About -> MainFragmentDirections.about()
                null -> return
            }
        findNavController().navigateSafe(directions)
        homeModel.showOuter.consume()
    }

    private fun handlePlaybackError(message: String?) {
        if (message.isNullOrBlank()) return
        playbackModel.playbackError.consume()
        context?.showToast(message)
    }

    private fun updateSong(song: Song?) {
        val binding = requireBinding()
        val blurBg = binding.mainBlurBackground
        val blurScrim = binding.mainBlurScrim
        mainBlurDisposable?.dispose()
        mainBlurDisposable = null

        if (WallpaperHelper.hasActiveWallpaper(uiSettings)) {
            if (song != null) {
                tryShowSheets()
            } else {
                tryHideAllSheets()
            }
            return
        }

        if (song != null) {
            tryShowSheets()
            val cover = song.cover
            if (cover != null) {
                val request =
                    ImageRequest.Builder(requireContext())
                        .data(cover)
                        .transformations(BlurTransformation.DEFAULT)
                        .target(blurBg)
                        .build()
                mainBlurDisposable = imageLoader.enqueue(request)
                blurBg.animate().cancel()
                blurScrim.animate().cancel()
                blurBg.animate().alpha(1f).setDuration(360).start()
                blurScrim.animate().alpha(1f).setDuration(360).start()
            } else {
                blurBg.animate().cancel()
                blurScrim.animate().cancel()
                blurBg
                    .animate()
                    .alpha(0f)
                    .setDuration(260)
                    .withEndAction {
                        if (playbackModel.song.value?.cover == null) {
                            blurBg.setImageDrawable(null)
                        }
                    }
                    .start()
                blurScrim.animate().alpha(0f).setDuration(260).start()
            }
        } else {
            tryHideAllSheets()
            blurBg.animate().cancel()
            blurScrim.animate().cancel()
            blurBg
                .animate()
                .alpha(0f)
                .setDuration(260)
                .withEndAction {
                    if (playbackModel.song.value == null) {
                        blurBg.setImageDrawable(null)
                    }
                }
                .start()
            blurScrim.animate().alpha(0f).setDuration(260).start()
        }
    }

    private fun handlePanel(panel: OpenPanel?) {
        if (panel == null) return
        L.d("Trying to update panel to $panel")
        when (panel) {
            OpenPanel.MAIN -> tryClosePlaybackPanel()
            OpenPanel.PLAYBACK -> tryOpenPlaybackPanel()
            OpenPanel.QUEUE -> tryOpenQueuePanel()
            OpenPanel.SEARCH -> tryOpenSearch()
        }
        playbackModel.openPanel.consume()
    }

    private fun tryOpenSearch() {
        tryClosePlaybackPanel()
        val binding = requireBinding()
        val navController = binding.exploreNavHost.findNavController()
        if (navController.currentDestination?.id != R.id.search_fragment) {
            navController.navigateSafe(org.oxycblt.auxio.home.HomeFragmentDirections.search())
        }
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        playbackSheetBehavior.showWithNavBar = false
        if (shouldHideLocalSheetsForOnline(binding)) {
            tryHideAllSheets()
        } else if (playbackModel.song.value != null) {
            tryShowSheets()
            if (playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED) {
                binding.playbackBarFragment.alpha = 1f
                binding.playbackBarFragment.isInvisible = false
            }
        }
        binding.playbackSheet.requestLayout()
        binding.playbackSheet.invalidate()
    }

    private fun tryOpenPlaybackPanel() {
        if (playbackModel.song.value == null) {
            return
        }
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior

        if (
            playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED ||
                playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_HIDDEN
        ) {
            // Playback sheet is collapsed or still unhiding; enable dragging and expand cleanly.
            L.d("Expanding playback sheet")
            lastPlaybackDraggable = true
            playbackSheetBehavior.isDraggable = true
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
            return
        }

        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED
        ) {
            // Queue sheet and playback sheet is expanded, close the queue sheet so the
            // playback panel can shown.
            L.d("Hiding queue sheet")
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_HIDDEN
        }
    }

    private fun tryClosePlaybackPanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (
            playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED &&
                playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN
        ) {
            // Playback sheet (and possibly queue) needs to be collapsed.
            L.d("Collapsing playback and queue sheets")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
            queueSheetBehavior?.state = BackportBottomSheetBehavior.STATE_HIDDEN
            sheetBackCallback?.invalidateEnabled()
        }
    }

    private fun tryOpenQueuePanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                (queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED ||
                    queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_HIDDEN)
        ) {
            // Playback sheet is expanded and queue sheet is collapsed/hidden, we can expand it.
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun shouldHideLocalSheetsForOnline(binding: FragmentMainBinding): Boolean {
        val isDownloadDest =
            try {
                binding.exploreNavHost.findNavController().currentDestination?.id ==
                    R.id.download_fragment
            } catch (_: Exception) {
                false
            }
        return isDownloadDest && downloadModel.playerState.value.song != null
    }

    private fun syncLocalSheetForDestination() {
        val binding = binding ?: return
        if (shouldHideLocalSheetsForOnline(binding)) {
            tryHideAllSheets()
        } else if (playbackModel.song.value != null) {
            tryShowSheets()
        }
    }

    private fun syncLocalSheetVisibility(binding: FragmentMainBinding) {
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (shouldHideLocalSheetsForOnline(binding)) {
            tryHideAllSheets()
        } else if (playbackModel.song.value != null) {
            tryShowSheets()
            if (playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED) {
                binding.playbackBarFragment.alpha = 1f
                binding.playbackBarFragment.isInvisible = false
            }
        }
    }

    private fun tryShowSheets() {
        val binding = requireBinding()
        if (shouldHideLocalSheetsForOnline(binding)) {
            tryHideAllSheets()
            return
        }
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_HIDDEN) {
            L.d("Unhiding and enabling playback sheet")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            // Queue sheet behavior is either collapsed or expanded, no hiding needed
            queueSheetBehavior?.isDraggable = true
            playbackSheetBehavior.apply {
                // Make sure the view is draggable, at least until the draw checks kick in.
                isDraggable = true
                state = BackportBottomSheetBehavior.STATE_COLLAPSED
            }
            binding.playbackBarFragment.alpha = 1f
            binding.playbackBarFragment.isInvisible = false
            binding.playbackSheet.requestLayout()
            binding.playbackSheet.invalidate()
        }
    }

    private fun tryHideAllSheets() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN) {
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?

            L.d("Hiding and disabling playback and queue sheets")

            // Make both bottom sheets non-draggable so the user can't halt the hiding event.
            queueSheetBehavior?.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_HIDDEN
            }

            lastPlaybackDraggable = false
            playbackSheetBehavior.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_HIDDEN
            }
        }
    }

    private inner class SheetBackPressedCallback(
        private val playbackSheetBehavior: PlaybackBottomSheetBehavior<*>,
        private val queueSheetBehavior: QueueBottomSheetBehavior<*>?,
    ) : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).startBackProgress(backEvent)
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.startBackProgress(backEvent)
                return
            }
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).updateBackProgress(backEvent)
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.updateBackProgress(backEvent)
                return
            }
        }

        override fun handleOnBackPressed() {
            if (queueSheetShown()) {
                val queue = queueSheetBehavior
                if (queue != null) {
                    queue.handleBackInvoked()
                    if (queue.targetState != BackportBottomSheetBehavior.STATE_HIDDEN) {
                        queue.state = BackportBottomSheetBehavior.STATE_HIDDEN
                    }
                }
                invalidateEnabled()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.handleBackInvoked()
                if (
                    playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED
                ) {
                    playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
                }
                val queue = queueSheetBehavior
                if (
                    queue != null && queue.targetState != BackportBottomSheetBehavior.STATE_HIDDEN
                ) {
                    queue.state = BackportBottomSheetBehavior.STATE_HIDDEN
                }
                invalidateEnabled()
                return
            }
        }

        override fun handleOnBackCancelled() {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).cancelBackProgress()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.cancelBackProgress()
                return
            }
        }

        fun invalidateEnabled() {
            isEnabled = queueSheetShown() || playbackSheetShown()
        }

        private fun playbackSheetShown() =
            playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED &&
                playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN

        private fun queueSheetShown() =
            queueSheetBehavior != null &&
                playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED
    }

    private class DetailBackPressedCallback(private val detailModel: DetailViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (detailModel.dropPlaylistEdit()) {
                L.d("Dropped playlist edits")
            }
        }

        fun invalidateEnabled(playlistEdit: List<Song>?) {
            isEnabled = playlistEdit != null
        }
    }

    private class SelectionBackPressedCallback(private val listModel: ListViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (listModel.dropSelection()) {
                L.d("Dropped selection")
            }
        }

        fun invalidateEnabled(selection: List<Music>) {
            isEnabled = selection.isNotEmpty()
        }
    }

    private inner class SpeedDialBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val binding = requireBinding()
            if (binding.homeNewPlaylistFab.isOpen) {
                binding.homeNewPlaylistFab.close()
            }
        }

        fun invalidateEnabled(open: Boolean) {
            isEnabled = open
        }
    }

    private inner class NavTabBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val binding = binding ?: return
            val isAtHome =
                try {
                    binding.exploreNavHost.findNavController().currentDestination?.id ==
                        R.id.home_fragment
                } catch (e: Exception) {
                    false
                }
            if (isAtHome) {
                onNavTabClicked(HomeViewModel.NAV_TAB_HOME)
            }
        }

        fun invalidateEnabled() {
            val binding = binding ?: return
            val isAtHome =
                try {
                    binding.exploreNavHost.findNavController().currentDestination?.id ==
                        R.id.home_fragment
                } catch (e: Exception) {
                    false
                }
            isEnabled = homeModel.currentNavTab.value != HomeViewModel.NAV_TAB_HOME && isAtHome
        }
    }

    private companion object {
        val FAB_HIDE_FROM_USER_FIELD: Method by
            lazyReflectedMethod(
                FloatingActionButton::class,
                "hide",
                FloatingActionButton.OnVisibilityChangedListener::class,
                Boolean::class,
            )
    }

    override fun onRoundModeChanged() {}

    override fun onCustomWallpaperChanged() {
        view?.post {
            val b = binding ?: return@post
            applyCustomWallpaper(b)
        }
    }

    private fun applyCustomWallpaper(binding: FragmentMainBinding) {
        mainBlurDisposable?.dispose()
        mainBlurDisposable = null
        if (!WallpaperHelper.hasActiveWallpaper(uiSettings)) {
            WallpaperHelper.clearWallpaperViews(binding.mainBlurBackground, binding.mainBlurScrim)
            binding.mainLayout.setBackgroundColor(
                requireContext().getAttrColorCompat(MR.attr.colorSurface).defaultColor
            )
            return
        }

        WallpaperHelper.clearWallpaperViews(binding.mainBlurBackground, binding.mainBlurScrim)
        binding.mainLayout.background = null
    }
}
