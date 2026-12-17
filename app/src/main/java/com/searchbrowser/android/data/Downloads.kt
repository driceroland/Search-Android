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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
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
    private const val MAX_REDIRECTS = 10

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

        val job = Store.ioScope.launch(start = CoroutineStart.LAZY) {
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

            val stopped = result.exceptionOrNull() is CancellationException || !isActive
            withContext(NonCancellable + Dispatchers.Main) {
                // Already taken off the list by cancel(), which owns the button now.
                if (going.remove(dlId) == null) return@withContext
                if (stopped) {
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
        job.start()
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        userAgent: String?,
        referer: String?,
        cookieManager: CookieManager?,
        active: ActiveDownload,
    ): HttpURLConnection {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            val target = URL(current)
            if (target.protocol != "http" && target.protocol != "https") error("Unsupported scheme")
            // Asked again for every hop, so cookies only go to the host they belong to.
            val cookies = runCatching { cookieManager?.getCookie(current) }.getOrNull()
            val conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                refererFor(referer, target)?.let { setRequestProperty("Referer", it) }
                if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
            }
            // Known before connecting, so a stop can also end a connection still being made.
            active.connection = conn
            if (!going.containsKey(active.id)) {
                conn.disconnect()
                throw CancellationException("Download stopped")
            }
            val code = conn.responseCode
            if (code in 300..399 && code != 304) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("Redirect without location")
                current = URL(target, loc).toString()
            } else {
                return conn
            }
        }
        error("Too many redirects")
    }

    /** The page's address for its own site, only its origin for another, nothing from https to http. */
    internal fun refererFor(referer: String?, target: URL): String? {
        if (referer.isNullOrBlank()) return null
        val from = runCatching { URL(referer) }.getOrNull() ?: return null
        if (from.protocol != "http" && from.protocol != "https") return null
        if (from.protocol == "https" && target.protocol != "https") return null
        val port = if (from.port == -1) "" else ":${from.port}"
        val origin = "${from.protocol}://${from.host}$port/"
        val same = from.protocol == target.protocol && from.host.equals(target.host, ignoreCase = true) && from.port == target.port
        return if (same) referer.substringBefore('#') else origin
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
                val out = resolver.openOutputStream(uri) ?: error("Could not open output stream")
                out.use { copy(input, it, totalBytes, active) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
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
                target.outputStream().use { copy(input, it, totalBytes, active) }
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

    private suspend fun copy(input: InputStream, out: OutputStream, totalBytes: Long, active: ActiveDownload) {
        val buf = ByteArray(16 * 1024)
        var readSoFar = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            out.write(buf, 0, n)
            readSoFar += n
            if (totalBytes > 0) {
                val frac = (readSoFar.toFloat() / totalBytes.toFloat()).coerceIn(0.04f, 0.99f)
                if (frac - active.progress >= 0.01f) {
                    active.progress = frac
                    withContext(Dispatchers.Main) { updateAggregateProgress() }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (totalBytes > 0 && readSoFar < totalBytes) error("Download ended early")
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
            dl.job?.cancel()
            // Closing the connection unblocks a read that cancellation alone can't interrupt.
            dl.connection?.let { conn -> Store.ioScope.launch { runCatching { conn.disconnect() } } }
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
