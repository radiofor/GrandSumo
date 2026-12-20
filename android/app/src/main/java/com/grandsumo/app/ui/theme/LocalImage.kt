package com.grandsumo.app.ui.theme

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.grandsumo.app.data.SumoDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Incremented once background images_pack.zip finishes extracting or images are re-imported. */
val LocalImageReloadTick = compositionLocalOf { 0 }

/** Incremented whenever SQLite data is mutated by Layer A cloud patches, Layer B live sync, or DB import. */
val LocalDataRevision = compositionLocalOf { 0 }

private object LocalBitmapCache {
    private val maxKb: Int = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L)
        .toInt()
        .coerceIn(16 * 1024, 48 * 1024)

    private val cache = object : LruCache<String, ImageBitmap>(maxKb) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return ((value.width.toLong() * value.height.toLong() * 4L) / 1024L)
                .toInt()
                .coerceAtLeast(1)
        }
    }

    fun get(path: String): ImageBitmap? = cache.get(path)
    fun put(path: String, bmp: ImageBitmap) { cache.put(path, bmp) }
    fun clear() { cache.evictAll() }
}

/** Clears the in-memory decoded bitmap cache (call on image-pack reload or system memory pressure). */
fun clearLocalBitmapCache() {
    LocalBitmapCache.clear()
}

@Composable
fun LocalSumoImage(
    db: SumoDatabase,
    localPath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment? = null,
    placeholderText: String = "",
    maxDecodePx: Int = 960
) {
    val reloadTick = LocalImageReloadTick.current

    // Fast path: non-blocking memory lookup first; resolve disk existence off the main thread on cache miss.
    val peekedFile = remember(localPath, reloadTick) { db.peekImageFile(localPath) }
    var resolvedFile by remember(localPath, reloadTick) { mutableStateOf(peekedFile) }
    var fileResolved by remember(localPath, reloadTick) {
        mutableStateOf(localPath.isNullOrBlank() || db.isImageFileCached(localPath))
    }

    LaunchedEffect(localPath, reloadTick) {
        if (!fileResolved && !localPath.isNullOrBlank()) {
            resolvedFile = withContext(Dispatchers.IO) { db.resolveImageFile(localPath) }
            fileResolved = true
        }
    }

    val file = resolvedFile
    if (file == null) {
        Box(
            modifier = modifier.background(SumoColors.IndigoSoft),
            contentAlignment = Alignment.Center
        ) {
            if (fileResolved && placeholderText.isNotEmpty()) {
                Text(
                    placeholderText.take(2),
                    color = SumoColors.IndigoMid,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        return
    }

    if (file.name.endsWith(".gif", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        var gifDrawable by remember(file.absolutePath, reloadTick) { mutableStateOf<Drawable?>(null) }
        LaunchedEffect(file.absolutePath, reloadTick) {
            gifDrawable = withContext(Dispatchers.IO) {
                try {
                    val src = ImageDecoder.createSource(file)
                    ImageDecoder.decodeDrawable(src)
                } catch (_: Throwable) {
                    null
                }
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
            Box(modifier = modifier.background(SumoColors.IndigoSoft))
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

    val cacheKey = "${file.absolutePath}@$maxDecodePx"
    val cachedAtStart = remember(cacheKey, reloadTick) { LocalBitmapCache.get(cacheKey) }
    var bitmap by remember(cacheKey, reloadTick) { mutableStateOf(cachedAtStart) }
    LaunchedEffect(cacheKey, reloadTick) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) { decodeSampled(file, maxDecodePx) }
            if (loaded != null) {
                LocalBitmapCache.put(cacheKey, loaded)
                bitmap = loaded
            }
        }
    }

    val bmp = bitmap
    val targetAlpha = if (bmp != null) 1f else 0f
    val imageAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (cachedAtStart != null) 0 else 140),
        label = "imgFade"
    )

    Box(modifier = modifier.background(SumoColors.IndigoSoft)) {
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
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (cachedAtStart != null) 1f else imageAlpha),
                contentScale = contentScale,
                alignment = resolvedAlignment
            )
        }
    }
}

private fun decodeSampled(file: File, maxDimPx: Int): ImageBitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) {
            return BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        }
        var inSample = 1
        val safeMax = maxDimPx.coerceAtLeast(128)
        while ((rawW / (inSample * 2)) >= safeMax || (rawH / (inSample * 2)) >= safeMax) {
            inSample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = inSample
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
    } catch (_: OutOfMemoryError) {
        LocalBitmapCache.clear()
        null
    } catch (_: Throwable) {
        null
    }
}
