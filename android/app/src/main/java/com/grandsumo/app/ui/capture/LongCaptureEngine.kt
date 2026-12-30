package com.grandsumo.app.ui.capture

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect as AndroidRect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.hasPendingLocalImageDecodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class CaptureMode {
    FULL_FROM_TOP,
    COUNT_FROM_TOP,
    COUNT_FROM_CURRENT,
    CURRENT_SCREEN_ONLY
}

interface CaptureScrollAdapter {
    val canScrollForward: Boolean
    val isAtTop: Boolean
    val firstVisibleIndex: Int?
    val lastVisibleIndex: Int?
    fun visibleItemBottomPx(index: Int): Int?
    fun visibleItemTopPx(index: Int): Int? = null
    fun savePosition(): Any
    suspend fun scrollToTop()
    suspend fun scrollToItem(index: Int, offset: Int = 0) {}
    suspend fun restorePosition(saved: Any)
    suspend fun scrollBy(px: Float): Float
}

private data class SavedLazyPos(val index: Int, val offset: Int)

private class LazyListCaptureAdapter(
    private val state: LazyListState
) : CaptureScrollAdapter {
    override val canScrollForward: Boolean
        get() = state.layoutInfo.totalItemsCount > 0 && state.canScrollForward
    override val isAtTop: Boolean
        get() = state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0
    override val firstVisibleIndex: Int get() = state.firstVisibleItemIndex
    override val lastVisibleIndex: Int?
        get() = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index

    override fun visibleItemBottomPx(index: Int): Int? {
        val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        return info.offset + info.size
    }

    override fun visibleItemTopPx(index: Int): Int? {
        return state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset
    }

    override fun savePosition(): Any = SavedLazyPos(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
    override suspend fun scrollToTop() {
        state.scrollToItem(0, 0)
    }

    override suspend fun scrollToItem(index: Int, offset: Int) {
        state.scrollToItem(index.coerceAtLeast(0), offset.coerceAtLeast(0))
    }

    override suspend fun restorePosition(saved: Any) {
        val pos = saved as? SavedLazyPos ?: return
        state.scrollToItem(pos.index, pos.offset)
    }

    override suspend fun scrollBy(px: Float): Float {
        if (!canScrollForward) return 0f
        val beforeIdx = state.firstVisibleItemIndex
        val beforeOff = state.firstVisibleItemScrollOffset
        val consumed = state.scrollBy(px)
        if (state.firstVisibleItemIndex == beforeIdx && state.firstVisibleItemScrollOffset == beforeOff) {
            return 0f
        }
        return consumed
    }
}

private class ScrollStateCaptureAdapter(
    private val state: ScrollState
) : CaptureScrollAdapter {
    // Compose initializes ScrollState.maxValue to Int.MAX_VALUE until .verticalScroll() measures it!
    private val isAttachedAndScrollable: Boolean
        get() = state.maxValue in 1 until Int.MAX_VALUE

    override val canScrollForward: Boolean
        get() = isAttachedAndScrollable && state.value < state.maxValue && state.canScrollForward
    override val isAtTop: Boolean get() = state.value == 0
    override val firstVisibleIndex: Int? get() = null
    override val lastVisibleIndex: Int? get() = null
    override fun visibleItemBottomPx(index: Int): Int? = null

    override fun savePosition(): Any = state.value
    override suspend fun scrollToTop() {
        if (isAttachedAndScrollable) {
            state.scrollTo(0)
        }
    }

    override suspend fun restorePosition(saved: Any) {
        if (isAttachedAndScrollable) {
            state.scrollTo((saved as Int).coerceIn(0, state.maxValue))
        }
    }

    override suspend fun scrollBy(px: Float): Float {
        if (!canScrollForward) return 0f
        val before = state.value
        state.scrollBy(px)
        return (state.value - before).toFloat().coerceAtLeast(0f)
    }
}

@Stable
class CaptureTarget(
    val id: Long,
    val titleProvider: () -> String,
    val adapter: CaptureScrollAdapter,
    val itemCountProvider: () -> Int,
    val loadedCountProvider: () -> Int,
    val alwaysFullProvider: () -> Boolean,
    val largeListThresholdProvider: () -> Int,
    val maxSelectableCountProvider: () -> Int,
    val countUnitProvider: () -> String,
    val countPresetsProvider: () -> List<Int>,
    val defaultCountProvider: () -> Int,
    val headerItemCountProvider: () -> Int,
    val itemsPerRowProvider: () -> Int,
    val ensureLoadedCountProvider: () -> (suspend (Int) -> Unit)?
) {
    @Volatile
    var viewportBoundsInRoot: Rect? = null
}

@Immutable
data class CapturePromptState(
    val target: CaptureTarget,
    val pageTitle: String,
    val totalCount: Int,
    val loadedCount: Int,
    val maxAllowedCount: Int,
    val unit: String,
    val presets: List<Int>,
    val defaultCount: Int,
    val isScrolledDown: Boolean,
    val currentStartItemOneBased: Int
)

@Immutable
data class CaptureProgressState(
    val frozenFrame: ImageBitmap,
    val currentStep: Int,
    val canStopEarly: Boolean,
    val statusText: String
)

@Immutable
data class CaptureResultToast(
    val id: Long,
    val message: String,
    val isError: Boolean = false,
    val savedUri: Uri? = null,
    val mimeType: String = "image/png"
)

private val nextCaptureTargetId = AtomicLong(1L)
private val nextCaptureToastId = AtomicLong(1L)

@Stable
class LongCaptureController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val targets = mutableListOf<CaptureTarget>()

    @Volatile
    private var hostBoundsInRoot: Rect? = null

    @Volatile
    private var screenLayer: GraphicsLayer? = null

    @Volatile
    private var stopEarlyRequested = false

    private var activeJob: Job? = null

    var isCapturing by mutableStateOf(false)
        private set

    /** True only during an active capture so normal browsing pays zero offscreen GraphicsLayer overhead. */
    var isRecordingLayer by mutableStateOf(false)
        private set

    var progress by mutableStateOf<CaptureProgressState?>(null)
        private set

    var pendingPrompt by mutableStateOf<CapturePromptState?>(null)
        private set

    var resultToast by mutableStateOf<CaptureResultToast?>(null)
        private set

    fun bindHost(layer: GraphicsLayer, bounds: Rect?) {
        screenLayer = layer
        if (bounds != null && bounds.width > 0f && bounds.height > 0f) {
            hostBoundsInRoot = bounds
        }
    }

    fun registerTarget(target: CaptureTarget) {
        targets.removeAll { it.id == target.id }
        targets.add(target)
    }

    fun unregisterTarget(target: CaptureTarget) {
        targets.removeAll { it.id == target.id }
    }

    fun dismissPrompt() {
        pendingPrompt = null
    }

    fun dismissResultToast() {
        resultToast = null
    }

    fun requestStopEarly() {
        stopEarlyRequested = true
    }

    fun cancelCapture() {
        activeJob?.cancel()
        activeJob = null
    }

    fun requestCapture() {
        if (isCapturing || activeJob?.isActive == true) return
        resultToast = null
        val target = targets.lastOrNull()
        if (target == null) {
            startCapture(target = null, mode = CaptureMode.CURRENT_SCREEN_ONLY, requestedCount = null)
            return
        }
        val alwaysFull = target.alwaysFullProvider()
        val totalCount = target.itemCountProvider()
        val loadedCount = target.loadedCountProvider().coerceAtMost(totalCount.coerceAtLeast(0))
        val threshold = target.largeListThresholdProvider()
        if (!alwaysFull && totalCount > threshold) {
            val maxSelectable = target.maxSelectableCountProvider().coerceAtLeast(1)
            val maxAllowed = min(totalCount, maxSelectable)
            val rawPresets = target.countPresetsProvider()
            val validPresets = rawPresets.filter { it < maxAllowed }
            val defaultChoice = target.defaultCountProvider().let { def ->
                when {
                    def in validPresets -> def
                    totalCount <= maxAllowed -> totalCount
                    validPresets.isNotEmpty() -> validPresets.last()
                    else -> maxAllowed
                }
            }
            val headerCnt = target.headerItemCountProvider().coerceAtLeast(0)
            val perRow = target.itemsPerRowProvider().coerceAtLeast(1)
            val firstVis = (target.adapter.firstVisibleIndex ?: headerCnt).coerceAtLeast(headerCnt)
            val currentStart = (((firstVis - headerCnt) * perRow) + 1).coerceIn(1, totalCount)

            pendingPrompt = CapturePromptState(
                target = target,
                pageTitle = target.titleProvider(),
                totalCount = totalCount,
                loadedCount = loadedCount,
                maxAllowedCount = maxAllowed,
                unit = target.countUnitProvider(),
                presets = validPresets,
                defaultCount = defaultChoice,
                isScrolledDown = !target.adapter.isAtTop && currentStart > 1,
                currentStartItemOneBased = currentStart
            )
            return
        }
        startCapture(target = target, mode = CaptureMode.FULL_FROM_TOP, requestedCount = null)
    }

    fun confirmPrompt(mode: CaptureMode, selectedCount: Int? = null) {
        val prompt = pendingPrompt ?: return
        pendingPrompt = null
        val safeCount = when (mode) {
            CaptureMode.FULL_FROM_TOP, CaptureMode.CURRENT_SCREEN_ONLY -> null
            else -> selectedCount?.coerceIn(1, prompt.maxAllowedCount)
        }
        startCapture(target = prompt.target, mode = mode, requestedCount = safeCount)
    }

    private fun startCapture(target: CaptureTarget?, mode: CaptureMode, requestedCount: Int?) {
        if (isCapturing || activeJob?.isActive == true) return
        val layer = screenLayer ?: return
        stopEarlyRequested = false
        activeJob = scope.launch(Dispatchers.Main) {
            runCapturePipeline(layer, target, mode, requestedCount)
        }
    }

    private suspend fun waitForImagesAndFrame() {
        withFrameNanos { }
        withFrameNanos { }
        var waitedMs = 0
        while (hasPendingLocalImageDecodes() && waitedMs < 360) {
            delay(16)
            waitedMs += 16
        }
        withFrameNanos { }
    }

    private fun ensureSoftwareBitmap(raw: Bitmap): Bitmap {
        if (raw.config != Bitmap.Config.HARDWARE) return raw
        val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
        raw.recycle()
        return copy
    }

    private suspend fun runCapturePipeline(
        layer: GraphicsLayer,
        target: CaptureTarget?,
        mode: CaptureMode,
        requestedCount: Int?
    ) {
        val strips = mutableListOf<Bitmap>()
        var firstRawRef: Bitmap? = null
        var bottomChromeStrip: Bitmap? = null
        var leftEdgeStrip: Bitmap? = null
        var savedPosition: Any? = null
        var shouldRestoreScroll = false
        try {
            // Enable offscreen GraphicsLayer recording on-demand for 2 frames so the initial freeze frame is populated
            isRecordingLayer = true
            withFrameNanos { }
            withFrameNanos { }
            // Freeze current viewport immediately so screen stays 100% still to the user's eye
            val frozenImg = layer.toImageBitmap()
            val canStop = mode != CaptureMode.CURRENT_SCREEN_ONLY && target != null
            progress = CaptureProgressState(
                frozenFrame = frozenImg,
                currentStep = 1,
                canStopEarly = canStop,
                statusText = "画像を作成中…"
            )
            isCapturing = true
            // Let LocalIsCapturing hide FABs, pause infinite scroll, and apply capture-only layouts (e.g. multi-row Home Sanyaku)
            withFrameNanos { }
            withFrameNanos { }

            val title = target?.titleProvider()?.ifBlank { null } ?: "画面"
            val hostBounds = hostBoundsInRoot
            val vpBounds = target?.viewportBoundsInRoot

            val canScrollStitch = target != null &&
                mode != CaptureMode.CURRENT_SCREEN_ONLY &&
                hostBounds != null &&
                vpBounds != null &&
                vpBounds.height >= 120f

            var truncationFooter: String? = null

            if (!canScrollStitch) {
                waitForImagesAndFrame()
                val raw = ensureSoftwareBitmap(layer.toImageBitmap().asAndroidBitmap())
                val outW = chooseTargetWidth(raw.width, raw.height)
                strips.add(scaleBitmapIfNeeded(raw, outW))
            } else {
                val nonNullTarget = target!!
                val nonNullHost = hostBounds!!
                val nonNullVp = vpBounds!!

                val isCountMode = (mode == CaptureMode.COUNT_FROM_TOP || mode == CaptureMode.COUNT_FROM_CURRENT) &&
                    requestedCount != null && requestedCount > 0 &&
                    nonNullTarget.adapter.firstVisibleIndex != null

                val totalCount = nonNullTarget.itemCountProvider()
                val unit = nonNullTarget.countUnitProvider()
                val headerCnt = nonNullTarget.headerItemCountProvider().coerceAtLeast(0)
                val perRow = nonNullTarget.itemsPerRowProvider().coerceAtLeast(1)

                savedPosition = nonNullTarget.adapter.savePosition()
                shouldRestoreScroll = true

                // Compute exact start/end item bounds for count-limited capture
                val startRowIdx = if (mode == CaptureMode.COUNT_FROM_CURRENT) {
                    (nonNullTarget.adapter.firstVisibleIndex ?: headerCnt).coerceAtLeast(headerCnt)
                } else {
                    headerCnt
                }
                val startItemZeroBased = if (mode == CaptureMode.COUNT_FROM_CURRENT) {
                    ((startRowIdx - headerCnt) * perRow).coerceIn(0, (totalCount - 1).coerceAtLeast(0))
                } else {
                    0
                }
                val endItemExclusive = if (isCountMode && totalCount > 0) {
                    min(totalCount, startItemZeroBased + requestedCount!!)
                } else {
                    totalCount
                }
                val plannedItems = (endItemExclusive - startItemZeroBased).coerceAtLeast(1)
                val targetLastRowIdx = if (isCountMode && totalCount > 0) {
                    val rowSpan = (plannedItems + perRow - 1) / perRow
                    startRowIdx + rowSpan - 1
                } else {
                    null
                }

                // If paginated list (e.g. SearchScreen) needs more items than currently loaded (e.g. filtered 81..100), load exact batch first
                val neededToLoad = if (isCountMode) endItemExclusive else totalCount
                if (neededToLoad > nonNullTarget.loadedCountProvider()) {
                    val preloader = nonNullTarget.ensureLoadedCountProvider()
                    if (preloader != null) {
                        progress = progress?.copy(statusText = "データを準備中…")
                        preloader.invoke(neededToLoad)
                        withFrameNanos { }
                    }
                }

                if (mode == CaptureMode.FULL_FROM_TOP || mode == CaptureMode.COUNT_FROM_TOP) {
                    nonNullTarget.adapter.scrollToTop()
                } else if (mode == CaptureMode.COUNT_FROM_CURRENT) {
                    // Align first visible item to offset 0 so the top card of Slice 0 is never sliced in half
                    nonNullTarget.adapter.scrollToItem(startRowIdx, 0)
                }
                waitForImagesAndFrame()

                val firstLayerImg = layer.toImageBitmap()
                val firstRaw = withContext(Dispatchers.Default) {
                    ensureSoftwareBitmap(firstLayerImg.asAndroidBitmap()).also { firstRawRef = it }
                }
                val hostW = firstRaw.width
                val hostH = firstRaw.height

                // Map root coordinates into layer bitmap pixel coordinates
                val sx = if (nonNullHost.width > 0f) hostW / nonNullHost.width else 1f
                val sy = if (nonNullHost.height > 0f) hostH / nonNullHost.height else 1f
                val vpLeft = ((nonNullVp.left - nonNullHost.left) * sx).roundToInt().coerceIn(0, hostW)
                val vpTop = ((nonNullVp.top - nonNullHost.top) * sy).roundToInt().coerceIn(0, hostH)
                val vpBottom = ((nonNullVp.bottom - nonNullHost.top) * sy).roundToInt().coerceIn(vpTop, hostH)
                val vpHeight = vpBottom - vpTop
                val bottomPadPx = (10f * sy).roundToInt().coerceAtLeast(6)

                val outW = chooseTargetWidth(hostW, hostH)
                val outScale = outW.toFloat() / hostW.toFloat()

                if (vpHeight < 100) {
                    withContext(Dispatchers.Default) {
                        val scaled = scaleBitmapIfNeeded(firstRaw, outW)
                        firstRawRef = null
                        strips.add(scaled)
                    }
                } else {
                    // Preserve the clean bottom bar chrome ([vpBottom..hostH]) & left edge strip off the Main thread;
                    // assign directly to tracked vars so cancellation/OOM mid-block always recycles in outer finally.
                    val bottomBarSrcH = (hostH - vpBottom).coerceAtLeast(0)
                    val hasLeftChrome = vpLeft > 16
                    val scaledVpLeft = (vpLeft * outScale).roundToInt().coerceIn(0, outW)
                    withContext(Dispatchers.Default) {
                        if (bottomBarSrcH >= 8) {
                            val frozenCopy = frozenImg.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
                            if (frozenCopy != null) {
                                try {
                                    val barOutH = (bottomBarSrcH * outScale).roundToInt().coerceAtLeast(1)
                                    val barBmp = Bitmap.createBitmap(outW, barOutH, Bitmap.Config.ARGB_8888)
                                    bottomChromeStrip = barBmp
                                    Canvas(barBmp).drawBitmap(
                                        frozenCopy,
                                        AndroidRect(0, vpBottom.coerceIn(0, frozenCopy.height - 1), frozenCopy.width, frozenCopy.height),
                                        AndroidRect(0, 0, outW, barOutH),
                                        SCALE_PAINT
                                    )
                                } finally {
                                    if (!frozenCopy.isRecycled) frozenCopy.recycle()
                                }
                            }
                        }
                        if (hasLeftChrome && scaledVpLeft > 0 && vpBottom > 4) {
                            // Build a clean 1px-tall horizontal background cross-section of the left chrome
                            // using 7 evenly-spaced rows strictly inside [vpTop, vpBottom - 1]
                            // so no localized sidebar card (e.g. HeroStatsBar) or nav-bar gutter contaminates Slices 1..N.
                            val minY = vpTop.coerceIn(0, hostH - 1)
                            val maxY = (vpBottom - 1).coerceIn(minY, hostH - 1)
                            val spanY = (maxY - minY).coerceAtLeast(0)
                            val sampleYs = intArrayOf(
                                (minY + (spanY * 0.02f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.16f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.32f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.48f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.64f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.80f).roundToInt()).coerceIn(minY, maxY),
                                (minY + (spanY * 0.96f).roundToInt()).coerceIn(minY, maxY)
                            )
                            val srcLeftW = vpLeft.coerceIn(1, hostW)
                            val cleanSrcStrip = Bitmap.createBitmap(srcLeftW, 1, Bitmap.Config.ARGB_8888)
                            try {
                                val rowBufs = Array(sampleYs.size) { IntArray(srcLeftW) }
                                for (r in sampleYs.indices) {
                                    firstRaw.getPixels(rowBufs[r], 0, srcLeftW, 0, sampleYs[r], srcLeftW, 1)
                                }
                                val outRow = IntArray(srcLeftW)
                                for (x in 0 until srcLeftW) {
                                    val c0 = rowBufs[0][x]
                                    var bestColor = c0
                                    var bestCount = 0
                                    for (i in rowBufs.indices) {
                                        val ci = rowBufs[i][x]
                                        var cnt = 0
                                        for (j in rowBufs.indices) {
                                            if (rowBufs[j][x] == ci) cnt++
                                        }
                                        if (cnt > bestCount) {
                                            bestCount = cnt
                                            bestColor = ci
                                        }
                                    }
                                    outRow[x] = bestColor
                                }
                                cleanSrcStrip.setPixels(outRow, 0, srcLeftW, 0, 0, srcLeftW, 1)
                                val edgeBmp = Bitmap.createBitmap(scaledVpLeft, 1, Bitmap.Config.ARGB_8888)
                                leftEdgeStrip = edgeBmp
                                Canvas(edgeBmp).drawBitmap(
                                    cleanSrcStrip,
                                    AndroidRect(0, 0, srcLeftW, 1),
                                    AndroidRect(0, 0, scaledVpLeft, 1),
                                    SCALE_PAINT
                                )
                            } finally {
                                if (!cleanSrcStrip.isRecycled) cleanSrcStrip.recycle()
                            }
                        }
                    }

                    // Check if the entire requested item range already fits inside Slice 0
                    val firstTargetBottomLayout = targetLastRowIdx?.let { nonNullTarget.adapter.visibleItemBottomPx(it) }
                    val finishedOnFirstSlice = firstTargetBottomLayout != null &&
                        firstTargetBottomLayout <= nonNullVp.height.roundToInt()

                    val firstSliceSrcH = if (finishedOnFirstSlice) {
                        val nextTop = targetLastRowIdx?.let { nonNullTarget.adapter.visibleItemTopPx(it + 1) }
                        val safePad = if (nextTop != null) {
                            (((nextTop - firstTargetBottomLayout!!).coerceAtLeast(0)) * sy).roundToInt().coerceAtMost(bottomPadPx)
                        } else {
                            bottomPadPx
                        }
                        (vpTop + (firstTargetBottomLayout!! * sy).roundToInt() + safePad)
                            .coerceIn(vpTop + 1, vpBottom)
                    } else {
                        vpBottom.coerceIn(1, hostH)
                    }
                    val firstSliceOutH = (firstSliceSrcH * outScale).roundToInt().coerceAtLeast(1)
                    withContext(Dispatchers.Default) {
                        val strip0 = Bitmap.createBitmap(outW, firstSliceOutH, Bitmap.Config.ARGB_8888)
                        strips.add(strip0)
                        Canvas(strip0).drawBitmap(
                            firstRaw,
                            AndroidRect(0, 0, hostW, firstSliceSrcH),
                            AndroidRect(0, 0, outW, firstSliceOutH),
                            SCALE_PAINT
                        )
                        firstRaw.recycle()
                        firstRawRef = null
                    }

                    var totalOutHeight = firstSliceOutH
                    // Cap pre-stitch strips to ~1.15x MAX_TOTAL_OUTPUT_PIXELS so peak RAM (strips + stitched) stays safely bounded on mid-range devices
                    val pixelBudgetMaxH = ((MAX_TOTAL_OUTPUT_PIXELS * 1.15) / outW.coerceAtLeast(1)).toInt().coerceAtLeast(8_000)
                    val maxOutHeight = min(MAX_FULL_OUTPUT_HEIGHT_PX, pixelBudgetMaxH)
                    val maxSteps = 80
                    var step = 0
                    var fractionalCarry = 0f
                    val stepDeltaPx = (nonNullVp.height * 0.85f).coerceAtLeast(120f)
                    var reachedTargetItemCleanly = finishedOnFirstSlice

                    while (
                        !reachedTargetItemCleanly &&
                        nonNullTarget.adapter.canScrollForward &&
                        !stopEarlyRequested &&
                        step < maxSteps &&
                        totalOutHeight < maxOutHeight
                    ) {
                        // If target last item is already partially visible at bottom, scroll ONLY the exact pixels to finish it
                        val preBottom = targetLastRowIdx?.let { nonNullTarget.adapter.visibleItemBottomPx(it) }
                        if (preBottom != null && preBottom <= nonNullVp.height.roundToInt()) {
                            reachedTargetItemCleanly = true
                            break
                        }
                        if (targetLastRowIdx != null && (nonNullTarget.adapter.firstVisibleIndex ?: 0) > targetLastRowIdx) {
                            reachedTargetItemCleanly = true
                            break
                        }

                        step++
                        val statusMsg = if (isCountMode) {
                            val lastVis = nonNullTarget.adapter.lastVisibleIndex ?: startRowIdx
                            val reachedSoFar = (((lastVis - headerCnt + 1) * perRow) - startItemZeroBased)
                                .coerceIn(1, plannedItems)
                            "画像を作成中… ${reachedSoFar}/${plannedItems}${unit}"
                        } else {
                            val approxScreen = (totalOutHeight.toFloat() / (vpHeight * outScale).coerceAtLeast(1f))
                                .roundToInt().coerceAtLeast(1)
                            "画像を作成中… ${approxScreen + 1}画面目"
                        }
                        progress = progress?.copy(currentStep = step + 1, statusText = statusMsg)

                        val desiredScrollPx = if (preBottom != null) {
                            (preBottom - nonNullVp.height + 14f).coerceIn(2f, stepDeltaPx)
                        } else {
                            stepDeltaPx
                        }

                        val consumed = nonNullTarget.adapter.scrollBy(desiredScrollPx)
                        if (consumed <= 1.5f) break

                        val exactAdvance = consumed * sy + fractionalCarry
                        val advPx = exactAdvance.roundToInt().coerceIn(1, vpHeight)
                        fractionalCarry = exactAdvance - advPx

                        waitForImagesAndFrame()
                        val frameLayerImg = layer.toImageBitmap()
                        val srcTop = (vpBottom - advPx).coerceIn(0, hostH - 1)

                        // Check if target last item is now fully inside viewport -> crop right at its bottom border!
                        val postBottom = targetLastRowIdx?.let { nonNullTarget.adapter.visibleItemBottomPx(it) }
                        val targetFitsNow = postBottom != null && postBottom <= nonNullVp.height.roundToInt()
                        val srcBottom = if (targetFitsNow) {
                            reachedTargetItemCleanly = true
                            val nextTop = targetLastRowIdx?.let { nonNullTarget.adapter.visibleItemTopPx(it + 1) }
                            val safePad = if (nextTop != null) {
                                (((nextTop - postBottom!!).coerceAtLeast(0)) * sy).roundToInt().coerceAtMost(bottomPadPx)
                            } else {
                                bottomPadPx
                            }
                            (vpTop + (postBottom!! * sy).roundToInt() + safePad)
                                .coerceIn(srcTop + 1, vpBottom)
                        } else {
                            vpBottom.coerceIn(srcTop + 1, hostH)
                        }

                        val actualSrcH = (srcBottom - srcTop).coerceAtLeast(1)
                        val stripOutH = (actualSrcH * outScale).roundToInt().coerceAtLeast(1)
                        val edgeRef = leftEdgeStrip
                        withContext(Dispatchers.Default) {
                            val frameRaw = ensureSoftwareBitmap(frameLayerImg.asAndroidBitmap())
                            try {
                                val outStrip = Bitmap.createBitmap(outW, stripOutH, Bitmap.Config.ARGB_8888)
                                strips.add(outStrip)
                                val c = Canvas(outStrip)
                                if (hasLeftChrome && scaledVpLeft > 0) {
                                    if (edgeRef != null && !edgeRef.isRecycled) {
                                        c.drawBitmap(
                                            edgeRef,
                                            AndroidRect(0, 0, edgeRef.width, edgeRef.height),
                                            AndroidRect(0, 0, scaledVpLeft, stripOutH),
                                            SCALE_PAINT
                                        )
                                    } else {
                                        val bgPaint = Paint().apply { color = SumoColors.CardBg.toArgb() }
                                        c.drawRect(0f, 0f, scaledVpLeft.toFloat(), stripOutH.toFloat(), bgPaint)
                                    }
                                    c.drawBitmap(
                                        frameRaw,
                                        AndroidRect(vpLeft, srcTop, hostW, srcBottom),
                                        AndroidRect(scaledVpLeft, 0, outW, stripOutH),
                                        SCALE_PAINT
                                    )
                                } else {
                                    c.drawBitmap(
                                        frameRaw,
                                        AndroidRect(0, srcTop, hostW, srcBottom),
                                        AndroidRect(0, 0, outW, stripOutH),
                                        SCALE_PAINT
                                    )
                                }
                            } finally {
                                if (!frameRaw.isRecycled) frameRaw.recycle()
                            }
                        }
                        totalOutHeight += stripOutH
                    }

                    // Build exact, truthful truncation footer ONLY when a large list was partially captured
                    if (totalCount > 0 && (isCountMode || stopEarlyRequested || nonNullTarget.adapter.canScrollForward)) {
                        val rangeStart = startItemZeroBased + 1
                        val actualEnd = when {
                            stopEarlyRequested -> {
                                val lastVis = nonNullTarget.adapter.lastVisibleIndex ?: startRowIdx
                                (((lastVis - headerCnt + 1) * perRow).coerceIn(rangeStart, totalCount))
                            }
                            isCountMode -> {
                                if (reachedTargetItemCleanly) {
                                    endItemExclusive.coerceIn(rangeStart, totalCount)
                                } else {
                                    val lastVis = nonNullTarget.adapter.lastVisibleIndex
                                    if (lastVis != null) {
                                        (((lastVis - headerCnt + 1) * perRow).coerceIn(rangeStart, endItemExclusive))
                                    } else {
                                        endItemExclusive.coerceIn(rangeStart, totalCount)
                                    }
                                }
                            }
                            else -> {
                                val lastVis = nonNullTarget.adapter.lastVisibleIndex
                                if (nonNullTarget.adapter.canScrollForward && lastVis != null) {
                                    (((lastVis - headerCnt + 1) * perRow).coerceIn(rangeStart, (totalCount - 1).coerceAtLeast(rangeStart)))
                                } else {
                                    totalCount
                                }
                            }
                        }
                        val isPartial = rangeStart > 1 || actualEnd < totalCount || stopEarlyRequested
                        if (isPartial) {
                            truncationFooter = if (stopEarlyRequested) {
                                "※ 全${formatNumber(totalCount)}${unit}中 ${formatNumber(rangeStart)}〜${formatNumber(actualEnd)}${unit}を収録（途中保存）"
                            } else {
                                "※ 全${formatNumber(totalCount)}${unit}中 ${formatNumber(rangeStart)}〜${formatNumber(actualEnd)}${unit}を収録"
                            }
                        }
                    }
                }
            }

            // Restore user's original scroll position BEHIND the freeze frame so there is zero visual jump
            if (shouldRestoreScroll && target != null && savedPosition != null) {
                shouldRestoreScroll = false
                try {
                    target.adapter.restorePosition(savedPosition)
                    withFrameNanos { }
                } catch (_: Throwable) {
                }
            }

            val savingText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "アルバムに保存中…" else "画像を保存中…"
            progress = progress?.copy(canStopEarly = false, statusText = savingText)
            leftEdgeStrip?.let { if (!it.isRecycled) it.recycle() }
            leftEdgeStrip = null

            val saved = withContext(Dispatchers.Default) {
                stitchAndSave(
                    context = context,
                    strips = strips,
                    bottomChromeStrip = bottomChromeStrip,
                    pageTitle = title,
                    truncationFooter = truncationFooter
                )
            }
            bottomChromeStrip = null

            val savedMsg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "画像を保存しました（${saved.width}×${saved.height}）"
            } else {
                "アプリ内に保存しました（${saved.width}×${saved.height}）"
            }
            resultToast = CaptureResultToast(
                id = nextCaptureToastId.getAndIncrement(),
                message = savedMsg,
                isError = false,
                savedUri = saved.uri,
                mimeType = saved.mimeType
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            resultToast = CaptureResultToast(
                id = nextCaptureToastId.getAndIncrement(),
                message = "メモリ不足のため保存できませんでした（件数を減らしてお試しください）",
                isError = true
            )
        } catch (t: Throwable) {
            resultToast = CaptureResultToast(
                id = nextCaptureToastId.getAndIncrement(),
                message = "保存に失敗しました: ${t.message?.take(36) ?: "不明なエラー"}",
                isError = true
            )
        } finally {
            firstRawRef?.let { if (!it.isRecycled) it.recycle() }
            firstRawRef = null
            strips.forEach { if (!it.isRecycled) it.recycle() }
            strips.clear()
            bottomChromeStrip?.let { if (!it.isRecycled) it.recycle() }
            bottomChromeStrip = null
            leftEdgeStrip?.let { if (!it.isRecycled) it.recycle() }
            leftEdgeStrip = null
            if (shouldRestoreScroll && target != null && savedPosition != null) {
                try {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        target.adapter.restorePosition(savedPosition)
                    }
                } catch (_: Throwable) {
                }
            }
            isCapturing = false
            isRecordingLayer = false
            progress = null
            stopEarlyRequested = false
        }
    }

    fun openSavedImage(toast: CaptureResultToast) {
        val uri = toast.savedUri ?: return
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, toast.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    fun shareSavedImage(toast: CaptureResultToast) {
        val uri = toast.savedUri ?: return
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = toast.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "画像を共有").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
        } catch (_: Throwable) {
        }
    }

    private fun chooseTargetWidth(srcW: Int, srcH: Int): Int {
        val cap = if (srcW > srcH) MAX_LANDSCAPE_WIDTH_PX else MAX_PORTRAIT_WIDTH_PX
        return min(srcW, cap).coerceAtLeast(360)
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, targetWidth: Int): Bitmap {
        if (src.width <= targetWidth) return src
        val ratio = targetWidth.toFloat() / src.width.toFloat()
        val targetHeight = (src.height * ratio).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            src,
            AndroidRect(0, 0, src.width, src.height),
            AndroidRect(0, 0, targetWidth, targetHeight),
            SCALE_PAINT
        )
        src.recycle()
        return out
    }

    private data class SavedImageMeta(
        val uri: Uri?,
        val mimeType: String,
        val width: Int,
        val height: Int
    )

    private fun stitchAndSave(
        context: Context,
        strips: MutableList<Bitmap>,
        bottomChromeStrip: Bitmap?,
        pageTitle: String,
        truncationFooter: String?
    ): SavedImageMeta {
        if (strips.isEmpty()) error("描画データがありません")

        val baseW = strips.first().width
        val rawContentH = strips.sumOf { it.height }
        val footerRawH = if (truncationFooter != null) (baseW * 0.068f).roundToInt().coerceIn(56, 88) else 0
        val bottomBarRawH = bottomChromeStrip?.height ?: 0
        val rawTotalH = rawContentH + footerRawH + bottomBarRawH

        // Keep stitched bitmap safely inside a 22M-pixel (~88 MB ARGB_8888) ceiling so even 200-row Banzuke never OOMs
        val totalPixels = baseW.toLong() * rawTotalH.toLong()
        val downscale = if (totalPixels > MAX_TOTAL_OUTPUT_PIXELS) {
            sqrt(MAX_TOTAL_OUTPUT_PIXELS.toDouble() / totalPixels.toDouble()).toFloat().coerceIn(0.45f, 1f)
        } else {
            1f
        }
        val finalW = (baseW * downscale).roundToInt().coerceAtLeast(360)
        val finalContentH = (rawContentH * downscale).roundToInt().coerceAtLeast(1)
        val finalFooterH = (footerRawH * downscale).roundToInt()
        val finalBottomBarH = (bottomBarRawH * downscale).roundToInt()
        val finalH = finalContentH + finalFooterH + finalBottomBarH

        val stitched = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(stitched)
            canvas.drawColor(SumoColors.Page.toArgb())

            var yCursor = 0f
            for (i in strips.indices) {
                val s = strips[i]
                val dstH = s.height * downscale
                val dstTop = yCursor.roundToInt()
                val dstBottom = (yCursor + dstH).roundToInt().coerceAtMost(finalContentH)
                if (dstBottom > dstTop) {
                    canvas.drawBitmap(
                        s,
                        AndroidRect(0, 0, s.width, s.height),
                        AndroidRect(0, dstTop, finalW, dstBottom),
                        SCALE_PAINT
                    )
                }
                yCursor += dstH
                if (!s.isRecycled) s.recycle()
            }
            strips.clear()

            // Subtle truncation note ONLY when a large list was intentionally truncated (zero watermark on full pages!)
            if (truncationFooter != null && finalFooterH > 0) {
                val topY = finalContentH.toFloat()
                val footerBottomY = (finalContentH + finalFooterH).toFloat()
                val bgPaint = Paint().apply {
                    color = SumoColors.TableHeader.toArgb()
                    style = Paint.Style.FILL
                }
                canvas.drawRect(0f, topY, finalW.toFloat(), footerBottomY, bgPaint)

                val linePaint = Paint().apply {
                    color = SumoColors.TableBorder.toArgb()
                    strokeWidth = (1.5f * downscale).coerceAtLeast(1f)
                }
                canvas.drawLine(0f, topY, finalW.toFloat(), topY, linePaint)

                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = SumoColors.MutedText.toArgb()
                    textSize = (finalFooterH * 0.38f).coerceIn(20f, 34f)
                    textAlign = Paint.Align.CENTER
                }
                val fm = textPaint.fontMetrics
                val textY = topY + finalFooterH / 2f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(truncationFooter, finalW / 2f, textY, textPaint)
            }

            // Append the clean bottom navigation bar chrome at the very bottom for a complete app page look
            if (bottomChromeStrip != null && !bottomChromeStrip.isRecycled && finalBottomBarH > 0) {
                val barTop = finalContentH + finalFooterH
                canvas.drawBitmap(
                    bottomChromeStrip,
                    AndroidRect(0, 0, bottomChromeStrip.width, bottomChromeStrip.height),
                    AndroidRect(0, barTop, finalW, finalH),
                    SCALE_PAINT
                )
                bottomChromeStrip.recycle()
            }

            // Crisp PNG for normal pages, high-quality JPEG(92) for very tall images (prevents messaging app blur)
            val useJpeg = finalH > 8_000
            val mime = if (useJpeg) "image/jpeg" else "image/png"
            val ext = if (useJpeg) "jpg" else "png"
            val compressFmt = if (useJpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            val quality = if (useJpeg) 92 else 100

            val safeTitle = sanitizeFilePart(pageTitle)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val displayName = "GrandSumo_${safeTitle}_$stamp.$ext"

            val savedUri = writeBitmapToGallery(context, stitched, displayName, mime, compressFmt, quality)
            return SavedImageMeta(uri = savedUri, mimeType = mime, width = finalW, height = finalH)
        } finally {
            if (!stitched.isRecycled) stitched.recycle()
        }
    }

    private fun writeBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        mimeType: String,
        format: Bitmap.CompressFormat,
        quality: Int
    ): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/GrandSumo")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("アルバムへの保存先を作成できませんでした")
            try {
                resolver.openOutputStream(uri)?.use { rawOs ->
                    BufferedOutputStream(rawOs, 64 * 1024).use { os ->
                        if (!bitmap.compress(format, quality, os)) {
                            error("画像のエンコードに失敗しました")
                        }
                        os.flush()
                    }
                } ?: error("出力ストリームを開けませんでした")
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                return uri
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                "GrandSumo"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, displayName)
            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { fos ->
                if (!bitmap.compress(format, quality, fos)) {
                    error("画像のエンコードに失敗しました")
                }
                fos.flush()
            }
            return runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            }.getOrNull()
        }
    }

    private fun sanitizeFilePart(raw: String): String {
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
            .trim('_')
            .take(28)
        return cleaned.ifBlank { "page" }
    }

    private fun formatNumber(n: Int): String = String.format(Locale.US, "%,d", n)

    companion object {
        val DEFAULT_COUNT_PRESETS = listOf(20, 50, 100)
        val RANKING_COUNT_PRESETS = listOf(10, 20, 30, 50)
        val TALL_CARD_COUNT_PRESETS = listOf(10, 20, 30)

        private const val MAX_PORTRAIT_WIDTH_PX = 1080
        private const val MAX_LANDSCAPE_WIDTH_PX = 1360
        private const val MAX_FULL_OUTPUT_HEIGHT_PX = 42_000
        private const val MAX_TOTAL_OUTPUT_PIXELS = 22_000_000L
        private val SCALE_PAINT = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    }
}

val LocalLongCaptureController = compositionLocalOf<LongCaptureController?> { null }

/**
 * Registers a LazyColumn viewport with the app-wide LongCaptureController.
 * Attach `.captureViewport(target)` to the LazyColumn (or its immediate viewport wrapper).
 */
@Composable
fun rememberLazyCaptureTarget(
    listState: LazyListState,
    title: String,
    itemCount: Int = 0,
    loadedCount: Int = itemCount,
    alwaysFull: Boolean = true,
    largeListThreshold: Int = 80,
    maxSelectableCount: Int = 150,
    countUnit: String = "件",
    countPresets: List<Int> = LongCaptureController.DEFAULT_COUNT_PRESETS,
    defaultCount: Int = 80,
    headerItemCount: Int = 0,
    itemsPerRow: Int = 1,
    ensureLoadedCount: (suspend (Int) -> Unit)? = null
): CaptureTarget {
    val controller = LocalLongCaptureController.current
    val titleState by rememberUpdatedState(title)
    val itemCountState by rememberUpdatedState(itemCount)
    val loadedCountState by rememberUpdatedState(loadedCount)
    val alwaysFullState by rememberUpdatedState(alwaysFull)
    val thresholdState by rememberUpdatedState(largeListThreshold)
    val maxSelectableState by rememberUpdatedState(maxSelectableCount)
    val unitState by rememberUpdatedState(countUnit)
    val presetsState by rememberUpdatedState(countPresets)
    val defaultCountState by rememberUpdatedState(defaultCount)
    val headerCntState by rememberUpdatedState(headerItemCount)
    val perRowState by rememberUpdatedState(itemsPerRow)
    val preloaderState by rememberUpdatedState(ensureLoadedCount)

    val target = remember(listState) {
        CaptureTarget(
            id = nextCaptureTargetId.getAndIncrement(),
            titleProvider = { titleState },
            adapter = LazyListCaptureAdapter(listState),
            itemCountProvider = { itemCountState },
            loadedCountProvider = { loadedCountState },
            alwaysFullProvider = { alwaysFullState },
            largeListThresholdProvider = { thresholdState },
            maxSelectableCountProvider = { maxSelectableState },
            countUnitProvider = { unitState },
            countPresetsProvider = { presetsState },
            defaultCountProvider = { defaultCountState },
            headerItemCountProvider = { headerCntState },
            itemsPerRowProvider = { perRowState },
            ensureLoadedCountProvider = { preloaderState }
        )
    }

    DisposableEffect(controller, target) {
        controller?.registerTarget(target)
        onDispose {
            controller?.unregisterTarget(target)
        }
    }
    return target
}

/**
 * Registers a Column.verticalScroll(...) viewport with the app-wide LongCaptureController.
 */
@Composable
fun rememberScrollCaptureTarget(
    scrollState: ScrollState,
    title: String
): CaptureTarget {
    val controller = LocalLongCaptureController.current
    val titleState by rememberUpdatedState(title)

    val target = remember(scrollState) {
        CaptureTarget(
            id = nextCaptureTargetId.getAndIncrement(),
            titleProvider = { titleState },
            adapter = ScrollStateCaptureAdapter(scrollState),
            itemCountProvider = { 0 },
            loadedCountProvider = { 0 },
            alwaysFullProvider = { true },
            largeListThresholdProvider = { Int.MAX_VALUE },
            maxSelectableCountProvider = { 150 },
            countUnitProvider = { "件" },
            countPresetsProvider = { LongCaptureController.DEFAULT_COUNT_PRESETS },
            defaultCountProvider = { 80 },
            headerItemCountProvider = { 0 },
            itemsPerRowProvider = { 1 },
            ensureLoadedCountProvider = { null }
        )
    }

    DisposableEffect(controller, target) {
        controller?.registerTarget(target)
        onDispose {
            controller?.unregisterTarget(target)
        }
    }
    return target
}

/** Marks the scrollable viewport bounds so LongCaptureController splices only the scrolling region. */
fun Modifier.captureViewport(target: CaptureTarget): Modifier =
    this.onGloballyPositioned { coords ->
        target.viewportBoundsInRoot = coords.boundsInRoot()
    }
