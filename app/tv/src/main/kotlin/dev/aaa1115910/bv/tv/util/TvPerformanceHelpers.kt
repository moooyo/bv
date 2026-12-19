package dev.aaa1115910.bv.tv.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import java.util.concurrent.ConcurrentHashMap

private val cachedVectorPainters = ConcurrentHashMap<Long, BitmapPainter>()
private val cachedTintedVectorBitmaps = ConcurrentHashMap<String, Bitmap>()
private val cachedCornerMasks = ConcurrentHashMap<Long, Array<Bitmap>>()

/**
 * Rasterizes a static vector drawable once per (resId, density, tintArgb) into a
 * pre-tinted [Bitmap] for zero-overhead native Canvas drawing inside video cards.
 */
@Composable
fun rememberCachedTintedVectorBitmap(@DrawableRes resId: Int, tintArgb: Int): Bitmap? {
    val context = LocalContext.current
    val density = LocalDensity.current
    val densityBits = java.lang.Float.floatToIntBits(density.density)
    val key = "$resId:$densityBits:$tintArgb"
    return remember(key) {
        cachedTintedVectorBitmaps[key] ?: ContextCompat.getDrawable(context, resId)?.mutate()?.let { drawable ->
            val width = drawable.intrinsicWidth.coerceAtLeast(1)
            val height = drawable.intrinsicHeight.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.colorFilter = PorterDuffColorFilter(tintArgb, PorterDuff.Mode.SRC_IN)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            cachedTintedVectorBitmaps.putIfAbsent(key, bitmap) ?: bitmap
        }
    }
}

/**
 * Returns 4 pre-baked anti-aliased inverse-corner [Bitmap] masks (TL, TR, BL, BR)
 * in [bgColorArgb] so unfocused card covers achieve crisp rounded corners while keeping
 * zero-copy HardwareBitmaps and avoiding per-card GPU clipRRect RenderNodes.
 */
fun getRoundedCornerMaskBitmaps(radiusPx: Int, bgColorArgb: Int): Array<Bitmap> {
    val r = radiusPx.coerceAtLeast(1)
    val key = (r.toLong() shl 32) or (bgColorArgb.toLong() and 0xffffffffL)
    cachedCornerMasks[key]?.let { return it }

    val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    val rf = r.toFloat()
    val centers = arrayOf(
        rf to rf,
        0f to rf,
        rf to 0f,
        0f to 0f
    )
    val masks = Array(4) { i ->
        val bmp = Bitmap.createBitmap(r, r, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(bgColorArgb)
        val (cx, cy) = centers[i]
        canvas.drawCircle(cx, cy, rf, clearPaint)
        bmp
    }
    return cachedCornerMasks.putIfAbsent(key, masks) ?: masks
}

/**
 * Rasterizes a static vector drawable once per (resId, density) and shares a
 * single [BitmapPainter] across all cards, avoiding per-item Compose VectorPainter
 * offscreen DrawCache textures and RenderTargets inside lazy grids.
 */
@Composable
fun rememberCachedVectorBitmapPainter(@DrawableRes resId: Int): Painter {
    val context = LocalContext.current
    val density = LocalDensity.current
    val densityKey = java.lang.Float.floatToIntBits(density.density)
    val cacheKey = (resId.toLong() shl 32) or (densityKey.toLong() and 0xffffffffL)
    val cached = remember(cacheKey) {
        cachedVectorPainters[cacheKey] ?: ContextCompat.getDrawable(context, resId)?.let { drawable ->
            val width = drawable.intrinsicWidth.coerceAtLeast(1)
            val height = drawable.intrinsicHeight.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            val painter = BitmapPainter(bitmap.asImageBitmap())
            cachedVectorPainters.putIfAbsent(cacheKey, painter) ?: painter
        }
    }
    return cached ?: painterResource(id = resId)
}

@OptIn(ExperimentalFoundationApi::class)
private val TvGridCacheWindow = LazyLayoutCacheWindow(
    // Keep ~2 rows ahead and >1 full row behind warm so neither downward nor upward
    // D-pad scrolling triggers synchronous row composition during the scroll animation.
    aheadFraction = 0.85f,
    behindFraction = 0.50f
)

/**
 * TV-tuned [LazyGridState] that prefetches one viewport ahead during idle frames
 * and keeps half a viewport behind warm, avoiding synchronous multi-card
 * composition spikes when pressing D-pad Down/Up to reveal new rows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberTvLazyGridState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0
): LazyGridState = rememberLazyGridState(
    cacheWindow = TvGridCacheWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset
)

/**
 * Keeps up to [maxCachedTabs] recently visited tabs composed so switching back
 * and forth between tabs is instant instead of destroying and recreating entire
 * [androidx.compose.foundation.lazy.grid.LazyVerticalGrid] trees.
 *
 * Inactive tabs are neither measured nor placed, so they incur zero draw calls
 * and cannot steal D-pad focus.
 */
@Composable
fun <T : Any> KeepAliveTabHost(
    currentTab: T,
    modifier: Modifier = Modifier,
    maxCachedTabs: Int = 4,
    content: @Composable (T) -> Unit
) {
    // Plain mutable list (not SnapshotStateList): currentTab already drives
    // recomposition, so mutating LRU order triggers zero extra recompositions.
    val cachedTabs = remember { ArrayList<T>(maxCachedTabs) }
    val existingIndex = cachedTabs.indexOf(currentTab)
    if (existingIndex < 0) {
        if (cachedTabs.size >= maxCachedTabs) {
            cachedTabs.removeAt(0)
        }
        cachedTabs.add(currentTab)
    } else if (existingIndex != cachedTabs.lastIndex) {
        cachedTabs.removeAt(existingIndex)
        cachedTabs.add(currentTab)
    }

    Layout(
        modifier = modifier,
        content = {
            cachedTabs.forEach { tab ->
                key(tab) {
                    androidx.compose.foundation.layout.Box(modifier = Modifier.layoutId(tab)) {
                        content(tab)
                    }
                }
            }
        }
    ) { measurables, constraints ->
        val activeMeasurable = measurables.firstOrNull { it.layoutId == currentTab }
        val placeable = activeMeasurable?.measure(constraints)
        val width = placeable?.width ?: constraints.minWidth
        val height = placeable?.height ?: constraints.minHeight
        layout(width, height) {
            placeable?.placeRelative(0, 0)
        }
    }
}
