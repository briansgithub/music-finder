package com.brian.musicrec.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.EngineStore
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.YouTubeIds
import com.brian.musicrec.core.engine.YouTubeLikedClassifier
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Official YouTube Data API v3 integration for pushing Loved, Liked, Friends, and Vibe Playlist
 * tracks directly to your YouTube / YouTube Music Liked Music and Playlists.
 *
 *  - Strictly official API writes only (`videos.rate`, `playlists.*`, `playlistItems.*`).
 *  - NEVER streams/downloads YouTube audio or scrapes signed-in pages.
 *  - Incremental OAuth scope (`https://www.googleapis.com/auth/youtube`), completely separate from Drive Sync.
 *  - Deduplicates locally via synced `yt_pushed:*` ledger AND remotely via `playlistItems.list`,
 *    enforcing a safe daily cap (150 write ops/day = 7,500 / 10,000 free quota units).
 */
object YouTubeExporter {
    const val SCOPE_YOUTUBE = "https://www.googleapis.com/auth/youtube"
    const val DAILY_WRITE_CAP = 150
    private const val YT_API = "https://www.googleapis.com/youtube/v3"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    sealed class AuthResult {
        data class Authorized(val accessToken: String) : AuthResult()
        data class NeedsResolution(val pendingIntent: PendingIntent) : AuthResult()
        data class Failed(val message: String, val needsCloudSetup: Boolean = false) : AuthResult()
    }

    data class YtPlaylist(
        val id: String,
        val title: String,
        val itemCount: Int = 0,
        val privacy: String = "private",
    )

    data class PushPlan(
        val readyToPush: List<Recommendation>,
        val alreadyPushedCount: Int,
        val missingVideoId: List<Recommendation>,
    )

    data class PushReport(
        val likedAdded: Int = 0,
        val playlistAdded: Int = 0,
        val skippedExisting: Int = 0,
        val unresolved: Int = 0,
        val quotaStopped: Boolean = false,
        val playlistId: String = "",
        val error: String? = null,
    ) {
        override fun toString(): String = buildString {
            val parts = ArrayList<String>()
            if (likedAdded > 0) parts += "+$likedAdded Liked Music"
            if (playlistAdded > 0) parts += "+$playlistAdded to playlist"
            if (skippedExisting > 0) parts += "$skippedExisting already on YT"
            if (unresolved > 0) parts += "$unresolved missing YT ID"
            if (quotaStopped) parts += "daily quota cap reached"
            if (error != null) parts += "error: $error"
            append(if (parts.isEmpty()) "Everything already synced to YouTube" else parts.joinToString(" · "))
        }
    }

    /** Zero-OAuth fallback: builds standard YouTube temporary queue URLs (up to 50 tracks each). */
    fun buildTempPlaylistUrls(videoIds: List<String>, chunkSize: Int = 50): List<String> =
        videoIds.mapNotNull { YouTubeIds.extract(it) }
            .distinct()
            .chunked(chunkSize.coerceIn(1, 50))
            .map { chunk -> "https://www.youtube.com/watch_videos?video_ids=${chunk.joinToString(",")}" }

    fun ledgerKeyLiked(videoId: String): String = "yt_pushed:liked:$videoId"
    fun ledgerKeyPlaylist(playlistId: String, videoId: String): String = "yt_pushed:pl:$playlistId:$videoId"

    private fun dailyCounterKey(nowSec: Double): String = "yt_writes_day:${(nowSec / 86400.0).toLong()}"

    fun writesUsedToday(store: EngineStore, nowSec: Double = System.currentTimeMillis() / 1000.0): Int =
        store.meta(dailyCounterKey(nowSec))?.toIntOrNull() ?: 0

    fun writesRemainingToday(store: EngineStore, nowSec: Double = System.currentTimeMillis() / 1000.0): Int =
        maxOf(0, DAILY_WRITE_CAP - writesUsedToday(store, nowSec))

    fun recordWrite(store: EngineStore, nowSec: Double) {
        val k = dailyCounterKey(nowSec)
        store.setMeta(k, ((store.meta(k)?.toIntOrNull() ?: 0) + 1).toString())
    }

    /** Plan which tracks need pushing vs already synced vs missing exact YouTube video ID. */
    fun computePushPlan(
        store: EngineStore,
        tracks: List<Recommendation>,
        pushToLiked: Boolean,
        targetPlaylistId: String?,
    ): PushPlan {
        val ready = ArrayList<Recommendation>()
        val missing = ArrayList<Recommendation>()
        var already = 0
        val seenVid = HashSet<String>()
        for (t in tracks) {
            val vid = t.videoId.takeIf { it.length == 11 } ?: YouTubeIds.extract(t.ytmUrl) ?: ""
            if (vid.length != 11) {
                missing += t
                continue
            }
            if (!seenVid.add(vid)) continue
            val needLike = pushToLiked && !YouTubeAutoSync.isAdded(store.meta(ledgerKeyLiked(vid)))
            val needPl = !targetPlaylistId.isNullOrBlank() && !YouTubeAutoSync.isAdded(store.meta(ledgerKeyPlaylist(targetPlaylistId, vid)))
            val isNewPlaylist = targetPlaylistId == "__NEW__"
            if (needLike || needPl || isNewPlaylist) {
                ready += t.copy(videoId = vid)
            } else {
                already++
            }
        }
        return PushPlan(ready, already, missing)
    }

    suspend fun authorize(context: Context): AuthResult = try {
        val req = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE_YOUTUBE)))
            .build()
        val result = Identity.getAuthorizationClient(context).authorize(req).await()
        val pi = result.pendingIntent
        val token = result.accessToken
        when {
            result.hasResolution() && pi != null -> AuthResult.NeedsResolution(pi)
            !token.isNullOrBlank() -> AuthResult.Authorized(token)
            else -> AuthResult.Failed("YouTube authorization returned no access token.")
        }
    } catch (e: Exception) {
        val msg = e.message.orEmpty()
        val setup = "10:" in msg || "DEVELOPER_ERROR" in msg || "28444" in msg || "client" in msg.lowercase()
        DebugLog.error("YouTubeExporter.authorize failed", e)
        AuthResult.Failed(
            if (setup) "YouTube Data API v3 or OAuth scope needs setup in Google Cloud Console ($msg)."
            else "YouTube Sign-In failed: $msg",
            needsCloudSetup = setup,
        )
    }

    fun parseResolutionIntent(context: Context, data: Intent?): AuthResult = try {
        if (data == null) AuthResult.Failed("YouTube authorization cancelled.")
        else {
            val res = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            val token = res.accessToken
            if (!token.isNullOrBlank()) AuthResult.Authorized(token)
            else AuthResult.Failed("No YouTube access token granted.")
        }
    } catch (e: Exception) {
        DebugLog.error("YouTubeExporter.parseResolutionIntent failed", e)
        AuthResult.Failed("YouTube authorization failed: ${e.message}")
    }

    /** List the authenticated user's YouTube playlists (1 quota unit). */
    fun listMyPlaylists(token: String): List<YtPlaylist> {
        val req = Request.Builder()
            .url("$YT_API/playlists?part=snippet,contentDetails,status&mine=true&maxResults=50")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("YouTube playlists.list HTTP ${res.code}: $body")
            val items = (json.parseToJsonElement(body).jsonObject["items"] as? JsonArray) ?: return emptyList()
            return items.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val snippet = o["snippet"] as? JsonObject
                val title = (snippet?.get("title") as? JsonPrimitive)?.contentOrNull ?: "Untitled"
                val count = ((o["contentDetails"] as? JsonObject)?.get("itemCount") as? JsonPrimitive)?.intOrNull ?: 0
                val priv = ((o["status"] as? JsonObject)?.get("privacyStatus") as? JsonPrimitive)?.contentOrNull ?: "private"
                YtPlaylist(id, title, count, priv)
            }
        }
    }

    /** Create a new YouTube / YouTube Music playlist (50 quota units). */
    fun createPlaylist(token: String, title: String, description: String = "Synced from Music Finder", privacy: String = "private"): YtPlaylist {
        val payload = buildJsonObject {
            put("snippet", buildJsonObject {
                put("title", title)
                put("description", description)
            })
            put("status", buildJsonObject {
                put("privacyStatus", privacy)
            })
        }.toString()
        val req = Request.Builder()
            .url("$YT_API/playlists?part=snippet,status")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw CreatePlaylistError(res.code, "YouTube playlists.insert HTTP ${res.code}: $body")
            val o = json.parseToJsonElement(body).jsonObject
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: error("Missing playlist id")
            return YtPlaylist(id, title, 0, privacy)
        }
    }

    /** Fetch all existing video IDs inside a YouTube playlist (1 quota unit per 50 items) to prevent duplicates. */
    fun listPlaylistVideoIds(token: String, playlistId: String): Set<String> {
        val out = HashSet<String>()
        var pageToken = ""
        repeat(10) {
            val pt = if (pageToken.isNotEmpty()) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val req = Request.Builder()
                .url("$YT_API/playlistItems?part=contentDetails&playlistId=${URLEncoder.encode(playlistId, "UTF-8")}&maxResults=50$pt")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            http.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) return out
                val root = json.parseToJsonElement(body).jsonObject
                val items = root["items"] as? JsonArray ?: return out
                for (el in items) {
                    val cd = (el as? JsonObject)?.get("contentDetails") as? JsonObject
                    val vid = (cd?.get("videoId") as? JsonPrimitive)?.contentOrNull
                    if (!vid.isNullOrBlank()) out += vid
                }
                pageToken = (root["nextPageToken"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (pageToken.isEmpty()) return out
            }
        }
        return out
    }

    /** Add one video to a YouTube playlist (50 quota units). Returns true on success. */
    internal fun insertPlaylistItem(token: String, playlistId: String, videoId: String): Int {
        val payload = buildJsonObject {
            put("snippet", buildJsonObject {
                put("playlistId", playlistId)
                put("resourceId", buildJsonObject {
                    put("kind", "youtube#video")
                    put("videoId", videoId)
                })
            })
        }.toString()
        val req = Request.Builder()
            .url("$YT_API/playlistItems?part=snippet")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            return res.code
        }
    }

    /** Rate a video as "like" so it appears in YouTube Liked Videos & YouTube Music Liked Music (50 units). */
    private fun rateVideoLike(token: String, videoId: String): Int {
        val req = Request.Builder()
            .url("$YT_API/videos/rate?id=${URLEncoder.encode(videoId, "UTF-8")}&rating=like")
            .header("Authorization", "Bearer $token")
            .post(ByteArray(0).toRequestBody(null))
            .build()
        http.newCall(req).execute().use { res ->
            return res.code
        }
    }

    /**
     * End-to-end batch push: resolves missing IDs via free Odesli/MusicBrainz first, deduplicates
     * against both local ledger and remote playlist items, and pushes within safe daily quota limits.
     */
    fun pushBatch(
        token: String,
        engine: LocalEngine,
        tracks: List<Recommendation>,
        pushToLiked: Boolean,
        targetPlaylistId: String?,
        newPlaylistTitle: String? = null,
        newPlaylistPrivacy: String = "private",
        linkBucketId: String? = null,
        onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
    ): PushReport {
        val store = engine.store
        val now = System.currentTimeMillis() / 1000.0

        // 1. Best-effort free video-ID resolution for tracks that don't yet have an exact 11-char ID
        val resolvedTracks = tracks.mapIndexed { idx, t ->
            if (t.videoId.length == 11) t
            else {
                onProgress(idx, tracks.size, "Matching YT ID: ${t.title}")
                val res = runCatching {
                    engine.resolver.resolve(t.artist, t.title, "", allowNetworkLookup = true, deezerTrackId = t.deezerTrackId)
                }.getOrNull()
                if (res != null && res.ok && res.videoId.length == 11) t.copy(videoId = res.videoId) else t
            }
        }

        // 2. Resolve or create target playlist if requested
        var playlistId = targetPlaylistId?.takeIf { it.isNotBlank() && it != "__NEW__" }
        if (targetPlaylistId == "__NEW__" && !newPlaylistTitle.isNullOrBlank()) {
            if (writesRemainingToday(store, now) <= 0) {
                return PushReport(quotaStopped = true, error = "Daily YouTube write limit reached; try again tomorrow.")
            }
            val created = createPlaylist(token, newPlaylistTitle.trim(), privacy = newPlaylistPrivacy)
            recordWrite(store, now)
            playlistId = created.id
            if (!linkBucketId.isNullOrBlank()) engine.linkBucketYouTubePlaylist(linkBucketId, created.id)
        } else if (!playlistId.isNullOrBlank() && !linkBucketId.isNullOrBlank()) {
            engine.linkBucketYouTubePlaylist(linkBucketId, playlistId)
        }

        val remoteExisting = if (!playlistId.isNullOrBlank()) {
            onProgress(0, resolvedTracks.size, "Checking existing playlist items…")
            listPlaylistVideoIds(token, playlistId)
        } else emptySet()

        // Mark already-present remote items in local ledger so we never re-check/re-push them
        if (!playlistId.isNullOrBlank()) {
            for (vid in remoteExisting) {
                if (!YouTubeAutoSync.isAdded(store.meta(ledgerKeyPlaylist(playlistId, vid)))) {
                    store.setMeta(ledgerKeyPlaylist(playlistId, vid), YouTubeAutoSync.MARK_PREEXISTING)
                }
            }
        }

        val plan = computePushPlan(store, resolvedTracks, pushToLiked, playlistId)
        var likedAdded = 0
        var playlistAdded = 0
        var skippedExisting = plan.alreadyPushedCount
        var quotaStopped = false

        for ((idx, t) in plan.readyToPush.withIndex()) {
            val vid = t.videoId
            onProgress(idx + 1, plan.readyToPush.size, "${t.artist} – ${t.title}")

            if (pushToLiked && !YouTubeAutoSync.isAdded(store.meta(ledgerKeyLiked(vid)))) {
                if (writesRemainingToday(store, now) <= 0) { quotaStopped = true; break }
                val code = rateVideoLike(token, vid)
                if (code in 200..299) {
                    store.setMeta(ledgerKeyLiked(vid), now.toLong().toString())
                    recordWrite(store, now)
                    likedAdded++
                } else if (code == 403 || code == 429) {
                    quotaStopped = true; break
                }
            }

            if (!playlistId.isNullOrBlank() && !YouTubeAutoSync.isAdded(store.meta(ledgerKeyPlaylist(playlistId, vid)))) {
                if (vid in remoteExisting) {
                    store.setMeta(ledgerKeyPlaylist(playlistId, vid), YouTubeAutoSync.MARK_PREEXISTING)
                    skippedExisting++
                } else {
                    if (writesRemainingToday(store, now) <= 0) { quotaStopped = true; break }
                    val code = insertPlaylistItem(token, playlistId, vid)
                    if (code in 200..299 || code == 409) {
                        store.setMeta(
                            ledgerKeyPlaylist(playlistId, vid),
                            if (code == 409) YouTubeAutoSync.MARK_PREEXISTING else now.toLong().toString(),
                        )
                        recordWrite(store, now)
                        if (code != 409) playlistAdded++ else skippedExisting++
                    } else if (code == 403 || code == 429) {
                        quotaStopped = true; break
                    }
                }
            }
        }

        val report = PushReport(
            likedAdded = likedAdded,
            playlistAdded = playlistAdded,
            skippedExisting = skippedExisting,
            unresolved = plan.missingVideoId.size,
            quotaStopped = quotaStopped,
            playlistId = playlistId ?: "",
        )
        DebugLog.info("YouTubeExporter.pushBatch complete: $report")
        return report
    }

    /**
     * Fetch ALL liked videos from the authenticated user's YouTube / YouTube Music account via
     * official YouTube Data API v3 (`videos.list?part=snippet,contentDetails,topicDetails&myRating=like`).
     * Costs only 1 quota unit per 50 videos (~20 units for 1,000 liked videos).
     */
    fun fetchAllLikedVideos(
        token: String,
        maxPages: Int = 80,
        onProgress: (fetched: Int) -> Unit = {},
    ): List<YouTubeLikedClassifier.LikedVideo> {
        val out = ArrayList<YouTubeLikedClassifier.LikedVideo>()
        var pageToken = ""
        repeat(maxPages) {
            val pt = if (pageToken.isNotEmpty()) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
            val url = "$YT_API/videos?part=snippet,contentDetails,topicDetails&myRating=like&maxResults=50$pt"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            http.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) error("YouTube videos.list(myRating=like) HTTP ${res.code}: $body")
                val root = json.parseToJsonElement(body).jsonObject
                val items = root["items"] as? JsonArray ?: return out
                for (el in items) {
                    val o = el as? JsonObject ?: continue
                    val vid = (o["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val sn = o["snippet"] as? JsonObject ?: continue
                    val title = (sn["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val channel = (sn["channelTitle"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val catId = (sn["categoryId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val tags = (sn["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                    val thumbs = sn["thumbnails"] as? JsonObject
                    val thumbUrl = ((thumbs?.get("high") ?: thumbs?.get("medium") ?: thumbs?.get("default")) as? JsonObject)
                        ?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                    val cd = o["contentDetails"] as? JsonObject
                    val durSec = YouTubeLikedClassifier.parseIsoDurationSec((cd?.get("duration") as? JsonPrimitive)?.contentOrNull)
                    val td = o["topicDetails"] as? JsonObject
                    val topics = (td?.get("topicCategories") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                    out += YouTubeLikedClassifier.LikedVideo(
                        videoId = vid,
                        title = title,
                        channelTitle = channel,
                        categoryId = catId,
                        durationSec = durSec,
                        tags = tags,
                        topicCategories = topics,
                        thumbnailUrl = thumbUrl,
                    )
                }
                onProgress(out.size)
                pageToken = (root["nextPageToken"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (pageToken.isEmpty()) return out
            }
        }
        return out
    }

    /** Real [YouTubeAutoSync.Api] backed by the official YouTube Data API v3. */
    class HttpApi(private val token: String) : YouTubeAutoSync.Api {
        private fun req(url: String) = Request.Builder().url(url).header("Authorization", "Bearer $token")

        override fun getRatings(videoIds: List<String>): Map<String, String> {
            if (videoIds.isEmpty()) return emptyMap()
            val ids = URLEncoder.encode(videoIds.take(50).joinToString(","), "UTF-8")
            http.newCall(req("$YT_API/videos/getRating?id=$ids").get().build()).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) throw YouTubeAutoSync.HttpError(res.code, "videos.getRating HTTP ${res.code}: ${body.take(300)}")
                val items = json.parseToJsonElement(body).jsonObject["items"] as? JsonArray ?: return emptyMap()
                return items.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    val vid = (o["videoId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    vid to ((o["rating"] as? JsonPrimitive)?.contentOrNull ?: "none")
                }.toMap()
            }
        }

        override fun rate(videoId: String, rating: String): Int {
            val url = "$YT_API/videos/rate?id=${URLEncoder.encode(videoId, "UTF-8")}&rating=$rating"
            http.newCall(req(url).post(ByteArray(0).toRequestBody(null)).build()).execute().use { res ->
                if (!res.isSuccessful) DebugLog.info("videos.rate($videoId,$rating) HTTP ${res.code}: ${res.body?.string().orEmpty().take(300)}")
                return res.code
            }
        }

        override fun listPlaylistItems(playlistId: String): Map<String, String>? {
            val out = LinkedHashMap<String, String>()
            var pageToken = ""
            repeat(40) {
                val pt = if (pageToken.isNotEmpty()) "&pageToken=${URLEncoder.encode(pageToken, "UTF-8")}" else ""
                val url = "$YT_API/playlistItems?part=id,contentDetails&maxResults=50&playlistId=${URLEncoder.encode(playlistId, "UTF-8")}$pt"
                http.newCall(req(url).get().build()).execute().use { res ->
                    val body = res.body?.string().orEmpty()
                    if (res.code == 404) return null
                    if (!res.isSuccessful) throw YouTubeAutoSync.HttpError(res.code, "playlistItems.list HTTP ${res.code}: ${body.take(300)}")
                    val root = json.parseToJsonElement(body).jsonObject
                    for (el in (root["items"] as? JsonArray).orEmpty()) {
                        val o = el as? JsonObject ?: continue
                        val itemId = (o["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                        val vid = ((o["contentDetails"] as? JsonObject)?.get("videoId") as? JsonPrimitive)?.contentOrNull ?: continue
                        out.putIfAbsent(vid, itemId)
                    }
                    pageToken = (root["nextPageToken"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (pageToken.isEmpty()) return out
                }
            }
            return out
        }

        override fun insertPlaylistItem(playlistId: String, videoId: String): Int =
            this@YouTubeExporter.insertPlaylistItem(token, playlistId, videoId)

        override fun deletePlaylistItem(playlistItemId: String): Int {
            val url = "$YT_API/playlistItems?id=${URLEncoder.encode(playlistItemId, "UTF-8")}"
            http.newCall(req(url).delete().build()).execute().use { res -> return res.code }
        }

        override fun createPlaylist(title: String): String = try {
            this@YouTubeExporter.createPlaylist(token, title, description = "Kept in sync by Music Finder", privacy = "private").id
        } catch (e: CreatePlaylistError) {
            throw YouTubeAutoSync.HttpError(e.code, e.message ?: "playlists.insert failed")
        }
    }

    class CreatePlaylistError(val code: Int, message: String) : Exception(message)
}
