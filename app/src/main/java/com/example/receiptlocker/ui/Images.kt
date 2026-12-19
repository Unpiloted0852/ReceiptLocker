package com.example.receiptlocker.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private val cache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

suspend fun loadBitmap(file: File, maxLong: Int, key: String = ""): Bitmap? {
    val k = "${file.absolutePath}|$maxLong|${file.lastModified()}|$key"
    cache.get(k)?.let { return it }
    return withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxLong) s *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
            ?.let { shrinkSmoothly(it, maxLong) }
            ?.also { cache.put(k, it) }
    }
}

/**
 * Shrinks to [maxLong] in steps of at most half, each smoothed, so small text stays clean
 * instead of turning into jagged pixels (one big step skips most of the picture's pixels).
 */
private fun shrinkSmoothly(src: Bitmap, maxLong: Int): Bitmap {
    var b = src
    while (maxOf(b.width, b.height) > maxLong) {
        val long = maxOf(b.width, b.height)
        val k = maxOf(maxLong.toFloat() / long, 0.5f)
        val next = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).roundToInt()), maxOf(1, (b.height * k).roundToInt()), true)
        if (b !== src) b.recycle()
        if (next === b) break
        b = next
    }
    if (b !== src) src.recycle()
    return b
}

/** An image file shown once it has loaded in the background. */
@Composable
fun FileImage(
    file: File,
    modifier: Modifier = Modifier,
    maxLong: Int = 600,
    version: Any? = null,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.TopCenter,
) {
    var bmp by remember(file, version) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file, version) { bmp = loadBitmap(file, maxLong, version?.toString() ?: "") }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Crossfade(bmp, label = "img") { b ->
            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), alignment = alignment, contentScale = contentScale, filterQuality = FilterQuality.High)
        }
    }
}
