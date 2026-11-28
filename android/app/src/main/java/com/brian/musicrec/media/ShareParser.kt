package com.brian.musicrec.media

import com.brian.musicrec.core.engine.YouTubeIds
import com.brian.musicrec.core.engine.YouTubeLikedClassifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Parses text shared via Android Share Sheet (`ACTION_SEND`, e.g. from YouTube Music).
 * Extracts the 11-char video ID and resolves artist/title via shared text or YouTube's
 * public oEmbed endpoint (metadata only, no auth, no scraping).
 */
object ShareParser {
    data class ParsedShare(
        val videoId: String,
        val artist: String,
        val title: String,
        val rawText: String,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    private val URL_RE = Regex("https?://\\S+")
    private val TOPIC_SUFFIX = Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE)
    private val VEVO_SUFFIX = Regex("VEVO$", RegexOption.IGNORE_CASE)

    fun parseSync(sharedText: String, sharedSubject: String = "", fetchOembed: Boolean = true): ParsedShare? {
        val text = sharedText.trim()
        if (text.isEmpty()) return null
        val url = URL_RE.find(text)?.value ?: ""
        val vid = YouTubeIds.extract(url.ifEmpty { text }) ?: ""
        val remainder = text.replace(URL_RE, "").trim()
            .ifEmpty { sharedSubject.trim() }
            .removePrefix("Check out ")
            .removeSurrounding("\"")
            .trim()

        var (artist, title) = splitArtistTitle(remainder)

        if (vid.length == 11 && fetchOembed && (artist.isBlank() || title.isBlank())) {
            fetchOembedMeta(vid)?.let { (oa, ot) ->
                if (artist.isBlank()) artist = oa
                if (title.isBlank()) title = ot
            }
        }
        if (vid.isEmpty() && artist.isBlank() && title.isBlank()) return null
        return ParsedShare(vid, artist.trim(), title.trim(), text)
    }

    internal fun splitArtistTitle(raw: String): Pair<String, String> {
        val cleaned = YouTubeLikedClassifier.cleanTrackTitle(
            raw.trim().removeSurrounding("\"").removeSurrounding("“", "”").trim(),
        )
        if (cleaned.isEmpty()) return "" to ""
        for (sep in listOf(" – ", " - ", " — ", " by ")) {
            val idx = cleaned.indexOf(sep)
            if (idx > 0) {
                val left = cleaned.substring(0, idx).trim().removeSurrounding("\"").removeSurrounding("“", "”").trim()
                val right = cleaned.substring(idx + sep.length).trim().removeSurrounding("\"").removeSurrounding("“", "”").trim()
                return if (sep == " by ") right to left else left to right
            }
        }
        return "" to cleaned
    }

    private fun fetchOembedMeta(videoId: String): Pair<String, String>? = runCatching {
        val watch = "https://www.youtube.com/watch?v=$videoId"
        val req = Request.Builder()
            .url("https://www.youtube.com/oembed?url=${YouTubeIds.quotePlus(watch)}&format=json")
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val o = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
            val rawTitle = (o["title"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val rawAuthor = (o["author_name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                .replace(TOPIC_SUFFIX, "")
                .replace(VEVO_SUFFIX, "")
                .trim()
            val (a, t) = YouTubeLikedClassifier.parseArtistTitle(rawTitle, rawAuthor)
            if (a.isNotBlank() && a != "Unknown" && t.isNotBlank()) a to t else rawAuthor to YouTubeLikedClassifier.cleanTrackTitle(rawTitle)
        }
    }.getOrNull()
}
