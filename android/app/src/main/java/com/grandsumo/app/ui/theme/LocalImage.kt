package com.grandsumo.app.ui.theme

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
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

/** Incremented once background images_pack.zip finishes extracting so images pop in seamlessly! */
val LocalImageReloadTick = compositionLocalOf { 0 }

private object LocalBitmapCache {
    private val cache = object : LruCache<String, ImageBitmap>(64 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width * value.height * 4) / 1024
        }
    }
    fun get(path: String): ImageBitmap? = cache.get(path)
    fun put(path: String, bmp: ImageBitmap) { cache.put(path, bmp) }
}

@Composable
fun LocalSumoImage(
    db: SumoDatabase,
    localPath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment? = null,
    placeholderText: String = ""
) {
    val reloadTick = LocalImageReloadTick.current
    val file = remember(localPath, reloadTick) { db.resolveImageFile(localPath) }
    if (file == null) {
        Box(
            modifier = modifier.background(SumoColors.IndigoSoft),
            contentAlignment = Alignment.Center
        ) {
            if (placeholderText.isNotEmpty()) {
                Text(placeholderText.take(2), color = SumoColors.IndigoMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        return
    }

    if (file.name.endsWith(".gif", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = if (contentScale == ContentScale.Fit) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                }
            },
            update = { iv ->
                try {
                    val src = ImageDecoder.createSource(file)
                    val dr = ImageDecoder.decodeDrawable(src)
                    iv.setImageDrawable(dr)
                    if (dr is AnimatedImageDrawable) dr.start()
                } catch (_: Exception) {
                }
            }
        )
        return
    }

    val cachedAtStart = remember(file.absolutePath, reloadTick) { LocalBitmapCache.get(file.absolutePath) }
    var bitmap by remember(file.absolutePath, reloadTick) { mutableStateOf(cachedAtStart) }
    LaunchedEffect(file.absolutePath, reloadTick) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) { decodeSampled(file) }
            if (loaded != null) {
                LocalBitmapCache.put(file.absolutePath, loaded)
                bitmap = loaded
            }
        }
    }

    val bmp = bitmap
    val targetAlpha = if (bmp != null) 1f else 0f
    val imageAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = if (cachedAtStart != null) 0 else 160),
        label = "imgFade"
    )

    Box(modifier = modifier.background(SumoColors.IndigoSoft)) {
        if (bmp != null) {
            // Portrait/standing photos (e.g. 270x474 full-body rikishi shots) must crop from
            // TopCenter so the head & face stay framed instead of cropping onto the waist.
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

private fun decodeSampled(file: File): ImageBitmap? {
    return try {
        BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}
