/*
 * Copyright (c) 2023 Auxio Project
 * Modified by tdlac, 2026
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
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.Size
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.Px
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.core.view.isEmpty
import androidx.core.view.updateMarginsRelative
import androidx.core.widget.ImageViewCompat
import androidx.dynamicanimation.animation.SpringAnimation
import coil3.ImageLoader
import coil3.asImage
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import coil3.size.Scale as CoilScale
import coil3.util.CoilUtils
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.min
import org.oxycblt.auxio.R
import org.oxycblt.auxio.image.coil.CoverComposition
import org.oxycblt.auxio.image.coil.GalleryCoverCollection
import org.oxycblt.auxio.image.coil.RoundedRectTransformation
import org.oxycblt.auxio.image.coil.SquareCropTransformation
import org.oxycblt.auxio.image.coil.StackCoverComposition
import org.oxycblt.auxio.image.covers.NullCover
import org.oxycblt.auxio.music.resolveRepresentativeCover
import org.oxycblt.auxio.ui.CornerScale
import org.oxycblt.auxio.ui.Effect
import org.oxycblt.auxio.ui.Spatial
import org.oxycblt.auxio.ui.UISettings
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.getColorCompat
import org.oxycblt.auxio.util.getDimenPixels
import org.oxycblt.auxio.util.getDrawableCompat
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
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
    private val indicatorMatrix = Matrix()
    private val indicatorMatrixSrc = RectF()
    private val indicatorMatrixDst = RectF()

    private val squareishShapeAppearance: ShapeAppearanceModel
    private var currentShapeAppearance: ShapeAppearanceModel
    private var imageFillHidden = false
    private var hasImageChild = false
    private var onArtworkBoundsChanged: ((RectF, Float, Float) -> Unit)? = null
    private var lastArtworkBounds: RectF? = null
    private var lastArtworkViewW: Float = 0f
    private var lastArtworkViewH: Float = 0f

    /** 当前封面比例与圆角样式指纹，供列表项缓存键感知设置变化并触发重绑。 */
    val currentStyleKey: String
        get() = "${imageSettings.coverAspectMode.name}:${uiSettings.cornerScale.name}"

    init {
        // Obtain some StyledImageView attributes to use later when theming the custom view.
        @SuppressLint("CustomViewStyleable")
        val styledAttrs = context.obtainStyledAttributes(attrs, R.styleable.CoverView)

        val shapeAppearanceRes =
            styledAttrs.getResourceId(
                R.styleable.CoverView_shapeAppearance,
                MR.style.ShapeAppearance_Material3_Corner_Medium,
            )
        val baseShapeAppearance =
            ShapeAppearanceModel.builder(context, shapeAppearanceRes, -1).build()
        squareishShapeAppearance = uiSettings.cornerScale.scaleShapeAppearance(baseShapeAppearance)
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

        val tempImage = ImageView(context, attrs)
        image =
            if (tempImage.scaleType == ImageView.ScaleType.FIT_END) {
                BottomAlignedImageView(context, attrs) { bounds, vw, vh ->
                    lastArtworkBounds = RectF(bounds)
                    lastArtworkViewW = vw
                    lastArtworkViewH = vh
                    onArtworkBoundsChanged?.invoke(bounds, vw, vh)
                }
            } else {
                tempImage
            }

        // Initialize the playback indicator if enabled.
        playbackIndicator =
            if (playbackIndicatorEnabled) {
                PlaybackIndicator(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.MATRIX
                        ImageViewCompat.setImageTintList(
                            this,
                            context.getColorCompat(R.color.sel_on_cover_bg),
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
            hasImageChild = true
            addView(image)
        }

        playbackIndicator?.run {
            ImageViewCompat.setImageTintList(
                view,
                if (hasImageChild) {
                    ColorStateList.valueOf(0xF2FFFFFF.toInt())
                } else {
                    context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                },
            )
            addView(view)
        }

        for (child in children) {
            if (child == selectionBadge) {
                continue
            }
            // configure child views to share the same exact background in all cases
            child.apply {
                clipToOutline = this != image
                background =
                    when {
                        child == playbackIndicator?.view && hasImageChild ->
                            scrimFill(squareishShapeAppearance)
                        !hasImageChild -> null
                        else -> shapeFill(squareishShapeAppearance)
                    }
            }
        }

        // The selection badge has it's own background we don't want overridden, add it after
        // all other elements.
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
            imageMatrix =
                indicatorMatrix.apply {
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
        invalidatePlaybackIndicatorAlpha(playbackIndicator ?: return)
        invalidateSelectionIndicatorAlpha(selectionBadge ?: return)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidateRootAlpha()
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        invalidateRootAlpha()
        invalidatePlaybackIndicatorAlpha(playbackIndicator ?: return)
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

    /**
     * 监听封面内容在当前容器内的实际绘制矩形（px）。网格卡片据此让四角落徽章始终严丝合缝贴合
     * 真实封面边缘（横图跟随顶边下移、竖图跟随左右留白向内收边），不再悬空漂浮。
     */
    fun setOnArtworkBoundsChanged(listener: ((bounds: RectF, viewWidth: Float, viewHeight: Float) -> Unit)?) {
        onArtworkBoundsChanged = listener
        val cached = lastArtworkBounds
        if (listener != null && cached != null && lastArtworkViewW > 0f && lastArtworkViewH > 0f) {
            listener.invoke(cached, lastArtworkViewW, lastArtworkViewH)
        }
    }

    private fun invalidateRootAlpha() {
        alpha = if (isEnabled || isSelected) 1f else 0.5f
    }

    private fun invalidatePlaybackIndicatorAlpha(playbackIndicator: PlaybackIndicator) {
        // When displaying a real cover thumbnail, keep the artwork visible underneath a subtle
        // translucent scrim so the user never loses album visual identity. For track-number-only
        // slots (no image child), swap cleanly in-place to the primary-tinted equalizer.
        for (child in children) {
            child.alpha =
                when (child) {
                    // Selection badge is above the playback indicator, do nothing
                    selectionBadge -> child.alpha
                    playbackIndicator.view -> if (isSelected) 1f else 0f
                    image -> 1f
                    else -> if (isSelected) 0f else 1f
                }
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
            { song.cover },
            context.getString(R.string.desc_album_cover, song.album.name),
            R.drawable.ic_album_24,
            squareishShapeAppearance,
        )

    /**
     * Bind an [Album]'s image to this view.
     *
     * @param album The [Album] to bind to the view.
     */
    fun bind(album: Album) {
        bindImpl(
            {
                // Generally it's not desirable for many albums to show all of their covers since
                // unlike artists/genres they don't really change. Therefore just pick the most
                // "prominent" cover (the one with the most instances) and load that like you
                // would a song instead.
                album.covers.covers
                    .groupBy { it.id }
                    .maxByOrNull { it.value.size }
                    ?.value
                    ?.firstOrNull()
            },
            context.getString(R.string.desc_album_cover, album.name),
            R.drawable.ic_album_24,
            squareishShapeAppearance,
        )
    }

    /**
     * Show the album placeholder without loading anything. Used for a related work that is not in
     * the library: its DLsite image must not go through the WebDAV image loader, which attaches the
     * WebDAV Authorization header to every http(s) URL.
     *
     * @param desc The content description of the placeholder.
     */
    fun bindPlaceholder(desc: String) =
        bindImpl({ null }, desc, R.drawable.ic_album_24, squareishShapeAppearance)

    /**
     * Load a public remote cover URL (e.g. a DLsite store thumbnail for a work not in the library)
     * via [org.oxycblt.auxio.webdav.doujin.RemoteCover], which fetches without WebDAV credentials.
     */
    fun bindRemoteCover(url: String?, desc: String) {
        val clean = url?.trim().orEmpty()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            bindPlaceholder(desc)
            return
        }
        bindImpl(
            { org.oxycblt.auxio.webdav.doujin.RemoteCover(clean) },
            desc,
            R.drawable.ic_album_24,
            squareishShapeAppearance,
        )
    }

    /**
     * Bind an [Artist]'s image to this view.
     *
     * @param artist The [Artist] to bind to the view.
     * @param group True if this artist is a circle (社团), which gets a distinct fallback icon.
     */
    fun bind(artist: Artist, group: Boolean = false) {
        bindImpl(
            { artist.resolveRepresentativeCover() },
            context.getString(R.string.desc_artist_image, artist.name),
            if (group) R.drawable.ic_artist_24 else R.drawable.ic_person_24,
            squareishShapeAppearance,
        )
    }

    /**
     * Bind a [Genre]'s image to this view.
     *
     * @param genre The [Genre] to bind to the view.
     */
    fun bind(genre: Genre) =
        // Genres are organized like a "gallery" of various covers that overlap eachother,
        // as if they were framed on a wall.
        bindImpl(
            { size ->
                GalleryCoverCollection(
                    genre.covers,
                    genre.uid.toString().hashCode(),
                    responsiveCornerRatio(size),
                    backgroundColor(),
                )
            },
            context.getString(R.string.desc_genre_image, genre.name),
            R.drawable.ic_genre_24,
            squareishShapeAppearance,
        )

    /**
     * Bind a [Playlist]'s image to this view.
     *
     * @param playlist the [Playlist] to bind.
     */
    fun bind(playlist: Playlist) =
        // Playlists are organized in a straight diagonal stack to give the appearance of an
        // "orderly" pile of covers.
        bindImpl(
            { size ->
                StackCoverComposition(
                    playlist.covers,
                    responsiveCornerRatio(size),
                    playlist.uid.toString().hashCode(),
                    backgroundColor(),
                )
            },
            context.getString(R.string.desc_playlist_image, playlist.name),
            R.drawable.ic_playlist_24,
            squareishShapeAppearance,
        )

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
    ) =
        bindImpl(
            { size ->
                StackCoverComposition(
                    CoverCollection.from(songs.mapNotNull { it.cover }),
                    responsiveCornerRatio(size),
                    uidSeed,
                    backgroundColor(),
                )
            },
            desc,
            errorRes,
            squareishShapeAppearance,
        )

    private fun bindImpl(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        // prep proper shape to use if necessary. be safe and do it now
        // idk if doing it at layout time will cause issues
        updateShapeAppearance(shapeAppearanceModel)
        bindWait(img, desc, errorRes, shapeAppearanceModel)
    }

    private fun bindWait(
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
            doOnLayout { bindImpl(img, desc, errorRes, shapeAppearanceModel) }
        }
    }

    private fun bindSized(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        size: Size,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        val bounds = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val maxCornerRadius = min(size.width, size.height) / 2f
        val cornerRadius =
            shapeAppearanceModel.topLeftCornerSize
                .getCornerSize(bounds)
                .coerceAtMost(maxCornerRadius)
        val useBottomAlignedPlaceholder = image is BottomAlignedImageView
        val fallbackImage =
            if (useBottomAlignedPlaceholder) {
                BottomAlignedPlaceholderDrawable(
                        context,
                        context.getDrawableCompat(errorRes),
                        iconSize,
                        cornerRadius,
                    )
                    .asImage()
            } else {
                StyledDrawable(context, context.getDrawableCompat(errorRes), iconSize).asImage()
            }
        val data = img(size)
        val cornersTransformation = RoundedRectTransformation(cornerRadius)
        val circular = shapeAppearanceModel.topLeftCornerSize is RelativeCornerSize
        val aspectMode = imageSettings.coverAspectMode
        val forceSquare =
            circular ||
                aspectMode == CoverAspectMode.SQUARE ||
                image.scaleType == ImageView.ScaleType.CENTER_CROP
        val force43 = !forceSquare && aspectMode == CoverAspectMode.RATIO_4_3
        val cropped = forceSquare || force43
        // 显式指定目标尺寸与缩放策略：BottomAlignedImageView 使用 MATRIX/FIT_XY，若不显式传
        // CoilScale.FIT，Coil 会将其误判为 Scale.FILL，导致 CrossfadeDrawable 首次加载时把原比例
        // 封面裁成 1:1 正方形，直到下次命中内存缓存绕过 Crossfade 才恢复原比例。
        val request =
            ImageRequest.Builder(context)
                .data(data)
                .size(size.width, size.height)
                .scale(if (cropped) CoilScale.FILL else CoilScale.FIT)
                .placeholder(fallbackImage)
                .error(fallbackImage)
                .target(image)
        when {
            forceSquare ->
                request.transformations(SquareCropTransformation.INSTANCE, cornersTransformation)
            force43 ->
                request.transformations(
                    org.oxycblt.auxio.image.coil.AspectCropTransformation.RATIO_4_3,
                    cornersTransformation,
                )
            else -> request.transformations(cornersTransformation)
        }
        // A cover that keeps its own aspect ratio is letterboxed inside of this view's sized slot.
        // Drop the container fill for those so the leftover space blends into the page rather
        // than framing the cover; for bottom-aligned grid slots the 4:3 placeholder drawable draws
        // its own subtle hairline card so missing covers never tower over 4:3 artwork.
        val hideContainerFill =
            useBottomAlignedPlaceholder ||
                (!cropped &&
                    ((data is Cover && data !is NullCover) ||
                        (data is CoverComposition && data.covers.covers.isNotEmpty())))
        updateImageFill(shapeAppearanceModel, hideContainerFill)

        // Dispose of any previous image request and load a new image.
        CoilUtils.dispose(image)
        imageLoader.enqueue(request.build())
        contentDescription = desc
    }

    private fun responsiveCornerRatio(size: Size): Float {
        if (uiSettings.cornerScale == CornerScale.NONE) {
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
        return (cornerRadius / minSize).coerceAtMost(0.5f)
    }

    private fun backgroundColor(): Int =
        context.getAttrColorCompat(MR.attr.colorSurface).defaultColor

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
            if (child == selectionBadge || (child == image && imageFillHidden) || !hasImageChild) {
                continue
            }
            child.background =
                if (child == playbackIndicator?.view) scrimFill(to) else shapeFill(to)
        }
        currentShapeAppearance = to
    }

    private fun shapeFill(to: ShapeAppearanceModel) =
        MaterialShapeDrawable().apply {
            fillColor = context.getColorCompat(R.color.sel_cover_bg)
            shapeAppearanceModel = to
        }

    private fun scrimFill(to: ShapeAppearanceModel) =
        MaterialShapeDrawable().apply {
            fillColor = ColorStateList.valueOf(0x73000000)
            shapeAppearanceModel = to
        }

    /** Hide or restore the image's container fill, keeping [updateShapeAppearance] in sync. */
    private fun updateImageFill(to: ShapeAppearanceModel, hidden: Boolean) {
        if (imageFillHidden == hidden) {
            return
        }
        imageFillHidden = hidden
        image.background = if (hidden) null else shapeFill(to)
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
            // Keep the icon square and centered even when the view is not 1:1 (ex. the 4:3
            // album header cover), otherwise circles get stretched into ellipses.
            val edge = iconSize ?: (min(bounds.width(), bounds.height()) / 2)
            val left = bounds.left + (bounds.width() - edge) / 2
            val top = bounds.top + (bounds.height() - edge) / 2
            inner.bounds.set(left, top, left + edge, top + edge)
            inner.draw(canvas)
        }

        // Required drawable overrides. Just forward to the wrapped drawable.

        override fun setAlpha(alpha: Int) {
            inner.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            inner.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * Quiet 4:3 bottom-aligned editorial placeholder for grid/discover cards so albums without art
     * align smoothly with neighboring 4:3 covers instead of towering as a stark 1:1 gray slab.
     */
    private class BottomAlignedPlaceholderDrawable(
        context: Context,
        inner: Drawable,
        @Px val iconSize: Int?,
        private val cornerRadius: Float,
    ) : Drawable() {
        private val inner: Drawable = (inner.constantState?.newDrawable() ?: inner).mutate()
        private val strokeWidthPx = 1f * context.resources.displayMetrics.density
        private val cardRect = RectF()
        private val fillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
            }
        private val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokeWidthPx
                color = context.getAttrColorCompat(MR.attr.colorOutlineVariant).defaultColor
            }

        init {
            val mutedOnSurface =
                ColorUtils.setAlphaComponent(
                    context.getAttrColorCompat(MR.attr.colorOnSurfaceVariant).defaultColor,
                    122,
                )
            DrawableCompat.setTint(this.inner, mutedOnSurface)
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val targetH = min(h, w * 0.75f)
            val halfStroke = strokeWidthPx / 2f
            val top = bounds.bottom - targetH
            cardRect.set(
                bounds.left + halfStroke,
                top + halfStroke,
                bounds.right - halfStroke,
                bounds.bottom - halfStroke,
            )
            val radius = cornerRadius.coerceAtMost(min(cardRect.width(), cardRect.height()) / 2f)
            canvas.drawRoundRect(cardRect, radius, radius, fillPaint)
            canvas.drawRoundRect(cardRect, radius, radius, strokePaint)

            val edge = iconSize ?: (min(cardRect.width(), cardRect.height()) * 0.36f).toInt()
            val iconLeft = (cardRect.centerX() - edge / 2f).toInt()
            val iconTop = (cardRect.centerY() - edge / 2f).toInt()
            inner.setBounds(iconLeft, iconTop, iconLeft + edge, iconTop + edge)
            inner.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
            inner.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
            inner.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * Centers artwork horizontally while pinning its bottom edge to the card baseline, so 4:3,
     * 16:9, 1:1, and even tall portrait covers all sit cleanly above grid titles without drifting
     * to the right edge like raw [ImageView.ScaleType.FIT_END].
     */
    private class BottomAlignedImageView(
        context: Context,
        attrs: AttributeSet?,
        private val onBoundsChanged: (RectF, Float, Float) -> Unit,
    ) : ImageView(context, attrs) {
        private val fitMatrix = Matrix()
        private val drawnBounds = RectF()

        init {
            scaleType = ScaleType.MATRIX
        }

        override fun setFrame(l: Int, t: Int, r: Int, b: Int): Boolean {
            val changed = super.setFrame(l, t, r, b)
            updateFitMatrix()
            return changed
        }

        override fun setImageDrawable(drawable: Drawable?) {
            if (drawable != null && drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                if (scaleType != ScaleType.MATRIX) {
                    scaleType = ScaleType.MATRIX
                }
            }
            super.setImageDrawable(drawable)
            updateFitMatrix()
        }

        private fun updateFitMatrix() {
            val d = drawable ?: return
            val vw = (width - paddingLeft - paddingRight).toFloat()
            val vh = (height - paddingTop - paddingBottom).toFloat()
            if (vw <= 0f || vh <= 0f) return
            val dw = d.intrinsicWidth.toFloat()
            val dh = d.intrinsicHeight.toFloat()
            if (dw <= 0f || dh <= 0f) {
                if (scaleType != ScaleType.FIT_XY) {
                    scaleType = ScaleType.FIT_XY
                }
                val placeholderH = min(vh, vw * 0.75f)
                val top = (vh - placeholderH).coerceAtLeast(0f)
                drawnBounds.set(0f, top, vw, vh)
                onBoundsChanged(drawnBounds, vw, vh)
                return
            }
            if (scaleType != ScaleType.MATRIX) {
                scaleType = ScaleType.MATRIX
            }
            val scale = min(vw / dw, vh / dh)
            val drawnW = dw * scale
            val drawnH = dh * scale
            val dx = ((vw - drawnW) * 0.5f).coerceAtLeast(0f)
            val dy = (vh - drawnH).coerceAtLeast(0f)
            fitMatrix.reset()
            fitMatrix.setScale(scale, scale)
            fitMatrix.postTranslate(dx, dy)
            imageMatrix = fitMatrix
            invalidate()
            drawnBounds.set(dx, dy, (dx + drawnW).coerceAtMost(vw), (dy + drawnH).coerceAtMost(vh))
            onBoundsChanged(drawnBounds, vw, vh)
        }
    }
}
