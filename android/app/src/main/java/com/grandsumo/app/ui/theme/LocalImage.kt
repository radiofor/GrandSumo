package com.grandsumo.app.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import android.widget.ImageView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.denseFontDamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Incremented once background images_pack.zip finishes extracting or images are re-imported. */
val LocalImageReloadTick = compositionLocalOf { 0 }

/** Incremented whenever SQLite data is mutated by Layer A cloud patches, Layer B live sync, or DB import. */
val LocalDataRevision = compositionLocalOf { 0 }

/** True while LongCaptureEngine is silently rendering slices (hides FABs, pauses infinite scroll & image fade-in). */
val LocalIsCapturing = compositionLocalOf { false }

private val activeImageLoadCount = AtomicInteger(0)

/** Returns true if any LocalSumoImage file resolution or bitmap decode is currently in-flight. */
fun hasPendingLocalImageDecodes(): Boolean =
    activeImageLoadCount.get() > 0 || LocalBitmapCache.hasInFlight()

private val ImageDecodeDispatcher = Dispatchers.IO.limitedParallelism(4)

/**
 * App-scoped supervisor scope for local bitmap decodes.
 * Decouples disk decoding from individual Composable lifecycles so an outgoing
 * AnimatedContent / LazyColumn item leaving composition NEVER cancels and poisons
 * a shared in-flight decode awaited by a visible incoming Composable!
 */
private val ImageDecodeScope = CoroutineScope(SupervisorJob() + ImageDecodeDispatcher)

private data class CachedBitmapEntry(
    val bitmap: ImageBitmap,
    val sizeKb: Int
)

private object LocalBitmapCache {
    private val maxKb: Int = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L)
        .toInt()
        .coerceIn(16 * 1024, 48 * 1024)

    private val cache = object : LruCache<String, CachedBitmapEntry>(maxKb) {
        override fun sizeOf(key: String, value: CachedBitmapEntry): Int = value.sizeKb
    }

    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val cacheEpoch = AtomicInteger(0)

    fun get(key: String): ImageBitmap? = cache.get(key)?.bitmap

    fun hasInFlight(): Boolean = inFlight.isNotEmpty()

    fun clear() {
        cacheEpoch.incrementAndGet()
        inFlight.clear()
        cache.evictAll()
    }

    fun trimToSize(maxSizeKb: Int) {
        cache.trimToSize(maxSizeKb.coerceAtLeast(0))
    }

    suspend fun getOrDecode(key: String, file: File, maxDimPx: Int): ImageBitmap? {
        cache.get(key)?.let { return it.bitmap }
        val startEpoch = cacheEpoch.get()
        val flightKey = "$startEpoch:$key"
        val candidate = ImageDecodeScope.async(start = CoroutineStart.LAZY) {
            try {
                if (cacheEpoch.get() == startEpoch) {
                    cache.get(key)?.let { return@async it.bitmap }
                }
                val decoded = decodeSampled(file, maxDimPx)
                if (decoded != null && cacheEpoch.get() == startEpoch) {
                    cache.put(key, decoded)
                }
                decoded?.bitmap
            } catch (_: Throwable) {
                null
            }
        }
        val existing = inFlight.putIfAbsent(flightKey, candidate)
        val active = if (existing != null) {
            candidate.cancel()
            existing
        } else {
            candidate.invokeOnCompletion { inFlight.remove(flightKey, candidate) }
            candidate.start()
            candidate
        }
        return active.await()
    }
}

/** Clears the in-memory decoded bitmap cache (call on image-pack reload or system memory pressure). */
fun clearLocalBitmapCache() {
    LocalBitmapCache.clear()
}

/** Gently trims decoded bitmap LRU cache on routine backgrounding while keeping hottest portraits warm. */
fun trimLocalBitmapCache(maxSizeKb: Int) {
    LocalBitmapCache.trimToSize(maxSizeKb)
}

/**
 * Concurrently resolves and pre-decodes high-priority local portraits (e.g. Home hero & Sanyaku)
 * into [LocalBitmapCache] during cold startup so Frame 0 renders immediately with zero placeholder flash.
 */
suspend fun preloadLocalImages(
    db: SumoDatabase,
    localPaths: List<String>,
    maxDecodePx: Int = 180
) {
    if (localPaths.isEmpty()) return
    coroutineScope {
        localPaths.map { path ->
            async(ImageDecodeDispatcher) {
                val f = db.resolveImageFile(path) ?: return@async
                if (isAnimatedGifSupported(f)) return@async
                val key = "${f.absolutePath}@$maxDecodePx"
                LocalBitmapCache.getOrDecode(key, f, maxDecodePx)
            }
        }.awaitAll()
    }
}

private fun isAnimatedGifSupported(f: File): Boolean =
    f.name.endsWith(".gif", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

@Composable
fun LocalSumoImage(
    db: SumoDatabase,
    localPath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment? = null,
    placeholderText: String = "",
    maxDecodePx: Int = 256,
    placeholderBackground: Color = SumoColors.IndigoSoft,
    animateGif: Boolean = true
) {
    val reloadTick = LocalImageReloadTick.current

    // Fast synchronous Frame-0 lookup: O(1) image inventory + O(1) LRU bitmap cache (zero syscalls, zero coroutines!)
    val initialPair = remember(localPath, maxDecodePx, reloadTick, animateGif) {
        val f = db.peekImageFile(localPath)
        val bmp = if (f != null && !(animateGif && isAnimatedGifSupported(f))) {
            LocalBitmapCache.get("${f.absolutePath}@$maxDecodePx")
        } else {
            null
        }
        val resolved = localPath.isNullOrBlank() || db.isImageFileCached(localPath)
        Triple(f, bmp, resolved)
    }

    val cachedAtStart = initialPair.second
    // Keep decoded bitmap across reloadTick bumps so background inventory completion or sync refreshes
    // atomically swap in updated bitmaps with ZERO blank-placeholder flash.
    var resolvedFile by remember(localPath, maxDecodePx, animateGif) { mutableStateOf(initialPair.first) }
    var bitmap by remember(localPath, maxDecodePx, animateGif) { mutableStateOf(cachedAtStart) }
    var fileResolved by remember(localPath, maxDecodePx, animateGif) { mutableStateOf(initialPair.third) }
    var decodeFailed by remember(localPath, maxDecodePx, animateGif) { mutableStateOf(false) }
    var lastAppliedTick by remember(localPath, maxDecodePx, animateGif) {
        mutableIntStateOf(if (cachedAtStart != null) reloadTick else -1)
    }
    val hadBitmapInitially = remember(localPath, maxDecodePx, animateGif) { cachedAtStart != null }

    // Single combined IO hop only on cache miss or reloadTick invalidation
    if (!localPath.isNullOrBlank() && (cachedAtStart == null || bitmap == null || lastAppliedTick != reloadTick)) {
        LaunchedEffect(localPath, maxDecodePx, reloadTick, animateGif) {
            if (cachedAtStart != null) {
                resolvedFile = initialPair.first
                bitmap = cachedAtStart
                fileResolved = true
                decodeFailed = false
                lastAppliedTick = reloadTick
                return@LaunchedEffect
            }
            activeImageLoadCount.incrementAndGet()
            try {
                val needReResolve = !fileResolved || resolvedFile == null || lastAppliedTick != reloadTick
                val f = if (!needReResolve) {
                    resolvedFile
                } else {
                    val fastPeek = db.peekImageFile(localPath)
                    val found = fastPeek ?: withContext(ImageDecodeDispatcher) { db.resolveImageFile(localPath) }
                    resolvedFile = found
                    fileResolved = true
                    found
                }
                if (f == null) {
                    bitmap = null
                    decodeFailed = false
                    lastAppliedTick = reloadTick
                } else if (!(animateGif && isAnimatedGifSupported(f))) {
                    val cacheKey = "${f.absolutePath}@$maxDecodePx"
                    val loaded = LocalBitmapCache.getOrDecode(cacheKey, f, maxDecodePx)
                    if (loaded != null) {
                        bitmap = loaded
                        decodeFailed = false
                    } else if (bitmap == null) {
                        decodeFailed = true
                    }
                    lastAppliedTick = reloadTick
                } else {
                    lastAppliedTick = reloadTick
                }
            } finally {
                activeImageLoadCount.decrementAndGet()
            }
        }
    }

    val file = resolvedFile
    if (file == null) {
        Box(
            modifier = modifier.background(placeholderBackground),
            contentAlignment = Alignment.Center
        ) {
            if (fileResolved && placeholderText.isNotEmpty()) {
                val phDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.55f)
                Text(
                    placeholderText.take(2),
                    style = SumoTightTextStyle,
                    color = SumoColors.IndigoMid,
                    fontSize = (11.5f * phDamp).sp,
                    lineHeight = (13.5f * phDamp).sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        return
    }

    if (animateGif && isAnimatedGifSupported(file)) {
        var gifDrawable by remember(file.absolutePath, maxDecodePx) { mutableStateOf<Drawable?>(null) }
        var gifFailed by remember(file.absolutePath, maxDecodePx) { mutableStateOf(false) }
        LaunchedEffect(file.absolutePath, maxDecodePx, reloadTick) {
            activeImageLoadCount.incrementAndGet()
            try {
                val decoded = withContext(ImageDecodeDispatcher) {
                    try {
                        val src = ImageDecoder.createSource(file)
                        ImageDecoder.decodeDrawable(src) { decoder, info, _ ->
                            val sz = info.size
                            val maxEdge = maxOf(sz.width, sz.height)
                            val cap = maxDecodePx.coerceAtLeast(128)
                            if (maxEdge > cap && maxEdge > 0) {
                                val scale = cap.toFloat() / maxEdge.toFloat()
                                decoder.setTargetSize(
                                    (sz.width * scale).toInt().coerceAtLeast(1),
                                    (sz.height * scale).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (decoded != null) {
                    gifDrawable = decoded
                    gifFailed = false
                } else if (gifDrawable == null) {
                    gifFailed = true
                }
            } finally {
                activeImageLoadCount.decrementAndGet()
            }
        }
        DisposableEffect(gifDrawable) {
            val dr = gifDrawable
            if (dr is AnimatedImageDrawable) dr.start()
            onDispose {
                if (dr is AnimatedImageDrawable) dr.stop()
            }
        }
        val currentDr = gifDrawable
        if (currentDr == null) {
            Box(
                modifier = modifier.background(placeholderBackground),
                contentAlignment = Alignment.Center
            ) {
                if (gifFailed && placeholderText.isNotEmpty()) {
                    val phDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.55f)
                    Text(
                        placeholderText.take(2),
                        style = SumoTightTextStyle,
                        color = SumoColors.IndigoMid,
                        fontSize = (11.5f * phDamp).sp,
                        lineHeight = (13.5f * phDamp).sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        } else {
            AndroidView(
                modifier = modifier,
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = if (contentScale == ContentScale.Fit) {
                            ImageView.ScaleType.FIT_CENTER
                        } else {
                            ImageView.ScaleType.CENTER_CROP
                        }
                    }
                },
                update = { iv ->
                    val desiredScale = if (contentScale == ContentScale.Fit) {
                        ImageView.ScaleType.FIT_CENTER
                    } else {
                        ImageView.ScaleType.CENTER_CROP
                    }
                    if (iv.scaleType != desiredScale) iv.scaleType = desiredScale
                    if (iv.drawable !== currentDr) {
                        (iv.drawable as? AnimatedImageDrawable)?.stop()
                        iv.setImageDrawable(currentDr)
                        if (currentDr is AnimatedImageDrawable && !currentDr.isRunning) {
                            currentDr.start()
                        }
                    }
                },
                onRelease = { iv ->
                    (iv.drawable as? AnimatedImageDrawable)?.stop()
                    iv.setImageDrawable(null)
                }
            )
        }
        return
    }

    val bmp = bitmap
    val isCapturing = LocalIsCapturing.current
    // Skip creating an Animatable + Channel + LaunchedEffect coroutine pipeline for cached thumbnails & capture mode
    val skipFade = hadBitmapInitially || cachedAtStart != null || isCapturing
    val revealAlpha = if (skipFade) {
        1f
    } else {
        val animated by animateFloatAsState(
            targetValue = if (bmp != null) 1f else 0f,
            animationSpec = tween(durationMillis = 90),
            label = "localImgAlpha"
        )
        animated
    }
    Box(
        modifier = modifier.background(placeholderBackground),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            // Portrait/standing photos must crop from TopCenter so heads & faces stay framed.
            val resolvedAlignment = alignment ?: if (
                contentScale == ContentScale.Crop && bmp.height > bmp.width * 1.12f
            ) {
                Alignment.TopCenter
            } else {
                Alignment.Center
            }
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                modifier = if (skipFade || revealAlpha >= 0.999f) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxSize().graphicsLayer { alpha = revealAlpha }
                },
                contentScale = contentScale,
                alignment = resolvedAlignment
            )
        } else if (decodeFailed && placeholderText.isNotEmpty()) {
            val phDamp = denseFontDamp(LocalDensity.current.fontScale, targetMaxScale = 1.05f, minFloor = 0.55f)
            Text(
                placeholderText.take(2),
                style = SumoTightTextStyle,
                color = SumoColors.IndigoMid,
                fontSize = (11.5f * phDamp).sp,
                lineHeight = (13.5f * phDamp).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

private fun decodeSampled(file: File, maxDimPx: Int): CachedBitmapEntry? {
    return try {
        val path = file.absolutePath
        val isOpaqueJpeg = path.endsWith(".jpg", ignoreCase = true) || path.endsWith(".jpeg", ignoreCase = true)
        // Fast single-pass decode ONLY for tiny opaque JPEG thumbnails (<= 4 KB, covering all 633 60x60 thumbs
        // without skipping downsampling on small compressed 600x600 GIFs or 420x315 JPEGs)
        if (isOpaqueJpeg && file.length() <= 4L * 1024L) {
            val fastOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val raw = BitmapFactory.decodeFile(path, fastOpts) ?: return null
            val kb = (raw.allocationByteCount / 1024).coerceAtLeast(1)
            return CachedBitmapEntry(raw.asImageBitmap().apply { prepareToDraw() }, kb)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) {
            val raw = BitmapFactory.decodeFile(path) ?: return null
            val kb = (raw.allocationByteCount / 1024).coerceAtLeast(1)
            return CachedBitmapEntry(raw.asImageBitmap().apply { prepareToDraw() }, kb)
        }
        var inSample = 1
        val safeMax = maxDimPx.coerceAtLeast(128)
        while ((rawW / (inSample * 2)) >= safeMax || (rawH / (inSample * 2)) >= safeMax) {
            inSample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            if (isOpaqueJpeg) {
                // Halves RAM usage and GPU texture upload bandwidth for opaque portrait JPEGs
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        }
        val raw = BitmapFactory.decodeFile(path, opts) ?: return null
        val kb = (raw.allocationByteCount / 1024).coerceAtLeast(1)
        CachedBitmapEntry(raw.asImageBitmap().apply { prepareToDraw() }, kb)
    } catch (_: OutOfMemoryError) {
        LocalBitmapCache.clear()
        null
    } catch (_: Throwable) {
        null
    }
}
