package com.searchbrowser.android.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Local wallpaper behind New Tab matching Wallpaper.swift.
 */
object Wallpaper {
    var image by mutableStateOf<Bitmap?>(null)
        private set

    private val file: File get() = Store.file("wallpaper.jpg")

    fun init() {
        val f = file
        if (!f.exists()) return
        Store.ioScope.launch {
            val bmp = BitmapFactory.decodeFile(f.absolutePath)
            withContext(Dispatchers.Main) { image = bmp }
        }
    }

    fun setFromUri(context: Context, uri: Uri) {
        Store.ioScope.launch {
            val dm = context.resources.displayMetrics
            val longest = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1440)
            val scaled = decodeScaled(context, uri, longest) ?: return@launch
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            Store.writeAtomic(file, baos.toByteArray())
            withContext(Dispatchers.Main) { image = scaled }
        }
    }

    private fun decodeScaled(context: Context, uri: Uri, longest: Int): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val maxDim = maxOf(w, h)
                if (maxDim > longest) {
                    val ratio = longest.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (w * ratio).toInt().coerceAtLeast(1),
                        (h * ratio).toInt().coerceAtLeast(1),
                    )
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            var maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / (sample * 2) >= longest) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val picked = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null
            val dim = maxOf(picked.width, picked.height)
            if (dim > longest) {
                val ratio = longest.toFloat() / dim.toFloat()
                Bitmap.createScaledBitmap(
                    picked,
                    (picked.width * ratio).toInt().coerceAtLeast(1),
                    (picked.height * ratio).toInt().coerceAtLeast(1),
                    true,
                ).also { if (it !== picked) picked.recycle() }
            } else {
                picked
            }
        }
    }.getOrNull()

    fun remove() {
        image = null
        Store.ioScope.launch { file.delete() }
    }
}
