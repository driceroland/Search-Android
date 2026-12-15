package com.searchbrowser.android.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.searchbrowser.android.design.Feel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed class DownloadShown {
    data object Going : DownloadShown()
    data class Done(val uri: Uri, val fileName: String, val mimeType: String) : DownloadShown()
    data object Failed : DownloadShown()
}

/**
 * In-app coroutine downloader supporting concurrent downloads, data: URLs,
 * cross-protocol redirects, clean cancellation, and MediaStore publishing
 * matching Downloads.swift.
 */
object Downloads {
    private class ActiveDownload(
        val id: String,
        @Volatile var progress: Float = 0.04f,
        @Volatile var connection: HttpURLConnection? = null,
        @Volatile var job: Job? = null,
    )

    var shown by mutableStateOf<DownloadShown?>(null)
        private set

    var progress by mutableFloatStateOf(0f)
        private set

    private val going = ConcurrentHashMap<String, ActiveDownload>()
    private var hideJob: Job? = null

    fun start(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        referer: String? = null,
        cookieManager: CookieManager? = null,
        onFailed: (String) -> Unit,
    ) {
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType).ifBlank { "Download" }
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        Feel.tick()
        hideJob?.cancel()

        val dlId = UUID.randomUUID().toString()
        val active = ActiveDownload(dlId)
        going[dlId] = active
        updateAggregateProgress()
        shown = DownloadShown.Going

        val job = Store.ioScope.launch {
            val result = runCatching {
                if (url.startsWith("data:", ignoreCase = true)) {
                    val decoded = decodeDataUrl(url) ?: error("Invalid data URL")
                    saveStream(
                        context = context,
                        input = ByteArrayInputStream(decoded.first),
                        fileName = fileName,
                        mimeType = decoded.second ?: resolvedMime,
                        totalBytes = decoded.first.size.toLong(),
                        active = active,
                    )
                } else {
                    val conn = openFollowingRedirects(
                        initialUrl = url,
                        userAgent = userAgent,
                        referer = referer,
                        cookieManager = cookieManager ?: runCatching { CookieManager.getInstance() }.getOrNull(),
                        active = active,
                    )
                    try {
                        if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                        val total = conn.contentLengthLong
                        val finalMime = conn.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
                            ?: resolvedMime
                        saveStream(context, conn.inputStream, fileName, finalMime, total, active)
                    } finally {
                        active.connection = null
                        conn.disconnect()
                    }
                }
            }

            withContext(Dispatchers.Main) {
                going.remove(dlId)
                val err = result.exceptionOrNull()
                if (err is CancellationException) {
                    if (going.isEmpty()) shown = null else updateAggregateProgress()
                    return@withContext
                }
                result.onSuccess { uri ->
                    Feel.done()
                    if (going.isEmpty()) {
                        progress = 1f
                        shown = DownloadShown.Done(uri, fileName, resolvedMime)
                        scheduleHide(12_000L)
                    } else {
                        updateAggregateProgress()
                    }
                }.onFailure {
                    Feel.refuse()
                    onFailed("The download didn't finish")
                    if (going.isEmpty()) {
                        shown = DownloadShown.Failed
                        scheduleHide(3_000L)
                    } else {
                        updateAggregateProgress()
                    }
                }
            }
        }
        active.job = job
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        userAgent: String?,
        referer: String?,
        cookieManager: CookieManager?,
        active: ActiveDownload,
    ): HttpURLConnection {
        var current = initialUrl
        repeat(6) {
            val cookies = runCatching { cookieManager?.getCookie(current) }.getOrNull()
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
                if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
            }
            active.connection = conn
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("Redirect without location")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        error("Too many redirects")
    }

    private fun decodeDataUrl(url: String): Pair<ByteArray, String?>? {
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val meta = url.substring(5, comma)
        val payload = url.substring(comma + 1)
        val mime = meta.substringBefore(';').takeIf { it.isNotBlank() }
        val bytes = if (meta.contains(";base64", ignoreCase = true)) {
            Base64.decode(payload, Base64.DEFAULT)
        } else {
            URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
        }
        return bytes to mime
    }

    private suspend fun saveStream(
        context: Context,
        input: InputStream,
        fileName: String,
        mimeType: String,
        totalBytes: Long,
        active: ActiveDownload,
    ): Uri {
        val buf = ByteArray(16 * 1024)
        var readSoFar = 0L

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create download entry")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readSoFar += n
                        if (totalBytes > 0) {
                            active.progress = (readSoFar.toFloat() / totalBytes.toFloat()).coerceIn(0.04f, 0.99f)
                            withContext(Dispatchers.Main) { updateAggregateProgress() }
                        }
                    }
                } ?: error("Could not open output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            val dir = File(context.filesDir, "downloads").apply { mkdirs() }
            var target = File(dir, fileName)
            var count = 2
            val stem = target.nameWithoutExtension
            val ext = target.extension
            while (target.exists()) {
                target = File(dir, if (ext.isEmpty()) "$stem $count" else "$stem $count.$ext")
                count++
            }
            try {
                target.outputStream().use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readSoFar += n
                        if (totalBytes > 0) {
                            active.progress = (readSoFar.toFloat() / totalBytes.toFloat()).coerceIn(0.04f, 0.99f)
                            withContext(Dispatchers.Main) { updateAggregateProgress() }
                        }
                    }
                }
                return androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    target,
                )
            } catch (t: Throwable) {
                target.delete()
                throw t
            }
        }
    }

    private fun updateAggregateProgress() {
        if (going.isEmpty()) return
        val avg = going.values.map { it.progress }.average().toFloat()
        progress = avg.coerceIn(0.04f, 0.99f)
    }

    fun cancel() {
        val active = going.values.toList()
        going.clear()
        for (dl in active) {
            runCatching { dl.connection?.disconnect() }
            dl.job?.cancel()
        }
        hideJob?.cancel()
        Feel.tick()
        shown = null
    }

    fun dismiss() {
        hideJob?.cancel()
        shown = null
    }

    private fun scheduleHide(ms: Long) {
        hideJob?.cancel()
        hideJob = Store.ioScope.launch {
            delay(ms)
            withContext(Dispatchers.Main) {
                if (going.isEmpty()) shown = null
            }
        }
    }
}
