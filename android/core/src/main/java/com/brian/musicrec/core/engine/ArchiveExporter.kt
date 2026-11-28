package com.brian.musicrec.core.engine

import com.brian.musicrec.core.DialState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Perpetual archival & posterity exporter (pure Kotlin in `:core`, zero external lock-in).
 *
 * Produces:
 *  - RFC-4180 CSVs (Liked & Loved, Full Rating History, Friends, and per-playlist CSVs)
 *  - Standard `#EXTM3U` playlists (portable to Plex, VLC, Jellyfin, Soundiiz, TuneMyMusic)
 *  - Learned model weights + Affinity taste summary JSON
 *  - Complete dated Posterity `.zip` archive (CSVs + M3U8s + lossless SyncSnapshot JSON +
 *    learned model weights + optional raw SQLite DB copy + human-readable README.txt)
 */
object ArchiveExporter {
    private val ISO_FMT: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    data class TrackExportRow(
        val ratedAt: Double,
        val artist: String,
        val title: String,
        val album: String,
        val releaseDate: String,
        val personalRating: String,
        val playlists: List<String>,
        val friendsRating: String,
        val groupReaction: String,
        val cluster: String,
        val tags: List<String>,
        val videoId: String,
        val ytmUrl: String,
        val deezerTrackId: String,
        val confidence: Double?,
        val lane: String,
        val why: String,
    )

    private fun csvCell(raw: String?): String {
        val s = raw ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else s
    }

    private fun isoTime(epochSec: Double): String =
        if (epochSec <= 0.0) "" else runCatching {
            ISO_FMT.format(Instant.ofEpochMilli((epochSec * 1000.0).toLong()).atOffset(ZoneOffset.UTC))
        }.getOrDefault("")

    private fun collectRows(
        store: EngineStore,
        scope: String, // "liked_and_loved" | "all" | "friends" | "bucket:<id>"
    ): List<TrackExportRow> {
        val resolves = store.allResolves(10_000).associateBy { it.key }
        val corrections = store.allCorrections().associateBy { it.key }
        val buckets = store.buckets(includeArchived = false).filter { it.ownerId == "self" }.associateBy { it.id }

        // Latest bucket rating per (key -> mapOf(bucketId -> BucketEntryRow))
        val keyBuckets = HashMap<String, LinkedHashMap<String, BucketEntryRow>>()
        for (e in store.allBucketEntries(50_000)) {
            if (e.bucketId !in buckets) continue
            keyBuckets.getOrPut(e.key) { LinkedHashMap() }[e.bucketId] = e
        }

        // Latest group reaction from feedback_events
        val groupReactions = HashMap<String, String>()
        for (f in store.feedbackRows("profile_judgment")) {
            val obj = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(f.detail) as? JsonObject
            }.getOrNull() ?: continue
            if (JsonCodec.str(obj, "profile") == "audience:group") {
                groupReactions[f.key] = JsonCodec.str(obj, "reaction", JsonCodec.str(obj, "rating"))
            }
        }

        fun resolveVid(key: String, fallback: String = "", cand: Candidate? = null): String =
            corrections[key]?.videoId?.takeIf { it.length == 11 }
                ?: fallback.takeIf { it.length == 11 }
                ?: resolves[key]?.videoId?.takeIf { it.length == 11 }
                ?: store.seedVideoId(key)?.takeIf { it.length == 11 }
                ?: cand?.let { YouTubeIds.extract(it.youtubeUrl) ?: it.externalIds["youtube"] ?: it.externalIds["youtube_id"] }?.takeIf { it.length == 11 }
                ?: ""

        fun buildRow(
            key: String, artist: String, title: String, personalRating: String, ratedAt: Double,
            lane: String, cluster: String, confidence: Double?, fallbackEntry: BucketEntryRow? = null,
        ): TrackExportRow {
            val cand = store.candidateByKey(key)
            val bMap = keyBuckets[key].orEmpty()
            val posPlaylists = bMap.entries
                .filter { it.value.rating == "love" || it.value.rating == "like" }
                .mapNotNull { buckets[it.key]?.name }
                .distinct()
            val frRating = bMap[LocalEngine.FRIENDS_BUCKET_ID]?.rating?.takeIf { it != "removed" } ?: ""
            val tags = cand?.tags?.takeIf { it.isNotEmpty() }
                ?: fallbackEntry?.let { SocialProfile.parseTagsJson(it.tagsJson) }?.takeIf { it.isNotEmpty() }
                ?: store.meta("feat:$key")?.split('\u0001')
                    ?.filter { it.startsWith("tag:") }?.map { it.removePrefix("tag:") }
                ?: emptyList()
            val vid = resolveVid(key, fallbackEntry?.videoId ?: "", cand)
            val ytmUrl = if (vid.length == 11) YouTubeIds.watchUrl(vid) else YouTubeIds.searchUrl(artist, title)
            val lastLog = store.lastLog(key)
            return TrackExportRow(
                ratedAt = ratedAt,
                artist = artist,
                title = title,
                album = cand?.album?.ifEmpty { fallbackEntry?.album ?: "" } ?: (fallbackEntry?.album ?: ""),
                releaseDate = cand?.releaseDate?.ifEmpty { fallbackEntry?.releaseDate ?: "" } ?: (fallbackEntry?.releaseDate ?: ""),
                personalRating = personalRating,
                playlists = posPlaylists,
                friendsRating = frRating,
                groupReaction = groupReactions[key] ?: "",
                cluster = cluster.ifEmpty { cand?.cluster ?: "" },
                tags = tags,
                videoId = vid,
                ytmUrl = ytmUrl,
                deezerTrackId = cand?.externalIds?.get("deezer_track") ?: "",
                confidence = confidence,
                lane = lane,
                why = lastLog?.why ?: "",
            )
        }

        if (scope.startsWith("bucket:") || scope == "friends") {
            val bid = if (scope == "friends") LocalEngine.FRIENDS_BUCKET_ID else scope.removePrefix("bucket:")
            val latestPersonal = LinkedHashMap<String, RatingRow>()
            for (r in store.ratings(100_000)) {
                if (r.key !in latestPersonal) latestPersonal[r.key] = r
            }
            val latestBucket = LinkedHashMap<String, BucketEntryRow>()
            for (e in store.bucketEntries(bid)) latestBucket[e.key] = e
            return latestBucket.values
                .filter { it.rating == "love" || it.rating == "like" }
                .sortedWith(compareByDescending<BucketEntryRow> { if (it.rating == "love") 2 else 1 }.thenByDescending { it.createdAt })
                .map { e ->
                    val pr = latestPersonal[e.key]
                    buildRow(e.key, e.artist, e.title, pr?.rating ?: "", e.createdAt, pr?.lane ?: "", pr?.cluster ?: "", pr?.predictedConfidence, e)
                }
        }

        val seen = HashSet<String>()
        val out = ArrayList<TrackExportRow>()
        for (r in store.ratings(100_000)) {
            if (scope == "liked_and_loved") {
                if (!seen.add(r.key)) continue
                if (r.rating != "love" && r.rating != "like") continue
            }
            out += buildRow(r.key, r.artist, r.title, r.rating, r.createdAt, r.lane, r.cluster, r.predictedConfidence)
        }
        return out
    }

    /** Export RFC-4180 CSV for `liked_and_loved`, `all`, `friends`, or `bucket:<id>`. */
    fun exportCsv(store: EngineStore, scope: String = "liked_and_loved"): String {
        val sb = StringBuilder()
        sb.appendLine(
            "rated_at_iso,artist,title,album,release_date,personal_rating,playlists,friends_rating," +
                "group_reaction,cluster,tags,youtube_video_id,youtube_music_url,deezer_track_id,confidence,lane,why",
        )
        for (r in collectRows(store, scope)) {
            val cols = listOf(
                isoTime(r.ratedAt), r.artist, r.title, r.album, r.releaseDate,
                r.personalRating, r.playlists.joinToString("; "), r.friendsRating, r.groupReaction,
                r.cluster, r.tags.joinToString("; "), r.videoId, r.ytmUrl, r.deezerTrackId,
                r.confidence?.let { "%.3f".format(it) } ?: "", r.lane, r.why,
            )
            sb.appendLine(cols.joinToString(",") { csvCell(it) })
        }
        return sb.toString()
    }

    /** Export standard `#EXTM3U` playlist file (compatible with VLC, Plex, Soundiiz, TuneMyMusic, etc.). */
    fun exportM3u8(store: EngineStore, scope: String = "liked_and_loved", playlistTitle: String = "Music Finder"): String {
        val sb = StringBuilder()
        sb.appendLine("#EXTM3U")
        sb.appendLine("#PLAYLIST:$playlistTitle")
        for (r in collectRows(store, scope)) {
            sb.appendLine("#EXTINF:-1,${r.artist} - ${r.title}")
            sb.appendLine(r.ytmUrl)
        }
        return sb.toString()
    }

    /** Export human-inspectable learned model weights + Affinity top tags/artists snapshot. */
    fun exportModelWeightsJson(store: EngineStore, now: Double): String {
        val active = Affinity.activeJudgments(
            store.ratings(100_000).asReversed().map { r ->
                val feats = store.meta("feat:${r.key}")?.split('\u0001')?.filter { it.isNotEmpty() }
                    ?: Affinity.features(r.artist, emptyList(), r.cluster, null)
                Affinity.Judgment(r.key, r.rating, feats)
            },
        )
        val stats = Affinity.stats(active)
        val topTags = stats.n.keys.filter { it.startsWith("tag:") }
            .map { f ->
                val nf = stats.n[f] ?: 0.0
                val sf = stats.s[f] ?: 0.0
                Triple(f.removePrefix("tag:"), nf, sf / (nf + (Affinity.KAPPA["tag"] ?: 4.0)))
            }
            .sortedByDescending { it.third }
        val topArtists = stats.n.keys.filter { it.startsWith("artist:") }
            .map { f ->
                val nf = stats.n[f] ?: 0.0
                val sf = stats.s[f] ?: 0.0
                Triple(f.removePrefix("artist:"), nf, sf / (nf + (Affinity.KAPPA["artist"] ?: 2.5)))
            }
            .sortedByDescending { it.third }

        return buildJsonObject {
            put("format", "musicfinder-model-weights")
            put("engine_version", EngineConfig.VERSION)
            put("model_version", Affinity.MODEL_VERSION)
            put("exported_at", now)
            put("active_ratings_count", active.size)
            put("top_tags", buildJsonArray {
                topTags.take(100).forEach { (tag, n, mean) ->
                    add(buildJsonObject { put("tag", tag); put("count", n); put("shrunk_affinity", Py.round(mean, 4)) })
                }
            })
            put("top_artists", buildJsonArray {
                topArtists.take(100).forEach { (artist, n, mean) ->
                    add(buildJsonObject { put("artist", artist); put("count", n); put("shrunk_affinity", Py.round(mean, 4)) })
                }
            })
            put("beta_weights", buildJsonArray {
                store.allWeightRows().forEach { (k, row) ->
                    add(buildJsonObject {
                        put("scope", k.first); put("feature", k.second)
                        put("alpha", Py.round(row.alpha, 4)); put("beta", Py.round(row.beta, 4))
                        put("weight", Py.round(row.weight, 4))
                    })
                }
            })
        }.toString()
    }

    private fun safeFileName(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "playlist" }

    /**
     * Build a complete, self-contained Posterity `.zip` archive in memory (includes CSVs, M3U8s,
     * lossless SyncSnapshot v2 JSON, learned model weights, optional raw SQLite DB, and README.txt).
     */
    fun buildPosterityZip(
        store: EngineStore,
        dials: DialState,
        settings: Map<String, String> = emptyMap(),
        settingsUpdatedAt: Double = 0.0,
        now: Double,
        sqliteDbFile: File? = null,
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            fun addText(path: String, text: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(text.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            addText("liked_and_loved.csv", exportCsv(store, "liked_and_loved"))
            addText("all_ratings_history.csv", exportCsv(store, "all"))
            addText("friends_songs.csv", exportCsv(store, "friends"))
            addText("liked_and_loved.m3u8", exportM3u8(store, "liked_and_loved", "Music Finder — Liked & Loved"))

            for (b in store.buckets(includeArchived = false).filter { it.ownerId == "self" }) {
                val slug = safeFileName(b.name)
                val csv = exportCsv(store, "bucket:${b.id}")
                if (csv.lines().size > 2) {
                    addText("playlists/$slug.csv", csv)
                    addText("playlists/$slug.m3u8", exportM3u8(store, "bucket:${b.id}", "Music Finder — ${b.name}"))
                }
            }

            addText("profile_sync_snapshot.json", SyncSnapshot.export(store, dials, settings, settingsUpdatedAt, now))
            addText("learned_model_weights.json", exportModelWeightsJson(store, now))
            addText(
                "README.txt",
                """
                Music Finder — Perpetual Posterity Archive
                Generated: ${isoTime(now)}
                Engine: ${EngineConfig.VERSION} (${Affinity.MODEL_VERSION})

                Contents:
                - liked_and_loved.csv         : All currently Loved & Liked tracks (Excel / Sheets ready)
                - all_ratings_history.csv     : Complete chronological rating log (Love, Like, Meh, Dislike, Skip)
                - friends_songs.csv           : Tracks tagged for Friends Mode
                - liked_and_loved.m3u8        : Standard M3U8 playlist with YouTube Music URLs
                - playlists/*.csv, *.m3u8     : Individual custom vibe playlists
                - profile_sync_snapshot.json  : Lossless full backup (re-importable into Music Finder Settings → Import)
                - learned_model_weights.json  : Snapshot of learned Beta posteriors & top Affinity tags/artists
                - musicfinder_engine.db       : Raw SQLite database copy (when exported from Android device)
                """.trimIndent() + "\n",
            )

            if (sqliteDbFile != null && sqliteDbFile.exists() && sqliteDbFile.isFile) {
                zos.putNextEntry(ZipEntry("musicfinder_engine.db"))
                sqliteDbFile.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
