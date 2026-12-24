/*
 * Copyright (c) 2023 Auxio Project
 * CoverView.kt is part of Auxio.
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
 
package org.oxycblt.auxio.image

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.Px
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.children
import androidx.core.view.isEmpty
import androidx.core.view.updateMarginsRelative
import androidx.core.widget.ImageViewCompat
import androidx.dynamicanimation.animation.SpringAnimation
import coil3.ImageLoader
import coil3.asImage
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import coil3.util.CoilUtils
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.min
import org.oxycblt.auxio.R
import org.oxycblt.auxio.image.coil.GalleryCoverCollection
import org.oxycblt.auxio.image.coil.RoundedRectTransformation
import org.oxycblt.auxio.image.coil.SmatteringCoverComposition
import org.oxycblt.auxio.image.coil.SquareCropTransformation
import org.oxycblt.auxio.image.coil.StackCoverComposition
import org.oxycblt.auxio.ui.Effect
import org.oxycblt.auxio.ui.Spatial
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.ui.areSystemAnimationsEnabled
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getDrawableCompat
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection

/**
 * Auxio's extension of [ImageView] that enables cover art loading and playing indicator and
 * selection badge. In practice, it's three [ImageView]'s in a [FrameLayout] trenchcoat. By default,
 * all of this functionality is enabled. The playback indicator and selection badge selectively
 * disabled with the "playbackIndicatorEnabled" and "selectionBadgeEnabled" attributes, and image
 * itself can be overridden if populated like a normal [FrameLayout].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
open class CoverView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, @AttrRes defStyleAttr: Int = 0) :
    FrameLayout(context, attrs, defStyleAttr) {
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var imageSettings: ImageSettings

    private val image: ImageView

    private data class PlaybackIndicator(
        val view: ImageView,
        val playingDrawable: AnimationDrawable,
        val pausedDrawable: Drawable,
    )

    private val playbackIndicator: PlaybackIndicator?
    private val selectionBadge: ImageView?
    private val iconSize: Int?

    private val checkScaleSpring = Spatial.FAST
    private val checkAlphaSpring = Effect.FAST
    private var fadeAnimators: List<SpringAnimation>? = null
    private var indicatorAnimator: SpringAnimation? = null
    private val borderDrawable =
        MaterialShapeDrawable().apply { fillColor = ColorStateList.valueOf(Color.TRANSPARENT) }
    private val borderOverlay: View
    private var pendingLayoutListener: View.OnLayoutChangeListener? = null
    private var bindGeneration = 0L
    private var lastCoverKey: String? = null
    private var lastLoadedSize: Size? = null
    private var lastLoadedErrorRes: Int = 0
    private val indicatorMatrix = Matrix()
    private val indicatorMatrixSrc = RectF()
    private val indicatorMatrixDst = RectF()

    private val squareishShapeAppearance: ShapeAppearanceModel
    private val circularShapeAppearance: ShapeAppearanceModel
    private var currentShapeAppearance: ShapeAppearanceModel

    init {
        // Obtain some StyledImageView attributes to use later when theming the custom view.
        @SuppressLint("CustomViewStyleable")
        val styledAttrs = context.obtainStyledAttributes(attrs, R.styleable.CoverView)

        val shapeAppearanceRes =
            styledAttrs.getResourceId(
                R.styleable.CoverView_shapeAppearance,
                MR.style.ShapeAppearance_Material3_Corner_Medium,
            )
        squareishShapeAppearance =
            if (uiSettings.roundMode) {
                ShapeAppearanceModel.builder(context, shapeAppearanceRes, -1).build()
            } else {
                ShapeAppearanceModel.builder().build()
            }
        circularShapeAppearance =
            if (uiSettings.roundMode) {
                ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
            } else {
                ShapeAppearanceModel.builder().build()
            }
        // squarish is always the default for non-bound CoverViews (ex. track numbers)
        // this will get overriden if artists are bound
        currentShapeAppearance = squareishShapeAppearance
        iconSize =
            styledAttrs.getDimensionPixelSize(R.styleable.CoverView_iconSize, -1).takeIf {
                it != -1
            }

        val playbackIndicatorEnabled =
            styledAttrs.getBoolean(R.styleable.CoverView_enablePlaybackIndicator, true)
        val selectionBadgeEnabled =
            styledAttrs.getBoolean(R.styleable.CoverView_enableSelectionBadge, true)

        styledAttrs.recycle()

        image =
            ImageView(context, attrs).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
        borderOverlay =
            View(context).apply {
                isClickable = false
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }

        // Initialize the playback indicator if enabled.
        playbackIndicator =
            if (playbackIndicatorEnabled) {
                PlaybackIndicator(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.MATRIX
                        ImageViewCompat.setImageTintList(
                            this,
                            ColorStateList.valueOf(Color.WHITE),
                        )
                    },
                    context.getDrawableCompat(R.drawable.ic_playing_indicator_24)
                        as AnimationDrawable,
                    context.getDrawableCompat(R.drawable.ic_paused_indicator_24),
                )
            } else {
                null
            }

        // Initialize the selection badge if enabled.
        selectionBadge =
            if (selectionBadgeEnabled) {
                ImageView(context).apply {
                    imageTintList = context.getAttrColorCompat(MR.attr.colorOnPrimary)
                    setImageResource(R.drawable.ic_check_20)
                    setBackgroundResource(R.drawable.ui_selection_badge_bg)
                    alpha = 0f
                }
            } else {
                null
            }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()

        // The image isn't added if other children have populated the body. This is by design.
        if (isEmpty()) {
            addView(image)
        }

        borderDrawable.apply {
            strokeWidth = resources.displayMetrics.density * 0.8f
            strokeColor = context.getColorCompat(R.color.ui_cover_border_stroke)
            shapeAppearanceModel = currentShapeAppearance
        }
        borderOverlay.background = borderDrawable
        addView(
            borderOverlay,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        playbackIndicator?.run { addView(view) }

        for (child in children) {
            if (child == selectionBadge || child == borderOverlay) {
                continue
            }
            if (child == playbackIndicator?.view) {
                child.apply {
                    clipToOutline = true
                    background =
                        MaterialShapeDrawable().apply {
                            fillColor = ColorStateList.valueOf(Color.argb(140, 0, 0, 0))
                            strokeWidth = 1f
                            strokeColor = ColorStateList.valueOf(Color.argb(45, 255, 255, 255))
                            shapeAppearanceModel = squareishShapeAppearance
                        }
                }
                continue
            }
            // configure child views to share the same exact background in all cases
            child.apply {
                clipToOutline = this != image
                background =
                    MaterialShapeDrawable().apply {
                        fillColor = context.getColorCompat(R.color.sel_cover_bg)
                        shapeAppearanceModel = squareishShapeAppearance
                    }
            }
        }

        // The selection badge has it's own background we don't want overridden, add it after
        // all other elements so the cover border never overlaps it.
        selectionBadge?.let {
            addView(
                it,
                // Position the selection badge to the bottom right.
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    // Override the layout params of the indicator so that it's in the
                    // bottom left corner.
                    gravity = Gravity.BOTTOM or Gravity.END
                    val spacing = context.getDimenPixels(R.dimen.spacing_tiny)
                    updateMarginsRelative(bottom = spacing, end = spacing)
                },
            )
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        // AnimatedVectorDrawable cannot be placed in a StyledDrawable, we must replicate the
        // behavior with a matrix.
        // FIXME: I think this makes it blurry. Or maybe the animated drawable is blurry itself.
        val playbackIndicator = (playbackIndicator ?: return).view
        val iconSize = iconSize ?: (measuredWidth / 2)
        playbackIndicator.apply {
            imageMatrix = indicatorMatrix.apply {
                reset()
                drawable?.let { drawable ->
                    // First scale the icon up to the desired size.
                    indicatorMatrixSrc.set(
                        0f,
                        0f,
                        drawable.intrinsicWidth.toFloat(),
                        drawable.intrinsicHeight.toFloat(),
                    )
                    indicatorMatrixDst.set(0f, 0f, iconSize.toFloat(), iconSize.toFloat())
                    indicatorMatrix.setRectToRect(
                        indicatorMatrixSrc,
                        indicatorMatrixDst,
                        Matrix.ScaleToFit.CENTER,
                    )

                    // Then actually center it into the icon.
                    indicatorMatrix.postTranslate(
                        (measuredWidth - iconSize) / 2f,
                        (measuredHeight - iconSize) / 2f,
                    )
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        invalidateRootAlpha()
        playbackIndicator?.let { invalidatePlaybackIndicatorAlpha(it, animate = false) }
        selectionBadge?.let(::invalidateSelectionIndicatorAlpha)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingLayout()
        fadeAnimators?.forEach { it.cancel() }
        fadeAnimators = null
        indicatorAnimator?.cancel()
        indicatorAnimator = null
        playbackIndicator?.playingDrawable?.stop()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidateRootAlpha()
    }

    override fun setSelected(selected: Boolean) {
        val changed = isSelected != selected
        super.setSelected(selected)
        invalidateRootAlpha()
        invalidatePlaybackIndicatorAlpha(
            playbackIndicator ?: return,
            animate = changed && isAttachedToWindow && areSystemAnimationsEnabled(context),
        )
    }

    override fun setActivated(activated: Boolean) {
        super.setActivated(activated)
        invalidateSelectionIndicatorAlpha(selectionBadge ?: return)
    }

    /**
     * Set if the playback indicator should be indicated ongoing or paused playback.
     *
     * @param isPlaying Whether playback is ongoing or paused.
     */
    fun setPlaying(isPlaying: Boolean) {
        playbackIndicator?.run {
            if (isPlaying) {
                playingDrawable.start()
                view.setImageDrawable(playingDrawable)
            } else {
                playingDrawable.stop()
                view.setImageDrawable(pausedDrawable)
            }
        }
    }

    private fun invalidateRootAlpha() {
        alpha = if (isEnabled || isSelected) 1f else 0.5f
    }

    private fun invalidatePlaybackIndicatorAlpha(
        playbackIndicator: PlaybackIndicator,
        animate: Boolean,
    ) {
        indicatorAnimator?.cancel()
        val target = if (isSelected) 1f else 0f
        if (animate) {
            indicatorAnimator = checkAlphaSpring.alpha(playbackIndicator.view, target)
        } else {
            playbackIndicator.view.alpha = target
            playbackIndicator.view.visibility = if (target == 0f) INVISIBLE else VISIBLE
        }
    }

    private fun invalidateSelectionIndicatorAlpha(selectionBadge: ImageView) {
        fadeAnimators?.forEach { it.cancel() }
        val scaleAnim: SpringAnimation
        val alphaAnim: SpringAnimation
        if (isActivated) {
            scaleAnim = checkScaleSpring.scale(selectionBadge, 1.0f)
            alphaAnim = checkAlphaSpring.alpha(selectionBadge, 1.0f)
        } else {
            scaleAnim = checkScaleSpring.scale(selectionBadge, 0.9f)
            alphaAnim = checkAlphaSpring.alpha(selectionBadge, 0.0f)
        }
        fadeAnimators = listOf(scaleAnim, alphaAnim)
    }

    /**
     * Bind a [Song]'s image to this view.
     *
     * @param song The [Song] to bind to the view.
     */
    fun bind(song: Song) =
        bindImpl(
            coverKey = "song:${song.cover?.id ?: "none"}",
            img = { song.cover },
            desc = context.getString(R.string.desc_album_cover, song.album.name),
            errorRes = R.drawable.ic_album_24,
            shapeAppearanceModel = squareishShapeAppearance,
        )

    /**
     * Bind an [Album]'s image to this view.
     *
     * @param album The [Album] to bind to the view.
     */
    fun bind(album: Album) {
        val dominantCover =
            album.covers.covers
                .groupBy { it.id }
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, List<org.oxycblt.musikr.covers.Cover>>> {
                            it.value.size
                        }
                        .thenBy { it.key }
                )
                .firstOrNull()
                ?.value
                ?.firstOrNull()
        bindImpl(
            coverKey = "album:${dominantCover?.id ?: "none"}",
            img = { dominantCover },
            desc = context.getString(R.string.desc_album_cover, album.name),
            errorRes = R.drawable.ic_album_24,
            shapeAppearanceModel = squareishShapeAppearance,
        )
    }

    /**
     * Bind an [Artist]'s image to this view.
     *
     * @param artist The [Artist] to bind to the view.
     */
    fun bind(artist: Artist) {
        val artistKey =
            "artist:${artist.uid}:${artist.covers.covers.take(4).joinToString("|") { it.id }}"
        // For artists we both engage in circle cropping but also arrange them
        // in a "smattering" of random rotation/tilt to give the feeling of a messy
        // stack of vinyl.
        bindImpl(
            coverKey = artistKey,
            img = { size ->
                SmatteringCoverComposition(
                    artist.covers,
                    responsiveCornerRatio(size),
                    artist.uid.toString().hashCode(),
                    backgroundColor(),
                )
            },
            desc = context.getString(R.string.desc_artist_image, artist.name),
            errorRes = R.drawable.ic_artist_24,
            shapeAppearanceModel = circularShapeAppearance,
        )
    }

    /**
     * Bind a [Genre]'s image to this view.
     *
     * @param genre The [Genre] to bind to the view.
     */
    fun bind(genre: Genre) {
        val genreKey =
            "genre:${genre.uid}:${genre.covers.covers.take(4).joinToString("|") { it.id }}"
        // Genres are organized like a "gallery" of various covers that overlap eachother,
        // as if they were framed on a wall.
        bindImpl(
            coverKey = genreKey,
            img = { size ->
                GalleryCoverCollection(
                    genre.covers,
                    genre.uid.toString().hashCode(),
                    responsiveCornerRatio(size),
                    backgroundColor(),
                )
            },
            desc = context.getString(R.string.desc_genre_image, genre.name),
            errorRes = R.drawable.ic_genre_24,
            shapeAppearanceModel = squareishShapeAppearance,
        )
    }

    /**
     * Bind a [Playlist]'s image to this view.
     *
     * @param playlist the [Playlist] to bind.
     */
    fun bind(playlist: Playlist) {
        val playlistKey =
            "playlist:${playlist.uid}:${playlist.covers.covers.take(4).joinToString("|") { it.id }}"
        // Playlists are organized in a straight diagonal stack to give the appearance of an
        // "orderly" pile of covers.
        bindImpl(
            coverKey = playlistKey,
            img = { size ->
                StackCoverComposition(
                    playlist.covers,
                    responsiveCornerRatio(size),
                    playlist.uid.toString().hashCode(),
                    backgroundColor(),
                )
            },
            desc = context.getString(R.string.desc_playlist_image, playlist.name),
            errorRes = R.drawable.ic_playlist_24,
            shapeAppearanceModel = squareishShapeAppearance,
        )
    }

    /**
     * Bind the covers of a generic list of [Song]s.
     *
     * @param songs The [Song]s to bind.
     * @param desc The content description to describe the bound data.
     * @param errorRes The resource of the error drawable to use if the cover cannot be loaded.
     * @param uidSeed A seed for the z-order of the stack, to keep the visual consistent.
     */
    fun bind(
        songs: List<Song>,
        desc: String,
        @DrawableRes errorRes: Int,
        uidSeed: Int = songs.hashCode(),
    ) {
        val coverCollection = CoverCollection.from(songs.mapNotNull { it.cover })
        val listKey = "songs:$uidSeed:${coverCollection.covers.take(4).joinToString("|") { it.id }}"
        bindImpl(
            coverKey = listKey,
            img = { size ->
                StackCoverComposition(
                    coverCollection,
                    responsiveCornerRatio(size),
                    uidSeed,
                    backgroundColor(),
                )
            },
            desc = desc,
            errorRes = errorRes,
            shapeAppearanceModel = squareishShapeAppearance,
        )
    }

    private fun cancelPendingLayout() {
        pendingLayoutListener?.let { removeOnLayoutChangeListener(it) }
        pendingLayoutListener = null
    }

    private fun bindImpl(
        coverKey: String,
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        cancelPendingLayout()
        val coverChanged = lastCoverKey != coverKey
        val currentSize = resolveSize()
        if (
            !coverChanged &&
                currentSize != null &&
                lastLoadedSize == currentSize &&
                lastLoadedErrorRes == errorRes &&
                image.drawable != null
        ) {
            updateShapeAppearance(shapeAppearanceModel)
            contentDescription = desc
            return
        }
        val generation = ++bindGeneration
        if (coverChanged) {
            lastCoverKey = coverKey
            lastLoadedSize = null
            lastLoadedErrorRes = 0
            // Immediately cancel any previous request and clear the recycled artwork so a
            // different album cover never lingers or crossfades into the new track.
            CoilUtils.dispose(image)
            image.setImageDrawable(null)
        }
        // prep proper shape to use if necessary. be safe and do it now
        // idk if doing it at layout time will cause issues
        updateShapeAppearance(shapeAppearanceModel)
        bindWait(generation, coverKey, img, desc, errorRes, shapeAppearanceModel)
    }

    private fun bindWait(
        generation: Long,
        coverKey: String,
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        // for some reason randomly corner radii started breaking on menus
        // fix this by waiting until we are laid out instead
        val size = resolveSize()
        if (size != null) {
            bindSized(img, desc, errorRes, size, shapeAppearanceModel)
        } else {
            val listener =
                object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        v: View,
                        left: Int,
                        top: Int,
                        right: Int,
                        bottom: Int,
                        oldLeft: Int,
                        oldTop: Int,
                        oldRight: Int,
                        oldBottom: Int,
                    ) {
                        removeOnLayoutChangeListener(this)
                        if (pendingLayoutListener === this) {
                            pendingLayoutListener = null
                        }
                        if (generation != bindGeneration || lastCoverKey != coverKey) {
                            return
                        }
                        val laidOutSize = resolveSize() ?: return
                        bindSized(img, desc, errorRes, laidOutSize, shapeAppearanceModel)
                    }
                }
            pendingLayoutListener = listener
            addOnLayoutChangeListener(listener)
            // Fallback in case the view transitioned from invisible to visible without a new
            // layout pass (onLayoutChange would not fire in that case).
            if (isAttachedToWindow) {
                post {
                    if (
                        generation == bindGeneration &&
                            lastCoverKey == coverKey &&
                            pendingLayoutListener === listener
                    ) {
                        val postedSize = resolveSize() ?: return@post
                        cancelPendingLayout()
                        bindSized(img, desc, errorRes, postedSize, shapeAppearanceModel)
                    }
                }
            }
        }
    }

    private fun bindSized(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        size: Size,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        val errorImage =
            StyledDrawable(context, context.getDrawableCompat(errorRes), iconSize).asImage()
        val request =
            ImageRequest.Builder(context)
                .data(img(size))
                .error(errorImage)
                .fallback(errorImage)
                .target(image)

        val bounds = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val cornerRadius = shapeAppearanceModel.topLeftCornerSize.getCornerSize(bounds)
        val cornersTransformation = RoundedRectTransformation(cornerRadius)
        request.transformations(SquareCropTransformation.INSTANCE, cornersTransformation)

        // Dispose of any previous image request and load a new image.
        lastLoadedSize = size
        lastLoadedErrorRes = errorRes
        CoilUtils.dispose(image)
        imageLoader.enqueue(request.build())
        contentDescription = desc
    }

    private fun responsiveCornerRatio(size: Size): Float {
        if (!uiSettings.roundMode) {
            return 0f
        }

        val bounds = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val cornerRadius = squareishShapeAppearance.topLeftCornerSize.getCornerSize(bounds)
        if (cornerRadius <= 0f) {
            return 0f
        }
        val minSize = min(size.width, size.height)
        if (minSize <= 0f) {
            // edge case since i dont want to crash if insane android layout stuff happens
            // and somehow makes our sizes zeroable
            return 0f
        }
        return cornerRadius / minSize
    }

    private fun backgroundColor(): Int = context.getColorCompat(R.color.sel_cover_bg).defaultColor

    private fun resolveSize(): Size? {
        // just try all possible dimens, CoverView can be everywhere, even extremely annoying
        // layouts that behave odd
        val widthPx =
            listOf(width, measuredWidth, layoutParams?.width).firstOrNull { it != null && it > 0 }
        val heightPx =
            listOf(height, measuredHeight, layoutParams?.height).firstOrNull {
                it != null && it > 0
            }
        if (widthPx == null || heightPx == null) {
            return null
        }
        return Size(widthPx, heightPx)
    }

    private fun updateShapeAppearance(to: ShapeAppearanceModel) {
        if (currentShapeAppearance == to) {
            return
        }
        for (child in children) {
            if (child == selectionBadge || child == borderOverlay) {
                continue
            }
            if (child == playbackIndicator?.view) {
                child.background =
                    MaterialShapeDrawable().apply {
                        fillColor = ColorStateList.valueOf(Color.argb(140, 0, 0, 0))
                        strokeWidth = 1f
                        strokeColor = ColorStateList.valueOf(Color.argb(45, 255, 255, 255))
                        shapeAppearanceModel = to
                    }
                continue
            }
            child.background =
                MaterialShapeDrawable().apply {
                    fillColor = context.getColorCompat(R.color.sel_cover_bg)
                    shapeAppearanceModel = to
                }
        }
        borderDrawable.shapeAppearanceModel = to
        currentShapeAppearance = to
    }

    /**
     * Since the error drawable must also share a view with an image, any kind of transform or tint
     * must occur within a custom dialog, which is implemented here.
     */
    private class StyledDrawable(context: Context, inner: Drawable, @Px val iconSize: Int?) :
        Drawable() {
        // The icons we use might actually be shared and in that case we want to duplicate and
        // tint rather than tinting a global drawable
        private val inner: Drawable = (inner.constantState?.newDrawable() ?: inner).mutate()

        init {
            // Re-tint the drawable to use the analogous "on surface" color for
            // StyledImageView.
            DrawableCompat.setTintList(inner, context.getColorCompat(R.color.sel_on_cover_bg))
        }

        override fun draw(canvas: Canvas) {
            // Resize the drawable such that it's always 1/4 the size of the image and
            // centered in the middle of the canvas.
            val adj = iconSize?.let { (bounds.width() - it) / 2 } ?: (bounds.width() / 4)
            inner.bounds.set(adj, adj, bounds.width() - adj, bounds.height() - adj)
            inner.draw(canvas)
        }

        // Required drawable overrides. Just forward to the wrapped drawable.

        override fun setAlpha(alpha: Int) {
            inner.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            inner.colorFilter = colorFilter
        }

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
