package com.brian.musicrec.media

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Bounded LRU disk cache for legal 30-second previews (Deezer / iTunes ONLY).
 * Pre-downloading the next 1–2 tracks (~450 KB each) makes skip/meh/undo playback
 * instantaneous with zero network buffering delay. Strictly blocks YouTube URLs.
 */
class PreviewCache(
    private val cacheDir: File,
    private val maxFiles: Int = 48,
    private val fetcher: (String) -> ByteArray? = defaultFetcher,
) {
    private val inFlight = ConcurrentHashMap<String, Any>()

    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()

        private val defaultFetcher: (String) -> ByteArray? = { url ->
            val req = Request.Builder().url(url).get().build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) null
                else res.body?.bytes()?.takeIf { it.size >= 1024 }
            }
        }

        internal fun fileNameFor(key: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            val hex = bytes.take(12).joinToString("") { "%02x".format(it) }
            return "$hex.preview"
        }
    }

    /** Returns the cached local preview file if present and non-empty (touches mtime for LRU). */
    fun get(key: String): File? {
        val f = File(cacheDir, fileNameFor(key))
        if (!f.exists() || f.length() < 1024) return null
        f.setLastModified(System.currentTimeMillis())
        return f
    }

    /**
     * Ensures [key] is downloaded to local disk cache from [url] (blocking; call on IO thread).
     * Returns null if [url] is blocked (e.g. YouTube) or download fails.
     */
    fun getOrFetch(key: String, url: String): File? {
        get(key)?.let { return it }
        if (!PreviewPlayer.isAllowedPreviewUrl(url)) return null
        val lock = inFlight.computeIfAbsent(key) { Any() }
        synchronized(lock) {
            try {
                get(key)?.let { return it }
                if (!cacheDir.exists()) cacheDir.mkdirs()
                val bytes = runCatching { fetcher(url) }.getOrNull() ?: return null
                if (bytes.size < 1024) return null
                val target = File(cacheDir, fileNameFor(key))
                val tmp = File(cacheDir, "${fileNameFor(key)}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
                trimLocked()
                return target
            } finally {
                inFlight.remove(key, lock)
            }
        }
    }

    private fun trimLocked() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".preview") } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { it.delete() }
    }
}
