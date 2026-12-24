/*
 * Copyright (c) 2021 Auxio Project
 * HomeFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.home

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.MenuCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.findNavController
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentHomeBinding
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.detail.Show
import org.oxycblt.auxio.home.dashboard.MostPlayedTracksAdapter
import org.oxycblt.auxio.home.dashboard.TopArtistsAdapter
import org.oxycblt.auxio.home.list.AlbumListFragment
import org.oxycblt.auxio.home.list.ArtistListFragment
import org.oxycblt.auxio.home.list.GenreListFragment
import org.oxycblt.auxio.home.list.PlaylistListFragment
import org.oxycblt.auxio.home.list.SongListFragment
import org.oxycblt.auxio.home.tabs.NamedTabStrategy
import org.oxycblt.auxio.home.tabs.Tab
import org.oxycblt.auxio.list.ListViewModel
import org.oxycblt.auxio.list.SelectionFragment
import org.oxycblt.auxio.list.menu.Menu
import org.oxycblt.auxio.music.FavoritesManager
import org.oxycblt.auxio.music.IndexingState
import org.oxycblt.auxio.music.MusicSettings
import org.oxycblt.auxio.music.MusicType
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.music.PlaylistDecision
import org.oxycblt.auxio.music.PlaylistMessage
import org.oxycblt.auxio.music.SongDecision
import org.oxycblt.auxio.music.SongMessage
import org.oxycblt.auxio.music.locations.LocationMode
import org.oxycblt.auxio.playback.PlaySong
import org.oxycblt.auxio.playback.PlaybackDecision
import org.oxycblt.auxio.playback.PlaybackViewModel
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.playback.stats.PlaybackStatsManager
import org.oxycblt.auxio.ui.FadingToolbarOffsetListener
import org.oxycblt.auxio.ui.PressPreset
import org.oxycblt.auxio.ui.animateTabEntrance
import org.oxycblt.auxio.ui.applyPressFeedback
import org.oxycblt.auxio.util.collect
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.dampen
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.auxio.util.navigateSafe
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.systemBarInsetsCompat
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.IndexingProgress
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.pipeline.ScanReject
import org.oxycblt.musikr.pipeline.ScanReport
import org.oxycblt.musikr.playlist.m3u.M3U
import timber.log.Timber as L

/**
 * The starting [SelectionFragment] of Auxio. Shows the user's music library and enables navigation
 * to other views.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class HomeFragment : SelectionFragment<FragmentHomeBinding>() {
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    @Inject lateinit var statsManager: PlaybackStatsManager
    @Inject lateinit var favoritesManager: FavoritesManager
    @Inject lateinit var musicSettings: MusicSettings
    private var mostPlayedAdapter: MostPlayedTracksAdapter? = null
    private var topArtistsAdapter: TopArtistsAdapter? = null
    private var currentNavTab = HomeViewModel.NAV_TAB_HOME
    private var tabMediator: TabLayoutMediator? = null
    private var storagePermissionLauncher: ActivityResultLauncher<String>? = null
    private var getContentLauncher: ActivityResultLauncher<String>? = null
    private var pendingImportTarget: Playlist? = null
    private var pendingImportTargetUid: Music.UID? = null
    private var hasRequestedPermission = false
    private var pendingPermissionRescan = false
    private var emptyLibraryCardDismissed = false
    private var emptyScanRetriedWithPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        savedInstanceState?.let { state ->
            hasRequestedPermission = state.getBoolean(KEY_HAS_REQUESTED_PERMISSION, false)
            pendingPermissionRescan = state.getBoolean(KEY_PENDING_PERMISSION_RESCAN, false)
            emptyLibraryCardDismissed = state.getBoolean(KEY_EMPTY_LIBRARY_DISMISSED, false)
            pendingImportTargetUid =
                state.getString(KEY_PENDING_IMPORT_TARGET_UID)?.let { Music.UID.fromString(it) }
        }

        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)

        storagePermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
                pendingPermissionRescan = false
                if (isGranted) {
                    L.d("[PERMISSIONS_DEBUG] RESULT=GRANTED")
                    if (homeModel.empty.value) {
                        showIndexingPendingBanner()
                        musicModel.refresh()
                    }
                    L.d("[PERMISSIONS_DEBUG] REFRESH triggered from grant callback")
                } else {
                    L.w("[PERMISSIONS_DEBUG] RESULT=DENIED")
                }
            }

        getContentLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                val target =
                    pendingImportTarget
                        ?: pendingImportTargetUid?.let { uid ->
                            homeModel.playlistList.value.find { it.uid == uid }
                        }
                pendingImportTarget = null
                pendingImportTargetUid = null
                if (uri == null) {
                    L.w("No URI returned from file picker")
                    return@registerForActivityResult
                }

                L.d("Received playlist URI $uri")
                musicModel.importPlaylist(uri, target)
            }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_HAS_REQUESTED_PERMISSION, hasRequestedPermission)
        outState.putBoolean(KEY_PENDING_PERMISSION_RESCAN, pendingPermissionRescan)
        outState.putBoolean(KEY_EMPTY_LIBRARY_DISMISSED, emptyLibraryCardDismissed)
        val uidStr = (pendingImportTarget?.uid ?: pendingImportTargetUid)?.toString()
        outState.putString(KEY_PENDING_IMPORT_TARGET_UID, uidStr)
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentHomeBinding.inflate(inflater)

    override fun getSelectionToolbar(binding: FragmentHomeBinding) = binding.homeSelectionToolbar

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindingCreated(binding: FragmentHomeBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---

        binding.homeAppbar.addOnOffsetChangedListener(
            FadingToolbarOffsetListener(binding.homeToolbar, binding.homeContent)
        )
        binding.homeNormalToolbar.apply {
            setOnMenuItemClickListener(this@HomeFragment)
            MenuCompat.setGroupDividerEnabled(menu, true)
        }

        binding.homePager.apply {
            // Update HomeViewModel whenever the user swipes through the ViewPager.
            // This would be implemented in HomeFragment itself, but OnPageChangeCallback
            // is an object for some reason.
            registerOnPageChangeCallback(
                object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageSelected(position: Int) {
                        homeModel.synchronizeTabPosition(position)
                    }
                }
            )

            // ViewPager2 will nominally consume window insets, which will then break the window
            // insets applied to the indexing view before API 30. Fix this by overriding the
            // listener with a non-consuming listener.
            setOnApplyWindowInsetsListener { _, insets -> insets }

            // We know that there will only be a fixed amount of tabs, so we manually set this
            // limit to the maximum amount possible. This will prevent the tab ripple from
            // bugging out due to dynamically inflating each fragment, at the cost of slower
            // debug UI performance.
            offscreenPageLimit = Tab.MAX_SEQUENCE_IDX + 1

            dampen()
        }

        // Further initialization must be done in the function that also handles
        // re-creating the ViewPager.
        setupPager(binding)

        // --- VIEWMODEL SETUP ---
        collect(homeModel.recreateTabs.flow, ::handleRecreate)
        collect(homeModel.chooseMusicLocations.flow, ::handleChooseFolders)
        collect(homeModel.requestPermission.flow, ::handleRequestPermission)
        collectImmediately(homeModel.currentTabType, ::updateCurrentTab)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(musicModel.indexingState, ::updateIndexerState)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collectImmediately(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collect(musicModel.songDecision.flow, ::handleSongDecision)
        collectImmediately(musicModel.songMessage.flow, ::handleSongMessage)
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)

        setupDashboard(binding)
        collectImmediately(homeModel.currentNavTab, ::updateNavTab)

        collectImmediately(homeModel.songList) { songs ->
            updateDashboardSongs(binding, songs)
            updateDashboardFavorites(binding)
        }
        collectImmediately(homeModel.artistList) { artists ->
            updateDashboardArtists(binding, artists)
        }
        collectImmediately(favoritesManager.favoriteSongs) {
            updateDashboardFavorites(binding)
        }
        collectImmediately(favoritesManager.favoriteUids) {
            updateDashboardFavorites(binding)
        }

        // Permissions are requested at startup by MainActivity.
        if (hasStoragePermission()) {
            L.d("[PERMISSIONS_DEBUG] CHECK=GRANTED")
        } else {
            L.d("[PERMISSIONS_DEBUG] CHECK=NOT_YET_GRANTED, handled by MainActivity or user action")
        }
    }

    override fun onResume() {
        super.onResume()
        val granted = hasStoragePermission()
        L.d("[PERMISSIONS_DEBUG] onResume CHECK=${if (granted) "GRANTED" else "DENIED"}")
        // If the user granted the permission while the app was backgrounded (e.g. from the
        // system settings), refresh the library if currently empty so it shows up without a
        // restart.
        val lastState = musicModel.indexingState.value
        val completedWithZeroRows =
            lastState is IndexingState.Completed && lastState.diagnostics?.rows == 0
        if (
            granted &&
                homeModel.empty.value &&
                (pendingPermissionRescan ||
                    (completedWithZeroRows && !emptyScanRetriedWithPermission))
        ) {
            pendingPermissionRescan = false
            emptyScanRetriedWithPermission = true
            L.d("[PERMISSIONS_DEBUG] REFRESH triggered on resume (grant in background)")
            showIndexingPendingBanner()
            musicModel.refresh()
        } else if (granted) {
            pendingPermissionRescan = false
        }
        updateDashboardFavorites(requireBinding())
    }

    override fun onPause() {
        super.onPause()
        if (!hasStoragePermission()) {
            pendingPermissionRescan = true
        }
    }

    override fun onDestroyBinding(binding: FragmentHomeBinding) {
        super.onDestroyBinding(binding)
        tabMediator?.detach()
        tabMediator = null
        mostPlayedAdapter = null
        topArtistsAdapter = null
        binding.homeNormalToolbar.setOnMenuItemClickListener(null)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (super.onMenuItemClick(item)) {
            return true
        }

        return when (item.itemId) {
            // Handle main actions (Search, Download, Settings, About)
            R.id.action_search -> {
                L.d("Navigating to search")
                findNavController().navigateSafe(HomeFragmentDirections.search())
                true
            }
            R.id.action_download -> {
                L.d("Navigating to download")
                findNavController().navigateSafe(HomeFragmentDirections.download())
                true
            }
            R.id.action_settings -> {
                L.d("Navigating to preferences")
                homeModel.showSettings()
                true
            }
            R.id.action_about -> {
                L.d("Navigating to about")
                homeModel.showAbout()
                true
            }

            // Handle sort menu
            R.id.action_sort -> {
                // Junk click event when opening the menu
                val directions =
                    when (homeModel.currentTabType.value) {
                        MusicType.SONGS -> HomeFragmentDirections.sortSongs()
                        MusicType.ALBUMS -> HomeFragmentDirections.sortAlbums()
                        MusicType.ARTISTS -> HomeFragmentDirections.sortArtists()
                        MusicType.GENRES -> HomeFragmentDirections.sortGenres()
                        MusicType.PLAYLISTS -> HomeFragmentDirections.sortPlaylists()
                    }
                findNavController().navigateSafe(directions)
                true
            }
            else -> {
                L.w("Unexpected menu item selected")
                false
            }
        }
    }

    private fun setupDashboard(binding: FragmentHomeBinding) {
        val mostPlayed = MostPlayedTracksAdapter { song ->
            playbackModel.play(song, PlaySong.ByItself)
        }
        mostPlayedAdapter = mostPlayed
        binding.homeDashboard.rvMostPlayed.adapter = mostPlayed

        val topArtists = TopArtistsAdapter { artist ->
            detailModel.showArtist(artist)
        }
        topArtistsAdapter = topArtists
        binding.homeDashboard.rvTopArtists.adapter = topArtists

        binding.homeDashboard.dashboardSearchBar.apply {
            applyPressFeedback(PressPreset.CARD)
            setOnClickListener {
                findNavController().navigateSafe(HomeFragmentDirections.search())
            }
        }
        binding.homeDashboard.dashboardDownloadBtn.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                findNavController().navigateSafe(HomeFragmentDirections.download())
            }
        }
        binding.homeDashboard.cardFavoritesAlbum.apply {
            applyPressFeedback(PressPreset.CARD)
            setOnClickListener {
                findNavController().navigateSafe(HomeFragmentDirections.showFavorites())
            }
        }
        binding.homeDashboard.btnSeeFavorites.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                findNavController().navigateSafe(HomeFragmentDirections.showFavorites())
            }
        }
        binding.homeDashboard.btnPlayFavorites.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                val songs = favoritesManager.getFavoriteSongs()
                if (songs.isNotEmpty()) {
                    playbackModel.play(songs)
                }
            }
        }
        binding.homeDashboard.btnShuffleFavorites.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                val songs = favoritesManager.getFavoriteSongs()
                if (songs.isNotEmpty()) {
                    playbackModel.shuffle(songs)
                }
            }
        }
        binding.homeDashboard.btnSeeAllSongs.apply {
            applyPressFeedback(PressPreset.PILL_BUTTON)
            setOnClickListener {
                homeModel.selectNavTab(HomeViewModel.NAV_TAB_SONGS)
            }
        }
        binding.homeIndexingContainer.applyPressFeedback(PressPreset.CARD)
        val baseDashboardBottomPadding = requireContext().getDimenPixels(R.dimen.spacing_medium)
        binding.homeDashboard.root.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(
                bottom = baseDashboardBottomPadding + insets.systemBarInsetsCompat.bottom
            )
            insets
        }
        binding.homeDashboard.root.requestApplyInsets()

        updateDashboardFavorites(binding)
    }

    private fun updateDashboardFavorites(binding: FragmentHomeBinding) {
        val songs = favoritesManager.getFavoriteSongs()
        val context = requireContext()

        val totalDurationMs = songs.sumOf { it.durationMs }
        val durationFormatted = totalDurationMs.formatDurationMs(true)
        val songCountStr = context.getPlural(R.plurals.fmt_song_count, songs.size)
        binding.homeDashboard.favoritesAlbumInfo.text = "$songCountStr • $durationFormatted"

        if (songs.isNotEmpty()) {
            binding.homeDashboard.favoritesAlbumTitle.text =
                getString(R.string.lbl_favorites_album_title)
            binding.homeDashboard.favoritesAlbumSubhead.text =
                getString(R.string.lbl_favorites_album_subhead)
            binding.homeDashboard.favoritesAlbumCover.bind(
                songs,
                getString(R.string.lbl_favorites),
                R.drawable.ic_favorite_24,
            )
            binding.homeDashboard.favoritesAlbumActions.isVisible = true
        } else {
            binding.homeDashboard.favoritesAlbumTitle.text = getString(R.string.lbl_favorites)
            binding.homeDashboard.favoritesAlbumSubhead.text =
                getString(R.string.lbl_favorites_empty_desc)
            binding.homeDashboard.favoritesAlbumInfo.text =
                "0 " + getString(R.string.lbl_songs).lowercase()
            binding.homeDashboard.favoritesAlbumCover.bind(
                emptyList(),
                getString(R.string.lbl_favorites),
                R.drawable.ic_favorite_24,
            )
            binding.homeDashboard.favoritesAlbumActions.isVisible = false
        }
    }

    private fun updateNavTab(tabId: Int) {
        val previousTab = currentNavTab
        currentNavTab = tabId
        val binding = requireBinding()

        val isHome = tabId == HomeViewModel.NAV_TAB_HOME
        val wasHomeVisible = binding.homeDashboard.root.isVisible
        val wasPagerVisible = binding.homePager.isVisible

        binding.homeDashboard.root.isVisible = isHome
        binding.homePager.isVisible = !isHome
        binding.homeTabs.isVisible = false

        binding.homeNormalToolbar.menu.findItem(R.id.action_search)?.isVisible = !isHome
        binding.homeNormalToolbar.menu.findItem(R.id.action_sort)?.isVisible = !isHome

        binding.homeNormalToolbar.title =
            when (tabId) {
                HomeViewModel.NAV_TAB_HOME -> getString(R.string.info_app_name)
                HomeViewModel.NAV_TAB_SONGS -> getString(R.string.lbl_songs)
                HomeViewModel.NAV_TAB_ALBUMS -> getString(R.string.lbl_albums)
                HomeViewModel.NAV_TAB_ARTISTS -> getString(R.string.lbl_artists)
                HomeViewModel.NAV_TAB_GENRES -> getString(R.string.lbl_genres)
                HomeViewModel.NAV_TAB_PLAYLISTS -> getString(R.string.lbl_tab_playlists)
                else -> getString(R.string.info_app_name)
            }

        if (isHome) {
            if (!wasHomeVisible && wasPagerVisible) {
                binding.homeDashboard.root.animateTabEntrance(offsetDp = 7f, durationMs = 165L)
            }
        } else {
            val targetType =
                when (tabId) {
                    HomeViewModel.NAV_TAB_SONGS -> MusicType.SONGS
                    HomeViewModel.NAV_TAB_ALBUMS -> MusicType.ALBUMS
                    HomeViewModel.NAV_TAB_ARTISTS -> MusicType.ARTISTS
                    HomeViewModel.NAV_TAB_GENRES -> MusicType.GENRES
                    HomeViewModel.NAV_TAB_PLAYLISTS -> MusicType.PLAYLISTS
                    else -> MusicType.SONGS
                }
            val pageIndex = homeModel.currentTabTypes.indexOf(targetType)
            val pageChanged = pageIndex >= 0 && binding.homePager.currentItem != pageIndex
            if (pageChanged) {
                binding.homePager.setCurrentItem(pageIndex, false)
            }
            if (!wasPagerVisible && wasHomeVisible) {
                binding.homePager.animateTabEntrance(offsetDp = 7f, durationMs = 165L)
            } else if (wasPagerVisible && (pageChanged || previousTab != tabId)) {
                binding.homePager.animateTabEntrance(offsetDp = 5f, durationMs = 150L)
            }
        }
    }

    private fun updateDashboardSongs(binding: FragmentHomeBinding, songs: List<Song>) {
        val topSongs = statsManager.getMostPlayedSongs(songs, 10)
        binding.homeDashboard.sectionMostPlayed.isVisible = topSongs.isNotEmpty()
        mostPlayedAdapter?.submitList(topSongs)
    }

    private fun updateDashboardArtists(binding: FragmentHomeBinding, artists: List<Artist>) {
        val topArtists = statsManager.getTopArtists(artists, 10)
        binding.homeDashboard.sectionTopArtists.isVisible = topArtists.isNotEmpty()
        topArtistsAdapter?.submitList(topArtists)
    }

    private fun setupPager(binding: FragmentHomeBinding) {
        binding.homePager.adapter =
            HomePagerAdapter(homeModel.currentTabTypes, childFragmentManager, viewLifecycleOwner)

        val toolbarParams = binding.homeToolbar.layoutParams as AppBarLayout.LayoutParams
        binding.homeTabs.isVisible = false
        if (homeModel.currentTabTypes.size == 1) {
            // A single tab makes the collapsing behavior unnecessary
            L.d("Single tab shown, disabling collapsing")
            binding.homeAppbar.setExpanded(true, false)
            toolbarParams.scrollFlags = 0
        } else {
            toolbarParams.scrollFlags =
                AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                    AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
        }

        // Set up the mapping between the ViewPager and TabLayout.
        tabMediator?.detach()
        tabMediator =
            TabLayoutMediator(
                    binding.homeTabs,
                    binding.homePager,
                    NamedTabStrategy(homeModel.currentTabTypes),
                )
                .also { it.attach() }
    }

    private fun updateCurrentTab(tabType: MusicType) {
        val binding = requireBinding()

        // Update the scrolling view in AppBarLayout to align with the current tab's
        // scrolling state. This prevents the lift state from being confused as one
        // goes between different tabs.
        binding.homeAppbar.liftOnScrollTargetViewId =
            when (tabType) {
                MusicType.SONGS -> R.id.home_song_recycler
                MusicType.ALBUMS -> R.id.home_album_recycler
                MusicType.ARTISTS -> R.id.home_artist_recycler
                MusicType.GENRES -> R.id.home_genre_recycler
                MusicType.PLAYLISTS -> R.id.home_playlist_recycler
            }
    }

    private fun handleRecreate(recreate: Unit?) {
        if (recreate == null) return
        val binding = requireBinding()
        L.d("Recreating ViewPager")
        // Move back to position zero, as there must be a tab there.
        binding.homePager.currentItem = 0
        // Make sure tabs are set up to also follow the new ViewPager configuration.
        setupPager(binding)
        homeModel.recreateTabs.consume()
    }

    private fun handleChooseFolders(unit: Unit?) {
        if (unit == null) {
            return
        }
        findNavController().navigateSafe(HomeFragmentDirections.chooseLocations())
        homeModel.chooseMusicLocations.consume()
    }

    private fun handleRequestPermission(unit: Unit?) {
        if (unit == null) return
        if (!hasStoragePermission()) {
            val permission = storagePermission()
            if (hasRequestedPermission && !shouldShowRequestPermissionRationale(permission)) {
                L.d("[PERMISSIONS_DEBUG] PERMANENTLY_DENIED, opening app settings")
                requireContext().showToast(R.string.lng_permission_required_settings)
                openAppSettings()
            } else {
                hasRequestedPermission = true
                L.d("[PERMISSIONS_DEBUG] REQUESTING permission=$permission")
                storagePermissionLauncher?.launch(permission)
            }
        } else {
            L.d("[PERMISSIONS_DEBUG] Already granted, nothing to request")
        }
        homeModel.requestPermission.consume()
    }

    private fun openAppSettings() {
        val packageName = requireContext().packageName
        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
        runCatching { startActivity(intent) }
            .onFailure { L.e("Could not open app settings for $packageName", it) }
    }

    private fun storagePermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun hasStoragePermission(): Boolean =
        ContextCompat.checkSelfPermission(requireContext(), storagePermission()) ==
            PackageManager.PERMISSION_GRANTED

    private fun showIndexingPendingBanner() {
        val currentBinding = binding ?: return
        emptyLibraryCardDismissed = false
        currentBinding.homeIndexingContainer.isVisible = true
        currentBinding.homeIndexingContainer.setOnClickListener(null)
        currentBinding.homeIndexingError.isVisible = false
        currentBinding.homeIndexingProgress.apply {
            isVisible = true
            isIndeterminate = true
            progress = 0
            max = 0
        }
        currentBinding.homeIndexingLabel.setText(R.string.lng_scanning_music)
    }

    private fun updateIndexerState(state: IndexingState?) {
        val binding = requireBinding()
        when (state) {
            is IndexingState.Completed -> {
                // The card is GONE, not INVISIBLE, so a hidden card does not keep reserving its
                // corner of the screen. It still holds the error state in its place, so the retry
                // affordance is reachable.
                binding.homeIndexingProgress.isVisible = false
                val report = state.diagnostics
                when {
                    state.error != null -> {
                        binding.homeIndexingContainer.isVisible = true
                        binding.homeIndexingError.isVisible = true
                        binding.homeIndexingLabel.setText(R.string.err_index_failed)
                        binding.homeIndexingContainer.setOnClickListener {
                            findNavController()
                                .navigateSafe(HomeFragmentDirections.reportError(state.error))
                        }
                    }
                    // Completed without error but nothing to show: spend the card on explaining
                    // why, instead of leaving an empty screen that looks like a bug.
                    report != null && report.songs == 0 -> {
                        if (!emptyLibraryCardDismissed) {
                            binding.homeIndexingContainer.isVisible = true
                            binding.homeIndexingError.isVisible = true
                            binding.homeIndexingLabel.text = buildEmptyLibraryMessage(report)
                            binding.homeIndexingContainer.setOnClickListener {
                                if (
                                    musicSettings.locationMode == LocationMode.MEDIA_STORE &&
                                        !hasStoragePermission()
                                ) {
                                    handleRequestPermission(Unit)
                                } else {
                                    musicModel.refresh()
                                }
                            }
                        } else {
                            binding.homeIndexingContainer.isVisible = false
                            binding.homeIndexingContainer.setOnClickListener(null)
                        }
                    }
                    else -> {
                        binding.homeIndexingContainer.isVisible = false
                        binding.homeIndexingContainer.setOnClickListener(null)
                    }
                }
            }
            is IndexingState.Indexing -> {
                emptyLibraryCardDismissed = false
                binding.homeIndexingContainer.isVisible = true
                // Clear any error affordance left over from a previous run, otherwise a stray
                // click can still open the error dialog for a finished index.
                binding.homeIndexingContainer.setOnClickListener(null)
                binding.homeIndexingError.isVisible = false
                binding.homeIndexingProgress.apply {
                    isVisible = true
                    when (state.progress) {
                        is IndexingProgress.Songs -> {
                            isIndeterminate = false
                            progress = state.progress.loaded
                            max = state.progress.explored
                            binding.homeIndexingLabel.text =
                                getString(
                                    R.string.fmt_scan_progress,
                                    state.progress.loaded,
                                    state.progress.explored,
                                )
                        }
                        is IndexingProgress.Indeterminate -> {
                            isIndeterminate = true
                            // Reset the determinate counters, otherwise the ring resumes from
                            // whatever the previous Songs update left behind.
                            progress = 0
                            max = 0
                            binding.homeIndexingLabel.setText(R.string.lng_scanning_music)
                        }
                    }
                }
            }
            null -> {
                binding.homeIndexingContainer.isVisible = false
            }
        }
    }

    /**
     * Turn a finished-but-empty run into a reason the user can act on.
     *
     * Distinguishes the two failure modes that look identical: the system reported nothing at all
     * (no permission yet, or nothing indexed), versus files that were reported but dropped.
     */
    private fun buildEmptyLibraryMessage(report: ScanReport): String {
        val context = requireContext()
        if (report.rows == 0) {
            return context.getString(R.string.lng_scan_empty_reason_no_rows)
        }
        return if (report.byReason.containsKey(ScanReject.PROVIDER_FAILED)) {
            context.getString(
                R.string.lng_scan_empty_reason_opened,
                report.rows,
                report.rejected,
            )
        } else {
            context.getString(
                R.string.lng_scan_empty_reason_rejected,
                report.rows,
                report.rejected,
            )
        }
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.New -> {
                    L.d("Creating new playlist")
                    HomeFragmentDirections.newPlaylist(
                        decision.songs.map { it.uid }.toTypedArray(),
                        decision.template,
                        decision.reason,
                    )
                }
                is PlaylistDecision.Import -> {
                    L.d("Importing playlist")
                    pendingImportTarget = decision.target
                    requireNotNull(getContentLauncher) {
                            "Content picker launcher was not available"
                        }
                        .launch(M3U.MIME_TYPE)
                    musicModel.playlistDecision.consume()
                    return
                }
                is PlaylistDecision.Rename -> {
                    L.d("Renaming ${decision.playlist}")
                    HomeFragmentDirections.renamePlaylist(
                        decision.playlist.uid,
                        decision.template,
                        decision.applySongs.map { it.uid }.toTypedArray(),
                        decision.reason,
                    )
                }
                is PlaylistDecision.Export -> {
                    L.d("Exporting ${decision.playlist}")
                    HomeFragmentDirections.exportPlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Delete -> {
                    L.d("Deleting ${decision.playlist}")
                    HomeFragmentDirections.deletePlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Add -> {
                    L.d("Adding ${decision.songs.size} to a playlist")
                    HomeFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                }
            }
        findNavController().navigateSafe(directions)
        musicModel.playlistDecision.consume()
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun handleSongDecision(decision: SongDecision?) {
        if (decision == null) return
        musicModel.songDecision.consume()
        val directions =
            when (decision) {
                is SongDecision.Delete -> {
                    L.d("Deleting ${decision.songs.size} songs")
                    HomeFragmentDirections.deleteSong(decision.songs.map { it.uid }.toTypedArray())
                }
            }
        findNavController().navigateSafe(directions)
    }

    private fun handleSongMessage(message: SongMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.songMessage.consume()
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        when (decision) {
            is PlaybackDecision.PlayFromArtist -> {
                findNavController()
                    .navigateSafe(HomeFragmentDirections.playFromArtist(decision.song.uid))
            }
            is PlaybackDecision.PlayFromGenre -> {
                findNavController()
                    .navigateSafe(HomeFragmentDirections.playFromGenre(decision.song.uid))
            }
            null -> {}
        }
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController().navigateSafe(HomeFragmentDirections.showSong(show.song.uid))
            }
            is Show.SongAlbumDetails -> {
                L.d("Navigating to the album of ${show.song}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showAlbum(show.song.album.uid))
            }
            is Show.AlbumDetails -> {
                L.d("Navigating to ${show.album}")
                findNavController().navigateSafe(HomeFragmentDirections.showAlbum(show.album.uid))
            }
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                findNavController().navigateSafe(HomeFragmentDirections.showArtist(show.artist.uid))
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showArtistChoices(show.album.uid))
            }
            is Show.GenreDetails -> {
                L.d("Navigating to ${show.genre}")
                findNavController().navigateSafe(HomeFragmentDirections.showGenre(show.genre.uid))
            }
            is Show.PlaylistDetails -> {
                L.d("Navigating to ${show.playlist}")
                findNavController()
                    .navigateSafe(HomeFragmentDirections.showPlaylist(show.playlist.uid))
            }
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> HomeFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> HomeFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForArtist -> HomeFragmentDirections.openArtistMenu(menu.parcel)
                is Menu.ForGenre -> HomeFragmentDirections.openGenreMenu(menu.parcel)
                is Menu.ForPlaylist -> HomeFragmentDirections.openPlaylistMenu(menu.parcel)
                is Menu.ForSelection -> HomeFragmentDirections.openSelectionMenu(menu.parcel)
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        val binding = requireBinding()
        if (selected.isNotEmpty()) {
            binding.homeSelectionToolbar.title = getString(R.string.fmt_selected, selected.size)
            if (binding.homeToolbar.setVisible(R.id.home_selection_toolbar)) {
                // New selection started, show the AppBarLayout to indicate the new state.
                L.d("Significant selection occurred, expanding AppBar")
                binding.homeAppbar.expandWithScrollingRecycler()
            }
        } else {
            binding.homeToolbar.setVisible(R.id.home_normal_toolbar)
        }
    }

    /**
     * [FragmentStateAdapter] implementation for the [HomeFragment]'s [ViewPager2] instance.
     *
     * @param tabs The current tab configuration. This will define the [Fragment]s created.
     * @param fragmentManager The [FragmentManager] required by [FragmentStateAdapter].
     * @param lifecycleOwner The [LifecycleOwner], whose Lifecycle is required by
     *   [FragmentStateAdapter].
     */
    private class HomePagerAdapter(
        private val tabs: List<MusicType>,
        fragmentManager: FragmentManager,
        lifecycleOwner: LifecycleOwner,
    ) : FragmentStateAdapter(fragmentManager, lifecycleOwner.lifecycle) {
        override fun getItemCount() = tabs.size

        override fun getItemId(position: Int) = tabs[position].ordinal.toLong()

        override fun containsItem(itemId: Long) = tabs.any { it.ordinal.toLong() == itemId }

        override fun createFragment(position: Int): Fragment =
            when (tabs[position]) {
                MusicType.SONGS -> SongListFragment()
                MusicType.ALBUMS -> AlbumListFragment()
                MusicType.ARTISTS -> ArtistListFragment()
                MusicType.GENRES -> GenreListFragment()
                MusicType.PLAYLISTS -> PlaylistListFragment()
            }
    }

    private companion object {
        const val KEY_HAS_REQUESTED_PERMISSION =
            BuildConfig.APPLICATION_ID + ".home.HAS_REQUESTED_PERMISSION"
        const val KEY_PENDING_PERMISSION_RESCAN =
            BuildConfig.APPLICATION_ID + ".home.PENDING_PERMISSION_RESCAN"
        const val KEY_EMPTY_LIBRARY_DISMISSED =
            BuildConfig.APPLICATION_ID + ".home.EMPTY_LIBRARY_DISMISSED"
        const val KEY_PENDING_IMPORT_TARGET_UID =
            BuildConfig.APPLICATION_ID + ".home.PENDING_IMPORT_TARGET_UID"
    }
}
