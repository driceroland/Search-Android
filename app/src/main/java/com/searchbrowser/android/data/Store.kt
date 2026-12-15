package com.searchbrowser.android.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * Local storage root for Search Android: small atomic JSON files + SharedPreferences.
 */
object Store {
    lateinit var appContext: Context
        private set

    lateinit var prefs: SharedPreferences
        private set

    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serialWriteScope = CoroutineScope(
        SupervisorJob() + Executors.newSingleThreadExecutor { r ->
            Thread(r, "search-store-writer").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("search_prefs", Context.MODE_PRIVATE)
    }

    val folder: File
        get() = File(appContext.filesDir, "search").apply { if (!exists()) mkdirs() }

    fun file(name: String): File = File(folder, name)

    @Synchronized
    fun writeAtomic(target: File, bytes: ByteArray) {
        try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    fun writeAtomicAsync(target: File, content: () -> ByteArray?) {
        serialWriteScope.launch {
            val bytes = content() ?: return@launch
            writeAtomic(target, bytes)
        }
    }
}
