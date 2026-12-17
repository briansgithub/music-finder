package com.brian.musicrec.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

/**
 * One persistent, rate-limited request queue for every optional online call the
 * phone makes (MusicBrainz, Last.fm, Deezer, ListenBrainz, iTunes, Odesli).
 * Persistent HTTP cache, daily request budget, per-host exponential back-off
 * (survives restarts), minimum gaps per host, and a compliant User-Agent.
 * Never touches any Google account or YouTube audio stream.
 */
class RequestQueue(
    private val store: EngineStore,
    private val net: NetFetcher?,
    private val clock: () -> Double,
    private val log: (String) -> Unit = {},
    var dailyBudget: Int = 3000,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    companion object {
        const val USER_AGENT = "MusicFinderAndroid/0.6.0 (personal non-commercial music recommender; https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting)"
        val HOST_GAP_SEC = mapOf(
            "musicbrainz.org" to 1.1,
            "ws.audioscrobbler.com" to 0.25,
            "api.deezer.com" to 0.30,
            "labs.api.listenbrainz.org" to 0.60,
            "api.listenbrainz.org" to 0.60,
            "itunes.apple.com" to 0.50,
            "api.song.link" to 6.5,
        )
        const val BACKOFF_BASE_SEC = 60.0
        const val BACKOFF_MAX_SEC = 6 * 3600.0
    }

    private val hostLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val metaLock = Any()
    private val lastAt = java.util.concurrent.ConcurrentHashMap<String, Double>()
    @Volatile var lastSkipReason: String = ""
        private set

    private fun host(url: String) = url.substringAfter("://").substringBefore('/')
    private fun dayKey() = "rq_budget:${(clock() / 86400).toLong()}"

    fun usedToday(): Int = synchronized(metaLock) { store.meta(dayKey())?.toIntOrNull() ?: 0 }
    fun budgetLeft(): Int = maxOf(0, dailyBudget - usedToday())

    fun backoffUntil(host: String): Double = synchronized(metaLock) {
        store.meta("rq_backoff:$host")?.substringBefore('|')?.toDoubleOrNull() ?: 0.0
    }
    private fun backoffLevel(host: String): Int = synchronized(metaLock) {
        store.meta("rq_backoff:$host")?.substringAfter('|', "0")?.toIntOrNull() ?: 0
    }

    /**
     * GET [url]; cached under [cacheKey] for [ttlSec] (0 = no cache). Returns null when
     * skipped (no network, budget spent, host in back-off) or on error — see [lastSkipReason].
     * When [bypassDailyBudget] is true (e.g. interactive 30s preview lookup), per-host rate limits
     * and back-off still apply, but background refill exhaustion cannot starve playback.
     */
    fun get(
        url: String,
        cacheKey: String? = null,
        ttlSec: Long = 0,
        headers: Map<String, String> = emptyMap(),
        bypassDailyBudget: Boolean = false,
    ): String? = fetch(url, cacheKey, ttlSec, headers, bypassDailyBudget).first

    /** Like [get] but throws with the skip/error reason (thread-safe reason, for the video resolver). */
    fun getOrThrow(url: String, headers: Map<String, String> = emptyMap()): String {
        val (body, reason) = fetch(url, null, 0, headers, bypassDailyBudget = false)
        return body ?: throw IllegalStateException("request queue: $reason")
    }

    fun status(): Map<String, Any> = mapOf(
        "used_today" to usedToday(), "daily_budget" to dailyBudget,
        "backoff" to HOST_GAP_SEC.keys.associateWith { h -> maxOf(0.0, backoffUntil(h) - clock()).toLong() },
        "user_agent" to USER_AGENT,
    )

    private fun fetch(
        url: String,
        cacheKey: String?,
        ttlSec: Long,
        headers: Map<String, String>,
        bypassDailyBudget: Boolean,
    ): Pair<String?, String> {
        cacheKey?.let { k ->
            synchronized(metaLock) { store.httpCacheGet("rq:$k", clock()) }?.let { return it to "" }
        }
        val n = net ?: run { lastSkipReason = "offline"; return null to "offline" }
        val h = host(url)
        val hostLock = hostLocks.computeIfAbsent(h) { Any() }
        synchronized(hostLock) {
            cacheKey?.let { k ->
                synchronized(metaLock) { store.httpCacheGet("rq:$k", clock()) }?.let { return it to "" }
            }
            val now = clock()
            val until = backoffUntil(h)
            if (now < until && until - now <= BACKOFF_MAX_SEC) { lastSkipReason = "backoff:$h"; return null to "backoff:$h" }
            if (!bypassDailyBudget) {
                val allowed = synchronized(metaLock) {
                    if (budgetLeft() <= 0) false
                    else {
                        store.setMeta(dayKey(), (usedToday() + 1).toString())
                        true
                    }
                }
                if (!allowed) { lastSkipReason = "daily_budget"; return null to "daily_budget" }
            }
            val gap = HOST_GAP_SEC[h] ?: 0.5
            val wait = (gap - (now - (lastAt[h] ?: 0.0))).coerceIn(0.0, gap)
            if (wait > 0) sleeper((wait * 1000).toLong())
            try {
                val body = n.get(url, mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json") + headers)
                synchronized(metaLock) {
                    store.setMeta("rq_backoff:$h", "0|0")
                    cacheKey?.let { store.httpCacheSet("rq:$it", body, ttlSec, clock()) }
                }
                lastSkipReason = ""
                return body to ""
            } catch (e: Exception) {
                val m = (e.message ?: "").lowercase()
                if (listOf("429", "503", "502", "504", "500", "timeout", "timed out").any { it in m }) {
                    val lvl = backoffLevel(h) + 1
                    val sec = minOf(BACKOFF_MAX_SEC, BACKOFF_BASE_SEC * (1 shl minOf(lvl - 1, 10)))
                    synchronized(metaLock) {
                        store.setMeta("rq_backoff:$h", "${clock() + sec}|$lvl")
                    }
                    log("queue: $h back-off ${sec.toLong()} s after: ${e.message}")
                }
                lastSkipReason = "error:${e.message}"
                return null to "error:${e.message}"
            } finally {
                lastAt[h] = clock()
            }
        }
    }
}

/**
 * Multi-source on-device collaborative discovery & metadata enrichment (no AI/LLM, no Google account):
 *  - Deezer (no key): related artists (2-hop discovery), top tracks with 30s previews & artwork,
 *    album genres/labels/dates, and recent releases for Fresh.
 *  - ListenBrainz Labs (no key): real listening-session collaborative similar artists + MB tags.
 *  - Last.fm (optional API key): track.getSimilar (direct track-level CF), artist.getSimilar,
 *    artist.getTopTracks, track/artist.getTopTags, and listener counts for BroadAppeal.
 *  - MusicBrainz (no key): artist tags + new recordings (`firstreleasedate` in last 90d).
 *  - iTunes Search (no key): artwork (600x600), legal 30s AAC preview, genre & release date backfill.
 * Every request goes through [RequestQueue]. Returns an auditable funnel.
 */
class Refill(
    private val store: EngineStore,
    private val queue: RequestQueue,
    private val clock: () -> Double,
    private val today: () -> LocalDate,
    private val log: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        private const val LB_ALGO =
            "session_based_days_7500_session_300_contribution_5_threshold_10_limit_100_filter_true_skip_30"
        private val JUNK_LFM_TAGS = setOf(
            "seen live", "favorite", "favorites", "favourite", "favourites", "my favorite",
            "awesome", "love", "loved", "cool", "good", "great", "best", "beautiful", "nice",
            "spotify", "under 2000 listeners", "all", "music", "songs", "tracks", "albums",
            "00s", "90s", "80s", "70s", "60s", "10s", "20s", "2020s", "male vocalists", "female vocalists",
        )

        fun cleanCrowdTags(raw: List<String>, maxTags: Int = 8): List<String> {
            val out = ArrayList<String>()
            val seen = HashSet<String>()
            for (t in raw) {
                val n = Py.collapseWs(t.trim())
                if (n.length < 2 || n.length > 32) continue
                val cf = Py.casefold(n)
                if (cf in JUNK_LFM_TAGS || cf.all { it.isDigit() }) continue
                if (!Sanitize.isVocabEligible(n, "tag")) continue
                if (seen.add(cf)) out += n.lowercase()
                if (out.size >= maxTags) break
            }
            return out
        }
    }

    data class Report(val funnel: Map<String, Map<String, Int>>, val notes: List<String>) {
        fun added(): Int = funnel.values.sumOf { it["added"] ?: 0 }
        fun enriched(): Int = funnel.values.sumOf { it["enriched"] ?: 0 }
    }

    private fun q(s: String) = YouTubeIds.quotePlus(s)
    private fun parse(body: String?): JsonObject? = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
    private fun parseArray(body: String?): JsonArray? = body?.let { runCatching { json.parseToJsonElement(it) as? JsonArray }.getOrNull() }
    private fun JsonElement?.str(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull ?: ""
    private fun JsonElement?.dbl(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.doubleOrNull
    private fun arrOf(e: JsonElement?): List<JsonElement> = when (e) {
        is JsonArray -> e.toList()
        is JsonObject -> listOf(e)
        else -> emptyList()
    }

    private fun <T> rotateSlice(items: List<T>, cursorKey: String, count: Int, advance: Boolean): List<T> {
        if (items.isEmpty() || count <= 0) return emptyList()
        val start = (store.meta(cursorKey)?.toIntOrNull() ?: 0) % items.size
        val out = ArrayList<T>(minOf(count, items.size))
        for (i in 0 until minOf(count, items.size)) {
            out += items[(start + i) % items.size]
        }
        if (advance) {
            store.setMeta(cursorKey, ((start + out.size) % items.size).toString())
        }
        return out
    }

    /** Fetch artist folksonomy tags from Last.fm (when key present) + MusicBrainz, cached 30d. */
    private fun fetchArtistTags(artist: String, lastfmKey: String, mbid: String? = null): List<String> {
        val ak = Affinity.artistKey(artist)
        val raw = ArrayList<String>()
        if (lastfmKey.isNotBlank()) {
            val base = "https://ws.audioscrobbler.com/2.0/?format=json&api_key=${q(lastfmKey)}"
            val body = queue.get("$base&method=artist.gettoptags&artist=${q(artist)}", "lfm:atags:$ak", 30L * 86400)
            for (t in arrOf(parse(body)?.get("toptags")?.let { (it as? JsonObject)?.get("tag") }).take(8)) {
                val name = t.str("name")
                if (name.isNotEmpty()) raw += name
            }
        }
        if (raw.isEmpty() && !mbid.isNullOrEmpty()) {
            val body = queue.get("https://musicbrainz.org/ws/2/artist/$mbid?fmt=json&inc=tags", "mb:atags:$mbid", 30L * 86400)
            for (t in arrOf(parse(body)?.get("tags")).take(8)) {
                val name = t.str("name")
                if (name.isNotEmpty()) raw += name
            }
        }
        return cleanCrowdTags(raw)
    }

    /** Fetch Deezer album details (cached 90d) for genre tags, release date, label, artwork. */
    private data class DzAlbumMeta(val tags: List<String>, val releaseDate: String, val label: String, val artwork: String)

    private fun deezerAlbumMeta(albumId: String): DzAlbumMeta? {
        if (albumId.isEmpty()) return null
        val o = parse(queue.get("https://api.deezer.com/album/$albumId", "dz:album:$albumId", 90L * 86400)) ?: return null
        val genres = arrOf((o["genres"] as? JsonObject)?.get("data")).mapNotNull { it.str("name").ifEmpty { null } }
        val art = o.str("cover_big").ifEmpty { o.str("cover_medium") }
        return DzAlbumMeta(cleanCrowdTags(genres), o.str("release_date"), o.str("label"), art)
    }

    private fun deezerArtistId(artist: String): Pair<String, String>? {
        val ak = Affinity.artistKey(artist)
        val o = parse(queue.get("https://api.deezer.com/search/artist?q=${q(artist)}&limit=3", "dz:sartist:$ak", 30L * 86400))
            ?: return null
        val items = arrOf(o["data"])
        val hit = items.firstOrNull { Affinity.artistKey(it.str("name")) == ak } ?: items.firstOrNull() ?: return null
        val id = hit.str("id")
        val name = hit.str("name")
        return if (id.isNotEmpty() && Sanitize.isPlausibleArtist(name)) id to name else null
    }

    private fun deezerTopTracks(artistId: String, artistName: String, relatedTo: List<String>, limit: Int, extraSignal: Pair<String, Double>? = null): List<Candidate> {
        val o = parse(queue.get("https://api.deezer.com/artist/$artistId/top?limit=$limit", "dz:top:$artistId:$limit", 14L * 86400))
            ?: return emptyList()
        val out = ArrayList<Candidate>()
        for (e in arrOf(o["data"])) {
            val title = e.str("title")
            val artObj = e as? JsonObject ?: continue
            val aName = artObj["artist"].str("name").ifEmpty { artistName }
            val alb = artObj["album"] as? JsonObject
            val albumTitle = alb.str("title")
            val albumId = alb.str("id")
            val artUrl = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
            val preview = e.str("preview")
            val rank = e.dbl("rank")
            val trackId = e.str("id")
            val meta = if (albumId.isNotEmpty()) deezerAlbumMeta(albumId) else null
            val sigs = linkedMapOf("deezer" to 0.9, "artist_overlap" to if (relatedTo.size > 1) 0.7 else 0.5)
            extraSignal?.let { sigs[it.first] = it.second }
            val ext = linkedMapOf<String, String>()
            if (trackId.isNotEmpty()) ext["deezer_track"] = trackId
            ext["deezer_artist"] = artistId
            if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
            meta?.artwork?.takeIf { it.isNotEmpty() && ext["artwork_url"].isNullOrEmpty() }?.let { ext["artwork_url"] = it }
            meta?.label?.takeIf { it.isNotEmpty() }?.let { ext["label"] = it }
            val c = Candidate(
                artist = aName,
                title = title,
                album = albumTitle,
                releaseDate = meta?.releaseDate ?: "",
                sourceSignals = sigs,
                tags = meta?.tags ?: emptyList(),
                relatedToArtists = relatedTo,
                popularity = rank,
                externalIds = ext,
                previewUrl = preview,
            )
            out += c
        }
        return out
    }

    /** Targeted refill for Seed Radio mode: pulls track-similar + related-artist candidates anchored on one track. */
    fun refillForTrack(lastfmKey: String, artist: String, title: String, maxNew: Int = 30): Report {
        val notes = ArrayList<String>()
        val funnel = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        fun bump(src: String, k: String, n: Int = 1) { funnel.getOrPut(src) { linkedMapOf() }.merge(k, n, Int::plus) }
        val blocked = store.blockedKeys()
        val blockedVids = store.blockedVideoIds()
        val skip = SeedImporter.skipList(store)
        val inPool = HashSet<String>().apply { for (l in listOf("proven", "fresh")) store.candidates(l).forEach { add(it.key()) } }
        var added = 0

        fun offer(src: String, c: Candidate) {
            bump(src, "fetched")
            val k = c.key()
            when {
                c.artist.isBlank() || c.title.isBlank() -> bump(src, "rejected_empty")
                k in inPool -> bump(src, "rejected_duplicate")
                !SeedImporter.cleanCandidate(c, skip, blocked, blockedVids) -> bump(src, "rejected_blocked_or_junk")
                added >= maxNew -> bump(src, "rejected_cap")
                else -> {
                    c.cluster = Clusters.assign(c.tags, c.artist, c.title)
                    store.putCandidate("proven", c); inPool += k; added++; bump(src, "added")
                }
            }
        }

        if (lastfmKey.isNotBlank()) {
            val base = "https://ws.audioscrobbler.com/2.0/?format=json&api_key=${q(lastfmKey)}"
            val body = queue.get("$base&method=track.getsimilar&artist=${q(artist)}&track=${q(title)}&limit=20",
                "lfm:similar:${normalizeKey(artist, title)}", 7L * 86400)
            for (e in arrOf(parse(body)?.get("similartracks")?.let { (it as? JsonObject)?.get("track") })) {
                val name = e.str("name"); val aName = (e as JsonObject)["artist"].str("name")
                val match = (e["match"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.5
                val tags = fetchArtistTags(aName, lastfmKey)
                offer("radio_lastfm_similar", Candidate(aName, name,
                    sourceSignals = linkedMapOf("lastfm" to match.coerceIn(0.3, 1.0), "lastfm_track_sim" to match.coerceIn(0.3, 1.0), "artist_overlap" to 0.6),
                    tags = tags, relatedToArtists = listOf(artist)))
            }
        }
        deezerArtistId(artist)?.let { (dzId, _) ->
            val relBody = queue.get("https://api.deezer.com/artist/$dzId/related?limit=10", "dz:rel:$dzId", 14L * 86400)
            for (r in arrOf(parse(relBody)?.get("data")).take(6)) {
                val rid = r.str("id"); val rName = r.str("name")
                if (rid.isEmpty() || !Sanitize.isPlausibleArtist(rName)) continue
                for (c in deezerTopTracks(rid, rName, listOf(artist), limit = 4)) offer("radio_deezer_related", c)
            }
        }
        notes += "radio seed: $artist – $title (+$added)"
        log("radio refill: $artist – $title added=$added")
        return Report(funnel, notes)
    }

    /** Targeted refill for a Taste Bucket (custom playlist or social friend): pulls similar tracks, related artists, & defining tags. */
    fun refillForBucket(
        lastfmKey: String,
        bucketTracks: List<Pair<String, String>>,
        maxNew: Int = 40,
        bucketTags: List<String> = emptyList(),
    ): Report {
        val notes = ArrayList<String>()
        val funnel = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        fun bump(src: String, k: String, n: Int = 1) { funnel.getOrPut(src) { linkedMapOf() }.merge(k, n, Int::plus) }
        val blocked = store.blockedKeys()
        val blockedVids = store.blockedVideoIds()
        val skip = SeedImporter.skipList(store)
        val inPool = HashSet<String>().apply { for (l in listOf("proven", "fresh")) store.candidates(l).forEach { add(it.key()) } }
        var added = 0

        fun offer(src: String, c: Candidate) {
            bump(src, "fetched")
            val k = c.key()
            when {
                c.artist.isBlank() || c.title.isBlank() -> bump(src, "rejected_empty")
                k in inPool -> bump(src, "rejected_duplicate")
                !SeedImporter.cleanCandidate(c, skip, blocked, blockedVids) -> bump(src, "rejected_blocked_or_junk")
                added >= maxNew -> bump(src, "rejected_cap")
                else -> {
                    c.cluster = Clusters.assign(c.tags, c.artist, c.title)
                    store.putCandidate("proven", c); inPool += k; added++; bump(src, "added")
                }
            }
        }

        val anchors = bucketTracks.distinctBy { normalizeKey(it.first, it.second) }.take(6)
        if (lastfmKey.isNotBlank()) {
            val base = "https://ws.audioscrobbler.com/2.0/?format=json&api_key=${q(lastfmKey)}"
            for ((a, t) in anchors.take(4)) {
                val body = queue.get("$base&method=track.getsimilar&artist=${q(a)}&track=${q(t)}&limit=12",
                    "lfm:similar:${normalizeKey(a, t)}", 7L * 86400)
                for (e in arrOf(parse(body)?.get("similartracks")?.let { (it as? JsonObject)?.get("track") })) {
                    val name = e.str("name"); val aName = (e as JsonObject)["artist"].str("name")
                    val match = (e["match"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.5
                    val tags = fetchArtistTags(aName, lastfmKey)
                    offer("bucket_lastfm_sim", Candidate(aName, name,
                        sourceSignals = linkedMapOf("lastfm" to match.coerceIn(0.3, 1.0), "lastfm_track_sim" to match.coerceIn(0.3, 1.0), "artist_overlap" to 0.6),
                        tags = tags, relatedToArtists = listOf(a)))
                }
            }
        }
        val artists = anchors.map { it.first }.filter { Sanitize.isPlausibleArtist(it) }.distinctBy { Affinity.artistKey(it) }.take(4)
        for (a in artists) {
            val (dzId, _) = deezerArtistId(a) ?: continue
            val relBody = queue.get("https://api.deezer.com/artist/$dzId/related?limit=8", "dz:rel:$dzId", 14L * 86400)
            for (r in arrOf(parse(relBody)?.get("data")).take(4)) {
                val rid = r.str("id"); val rName = r.str("name")
                if (rid.isEmpty() || !Sanitize.isPlausibleArtist(rName)) continue
                for (c in deezerTopTracks(rid, rName, listOf(a), limit = 3)) offer("bucket_deezer_rel", c)
            }
        }
        // Supplement with defining playlist tags/genres when artist-similar yield is modest
        if (added < maxNew / 2 && bucketTags.isNotEmpty()) {
            for (tag in bucketTags.distinct().take(3)) {
                if (added >= maxNew) break
                val dzBody = queue.get("https://api.deezer.com/search/track?q=${q(tag)}&limit=12", "dz:btag:${Py.casefold(tag)}", 3L * 86400)
                for (e in arrOf(parse(dzBody)?.get("data"))) {
                    val o = e as? JsonObject ?: continue
                    val alb = o["album"] as? JsonObject
                    val artUrl = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
                    val ext = linkedMapOf<String, String>()
                    o.str("id").takeIf { it.isNotEmpty() }?.let { ext["deezer_track"] = it }
                    o["artist"].str("id").takeIf { it.isNotEmpty() }?.let { ext["deezer_artist"] = it }
                    if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
                    offer("bucket_tag_deezer", Candidate(
                        artist = o["artist"].str("name"),
                        title = o.str("title"),
                        album = alb.str("title"),
                        sourceSignals = linkedMapOf("deezer" to 0.85, "tag_overlap" to 0.85),
                        tags = (listOf(tag) + cleanCrowdTags(listOf(tag))).distinct(),
                        popularity = o.dbl("rank"),
                        externalIds = ext,
                        previewUrl = o.str("preview"),
                    ))
                }
            }
        }
        notes += "bucket refill (+$added)"
        log("bucket refill: anchors=${anchors.size} tags=${bucketTags.take(3)} added=$added")
        return Report(funnel, notes)
    }

    /** On-demand genre refill: pulls real tracks for niche enabled genres so Feed Tuning never hits an empty pool. */
    fun refillForGenres(genres: Collection<String>, lastfmKey: String = "", maxNew: Int = 36): Report {
        val notes = ArrayList<String>()
        val funnel = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        fun bump(src: String, k: String, n: Int = 1) { funnel.getOrPut(src) { linkedMapOf() }.merge(k, n, Int::plus) }
        val blocked = store.blockedKeys()
        val blockedVids = store.blockedVideoIds()
        val skip = SeedImporter.skipList(store)
        val inPool = HashSet<String>().apply { for (l in listOf("proven", "fresh")) store.candidates(l).forEach { add(it.key()) } }
        var added = 0

        fun offer(src: String, c: Candidate) {
            bump(src, "fetched")
            val k = c.key()
            when {
                c.artist.isBlank() || c.title.isBlank() -> bump(src, "rejected_empty")
                k in inPool -> bump(src, "rejected_duplicate")
                !SeedImporter.cleanCandidate(c, skip, blocked, blockedVids) -> bump(src, "rejected_blocked_or_junk")
                added >= maxNew -> bump(src, "rejected_cap")
                else -> {
                    c.cluster = Clusters.assign(c.tags, c.artist, c.title)
                    store.putCandidate("proven", c); inPool += k; added++; bump(src, "added")
                }
            }
        }

        val cleanGenres = genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(6)
        for (g in cleanGenres) {
            if (added >= maxNew) break
            val dzBody = queue.get("https://api.deezer.com/search/track?q=${q(g)}&limit=18", "dz:genre:$g", 3L * 86400)
            var foundForGenre = 0
            for (e in arrOf(parse(dzBody)?.get("data"))) {
                val o = e as? JsonObject ?: continue
                val title = o.str("title")
                val artist = o["artist"].str("name")
                val alb = o["album"] as? JsonObject
                val artUrl = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
                val ext = linkedMapOf<String, String>()
                val trId = o.str("id"); if (trId.isNotEmpty()) ext["deezer_track"] = trId
                val arId = o["artist"].str("id"); if (arId.isNotEmpty()) ext["deezer_artist"] = arId
                if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
                val c = Candidate(
                    artist = artist, title = title, album = alb.str("title"),
                    sourceSignals = linkedMapOf("deezer" to 0.85, "tag_overlap" to 0.8),
                    tags = (listOf(g) + cleanCrowdTags(listOf(g))).distinct(),
                    popularity = o.dbl("rank"), externalIds = ext, previewUrl = o.str("preview"),
                )
                val before = added
                offer("genre_deezer", c)
                if (added > before) foundForGenre++
            }
            if (foundForGenre < 4 && added < maxNew) {
                val itBody = queue.get("https://itunes.apple.com/search?term=${q(g)}&media=music&entity=song&limit=15", "it:genre:$g", 3L * 86400)
                for (e in arrOf(parse(itBody)?.get("results"))) {
                    val o = e as? JsonObject ?: continue
                    val art = o.str("artworkUrl100").replace("100x100bb", "600x600bb")
                    val ext = linkedMapOf<String, String>()
                    if (art.isNotEmpty()) ext["artwork_url"] = art
                    val tvu = o.str("trackViewUrl"); if (tvu.isNotEmpty()) ext["itunes_url"] = tvu
                    val g2 = o.str("primaryGenreName")
                    val c = Candidate(
                        artist = o.str("artistName"), title = o.str("trackName"),
                        album = o.str("collectionName"), releaseDate = o.str("releaseDate").take(10),
                        sourceSignals = linkedMapOf("deezer" to 0.7, "tag_overlap" to 0.8),
                        tags = (listOf(g) + cleanCrowdTags(listOf(g, g2))).distinct(),
                        externalIds = ext, previewUrl = o.str("previewUrl"),
                    )
                    offer("genre_itunes", c)
                }
            }
        }
        notes += "genre refill (${cleanGenres.joinToString(", ")}): +$added"
        log("genre refill: genres=$cleanGenres added=$added")
        return Report(funnel, notes)
    }

    fun run(
        lastfmKey: String,
        likedTracks: List<Pair<String, String>>,
        likedArtists: List<String>,
        maxNew: Int = 120,
        seedTracks: List<Pair<String, String>> = emptyList(),
        enableExtendedSources: Boolean = true,
    ): Report {
        val notes = ArrayList<String>()
        val funnel = LinkedHashMap<String, LinkedHashMap<String, Int>>()
        fun bump(src: String, k: String, n: Int = 1) { funnel.getOrPut(src) { linkedMapOf() }.merge(k, n, Int::plus) }
        val blocked = store.blockedKeys()
        val blockedVids = store.blockedVideoIds()
        val skip = SeedImporter.skipList(store)
        val inPool = HashSet<String>().apply { for (l in listOf("proven", "fresh")) store.candidates(l).forEach { add(it.key()) } }
        var added = 0

        fun offer(src: String, lane: String, c: Candidate) {
            bump(src, "fetched")
            val k = c.key()
            when {
                c.artist.isBlank() || c.title.isBlank() -> bump(src, "rejected_empty")
                k in inPool -> bump(src, "rejected_duplicate")
                !SeedImporter.cleanCandidate(c, skip, blocked, blockedVids) -> bump(src, "rejected_blocked_or_junk")
                added >= maxNew -> bump(src, "rejected_cap")
                else -> {
                    c.cluster = Clusters.assign(c.tags, c.artist, c.title)
                    store.putCandidate(lane, c); inPool += k; added++; bump(src, "added")
                }
            }
        }

        val cleanArtists = likedArtists.filter { Sanitize.isPlausibleArtist(it) && !TitleFilters.artistSkipped(it, skip) }
        val anchorTracks = (likedTracks + rotateSlice(seedTracks, "refill_seed_track_cur", 8, advance = enableExtendedSources))
            .distinctBy { normalizeKey(it.first, it.second) }

        // ---- 1. Last.fm (optional, track-level CF + artist similar + crowd tags + listeners) ----
        if (lastfmKey.isBlank()) {
            notes += "Last.fm key not set — Last.fm sources skipped"
        } else {
            val base = "https://ws.audioscrobbler.com/2.0/?format=json&api_key=${q(lastfmKey)}"
            for ((a, t) in anchorTracks.take(8)) {
                val body = queue.get("$base&method=track.getsimilar&artist=${q(a)}&track=${q(t)}&limit=15",
                    "lfm:similar:${normalizeKey(a, t)}", 7L * 86400)
                if (body == null) { bump("lastfm_similar", "request_skipped"); continue }
                for (e in arrOf(parse(body)?.get("similartracks")?.let { (it as? JsonObject)?.get("track") })) {
                    val name = e.str("name"); val artist = (e as JsonObject)["artist"].str("name")
                    val match = (e["match"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.5
                    val tags = if (enableExtendedSources) fetchArtistTags(artist, lastfmKey) else emptyList()
                    offer("lastfm_similar", "proven", Candidate(artist, name,
                        sourceSignals = linkedMapOf(
                            "lastfm" to match.coerceIn(0.3, 1.0),
                            "lastfm_track_sim" to match.coerceIn(0.3, 1.0),
                            "artist_overlap" to 0.4,
                        ),
                        tags = tags,
                        relatedToArtists = listOf(a)))
                }
            }
            for (a in cleanArtists.take(8)) {
                val body = queue.get("$base&method=artist.gettoptracks&artist=${q(a)}&limit=6",
                    "lfm:top:${Affinity.artistKey(a)}", 7L * 86400)
                if (body == null) { bump("lastfm_top", "request_skipped"); continue }
                val aTags = if (enableExtendedSources) fetchArtistTags(a, lastfmKey) else emptyList()
                for (e in arrOf(parse(body)?.get("toptracks")?.let { (it as? JsonObject)?.get("track") })) {
                    val name = e.str("name")
                    val listeners = e.str("listeners").toDoubleOrNull()
                    offer("lastfm_top", "proven", Candidate(a, name,
                        sourceSignals = linkedMapOf("lastfm" to 0.8, "artist_overlap" to 0.9),
                        tags = aTags, relatedToArtists = listOf(a), popularity = listeners))
                    if (listeners != null) store.setMeta("lfm_listeners:track:${normalizeKey(a, name)}", listeners.toString())
                }
            }
            // listeners for broad appeal (Friends mode)
            for ((a, t) in likedTracks.take(30)) {
                val tk = normalizeKey(a, t)
                if (store.meta("lfm_listeners:track:$tk") == null) {
                    val o = parse(queue.get("$base&method=track.getinfo&artist=${q(a)}&track=${q(t)}", "lfm:tinfo:$tk", 30L * 86400))
                    o?.get("track").str("listeners").toDoubleOrNull()?.let { store.setMeta("lfm_listeners:track:$tk", it.toString()) }
                }
                val ak = Affinity.artistKey(a)
                if (store.meta("lfm_listeners:artist:$ak") == null) {
                    val o = parse(queue.get("$base&method=artist.getinfo&artist=${q(a)}", "lfm:ainfo:$ak", 30L * 86400))
                    ((o?.get("artist") as? JsonObject)?.get("stats")).str("listeners").toDoubleOrNull()
                        ?.let { store.setMeta("lfm_listeners:artist:$ak", it.toString()) }
                }
            }
        }

        // ---- 2. MusicBrainz new recordings + MBIDs for ListenBrainz CF ----
        val cutoff = today().minusDays(90).toString()
        val artistMbids = LinkedHashMap<String, String>()
        for (a in cleanArtists.take(8)) {
            val ak = Affinity.artistKey(a)
            val art = parse(queue.get("https://musicbrainz.org/ws/2/artist?query=${q("artist:\"$a\"")}&fmt=json&limit=1",
                "mb:artist:$ak", 30L * 86400))
            val first = (art?.get("artists") as? JsonArray)?.firstOrNull() as? JsonObject
            val mbid = first.str("id")
            if (mbid.isEmpty() || Affinity.artistKey(first.str("name")) != ak) { bump("musicbrainz_fresh", "artist_not_found"); continue }
            artistMbids[a] = mbid
            val body = queue.get("https://musicbrainz.org/ws/2/recording?query=${q("arid:$mbid AND firstreleasedate:[$cutoff TO *]")}&fmt=json&limit=25",
                "mb:recent:$mbid:$cutoff", 86400)
            if (body == null) { bump("musicbrainz_fresh", "request_skipped"); continue }
            val aTags = if (enableExtendedSources) fetchArtistTags(a, lastfmKey, mbid) else emptyList()
            for (r in arrOf(parse(body)?.get("recordings"))) {
                val o = r as? JsonObject ?: continue
                val frd = o.str("first-release-date")
                if (frd.length < 10 || frd < cutoff) { bump("musicbrainz_fresh", "fetched"); bump("musicbrainz_fresh", "rejected_old_or_undated"); continue }
                val c = Candidate(a, o.str("title"), releaseDate = frd,
                    sourceSignals = linkedMapOf("musicbrainz_fresh" to 1.0, "freshness" to 1.0, "artist_overlap" to 0.9),
                    tags = aTags, relatedToArtists = listOf(a))
                c.externalIds["original_date"] = frd
                c.externalIds["mb_recording"] = o.str("id")
                offer("musicbrainz_fresh", "fresh", c)
            }
        }

        if (enableExtendedSources) {
            // ---- 3. Deezer Public API (no key): 2-hop related artists + fresh releases + artwork + 30s previews ----
            val dzAnchors = rotateSlice(cleanArtists, "refill_dz_artist_cur", 5, advance = true)
            for (anchor in dzAnchors) {
                val (dzId, _) = deezerArtistId(anchor) ?: continue
                // Related artists (true discovery!)
                val relBody = queue.get("https://api.deezer.com/artist/$dzId/related?limit=10", "dz:rel:$dzId", 14L * 86400)
                for (r in arrOf(parse(relBody)?.get("data")).take(5)) {
                    val rid = r.str("id"); val rName = r.str("name")
                    if (rid.isEmpty() || !Sanitize.isPlausibleArtist(rName)) continue
                    for (c in deezerTopTracks(rid, rName, listOf(anchor), limit = 3)) {
                        offer("deezer_related", "proven", c)
                    }
                }
                // Recent albums by anchor artist -> Fresh lane
                val albBody = queue.get("https://api.deezer.com/artist/$dzId/albums?limit=6", "dz:albums:$dzId", 3L * 86400)
                for (al in arrOf(parse(albBody)?.get("data"))) {
                    val rdate = al.str("release_date")
                    val rtype = al.str("record_type")
                    if (rtype == "compile" || rdate.length < 10 || rdate < cutoff) continue
                    val alId = al.str("id")
                    val alTitle = al.str("title")
                    val artUrl = al.str("cover_big").ifEmpty { al.str("cover_medium") }
                    val meta = deezerAlbumMeta(alId)
                    val tBody = queue.get("https://api.deezer.com/album/$alId/tracks?limit=3", "dz:altracks:$alId", 14L * 86400)
                    for (tr in arrOf(parse(tBody)?.get("data")).take(2)) {
                        val trTitle = tr.str("title")
                        val trId = tr.str("id")
                        val ext = linkedMapOf("deezer_track" to trId, "deezer_artist" to dzId)
                        if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
                        meta?.label?.takeIf { it.isNotEmpty() }?.let { ext["label"] = it }
                        val c = Candidate(
                            artist = anchor, title = trTitle, album = alTitle, releaseDate = rdate,
                            sourceSignals = linkedMapOf("deezer_fresh" to 1.0, "freshness" to 1.0, "artist_overlap" to 0.9),
                            tags = meta?.tags ?: emptyList(), relatedToArtists = listOf(anchor),
                            popularity = tr.dbl("rank"), externalIds = ext, previewUrl = tr.str("preview"),
                        )
                        offer("deezer_fresh", "fresh", c)
                    }
                }
            }

            // ---- 4. ListenBrainz Labs Collaborative Filtering (no key): session-based similar artists ----
            for ((anchor, mbid) in artistMbids.entries.take(4)) {
                val lbUrl = "https://labs.api.listenbrainz.org/similar-artists/json?artist_mbids=${q(mbid)}&algorithm=${q(LB_ALGO)}"
                val arr = parseArray(queue.get(lbUrl, "lb:sim:$mbid", 14L * 86400)) ?: continue
                for (item in arr.take(5)) {
                    val simName = item.str("name")
                    if (!Sanitize.isPlausibleArtist(simName) || Affinity.artistKey(simName) == Affinity.artistKey(anchor)) continue
                    val (dzId, _) = deezerArtistId(simName) ?: continue
                    val simMbid = item.str("artist_mbid")
                    val mbTags = fetchArtistTags(simName, lastfmKey, simMbid.ifEmpty { null })
                    for (c in deezerTopTracks(dzId, simName, listOf(anchor), limit = 3, extraSignal = "listenbrainz" to 0.9)) {
                        if (mbTags.isNotEmpty()) c.tags = (c.tags + mbTags).distinct()
                        offer("listenbrainz_cf", "proven", c)
                    }
                }
            }
        }

        if (queue.lastSkipReason.isNotEmpty()) notes += "last queue state: ${queue.lastSkipReason}"
        notes += "budget left today: ${queue.budgetLeft()}"
        val report = Report(funnel, notes)
        store.setMeta("refill_last", buildJsonObject {
            put("at", clock()); put("added", report.added()); put("funnel", funnel.toString()); put("notes", notes.joinToString("; "))
        }.toString())
        log("refill: added ${report.added()} $funnel ${notes.joinToString("; ")}")
        return report
    }
}

/**
 * Enriches candidates missing tags, artwork, release date, or 30s preview URL
 * using Deezer track/album API and iTunes Search API (no key, no YouTube audio).
 */
class MetadataEnricher(
    private val store: EngineStore,
    private val queue: RequestQueue,
    private val log: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private fun q(s: String) = YouTubeIds.quotePlus(s)
    private fun parse(body: String?): JsonObject? = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
    private fun JsonElement?.str(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull ?: ""
    private fun arrOf(e: JsonElement?): List<JsonElement> = when (e) {
        is JsonArray -> e.toList()
        is JsonObject -> listOf(e)
        else -> emptyList()
    }

    companion object {
        private val SEARCH_NOISE_PARENS = Regex(
            "\\s*[(\\[](?:feat\\.?|ft\\.?|featuring|remaster(?:ed)?|deluxe|bonus\\s+track|official|" +
                "lyric|visualizer|audio|video|explicit|clean|single\\s+version|album\\s+version|lp\\s+version|" +
                "original\\s+mix|radio\\s+edit|from\\s+[\"“']|original\\s+(?:motion\\s+picture|soundtrack)|ost|hd|4k|" +
                "\\d{4}\\s+remaster)[^)\\]]*[)\\]]",
            RegexOption.IGNORE_CASE,
        )
        private val SEARCH_FEAT_INLINE = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
        private val SEARCH_DASH_SUFFIX = Regex("\\s+-\\s+(?:\\d{4}\\s+)?(?:remaster(?:ed)?|single|radio\\s+edit|live|mono|stereo).*$", RegexOption.IGNORE_CASE)
        private val DZ_EXP_RE = Regex("exp=(\\d{9,12})")

        fun cleanSearchTitle(raw: String): String {
            var s = raw.trim()
            s = SEARCH_NOISE_PARENS.replace(s, "")
            s = SEARCH_FEAT_INLINE.replace(s, "")
            s = SEARCH_DASH_SUFFIX.replace(s, "")
            return Py.collapseWs(s).trim(' ', '-', '–', '—')
        }

        fun cleanSearchArtist(raw: String): String {
            var s = raw.trim()
            s = SEARCH_FEAT_INLINE.replace(s, "")
            s = s.replace(Regex("\\s*-\\s*Topic\\s*$", RegexOption.IGNORE_CASE), "")
            s = s.replace(Regex("\\s*(?:VEVO|Official)\\s*$", RegexOption.IGNORE_CASE), "")
            return Py.collapseWs(s).trim()
        }

        /** True when a signed Deezer preview URL (`hdnea=exp=...`) is expired or within 30s of expiring. */
        fun isDeezerUrlExpired(url: String, nowSec: Double = System.currentTimeMillis() / 1000.0): Boolean {
            if (url.isBlank()) return true
            val exp = DZ_EXP_RE.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return false
            return nowSec >= (exp - 30L)
        }

        private fun normTokens(s: String): Set<String> =
            Py.collapseWs(Py.casefold(s).replace(Regex("[^\\p{L}\\p{N}\\s]"), " "))
                .split(' ')
                .filter { it.length >= 2 }
                .toSet()

        private fun tokenOverlap(a: String, b: String): Double {
            val ta = normTokens(a)
            val tb = normTokens(b)
            if (ta.isEmpty() || tb.isEmpty()) return 0.0
            val inter = (ta intersect tb).size.toDouble()
            val jaccardLike = inter / maxOf(ta.size, tb.size)
            // When every query token is contained in the catalog title (e.g. "Nightcall" in "Nightcall (Original Mix)"),
            // score strongly without over-penalizing short titles.
            return if (tb.containsAll(ta) || ta.containsAll(tb)) maxOf(jaccardLike, 0.85) else jaccardLike
        }
    }

    data class DeezerSearchMeta(
        val trackId: String,
        val previewUrl: String,
        val artworkUrl: String,
        val album: String,
        val artist: String,
        val title: String,
    )

    /** Search Deezer track catalog (no key) for a matching track with a valid 30s preview URL. */
    fun lookupDeezerSearch(artist: String, title: String): DeezerSearchMeta? {
        val cleanA = cleanSearchArtist(artist)
        val cleanT = cleanSearchTitle(title)
        if (cleanT.isBlank()) return null
        val key = normalizeKey(cleanA.ifEmpty { artist }, cleanT)
        val queries = buildList {
            if (cleanA.isNotEmpty()) add("artist:\"$cleanA\" track:\"$cleanT\"")
            add("$cleanA $cleanT".trim())
            if (cleanT != title.trim()) add("${artist.trim()} ${title.trim()}".trim())
        }.distinct()

        val targetArtistKey = Affinity.artistKey(cleanA.ifEmpty { artist })
        for ((idx, query) in queries.withIndex()) {
            val cacheKey = "dz:srch2:$key:$idx"
            // Short 5m TTL so returned preview URLs stay fresh (Deezer HMAC tokens expire ~15m).
            val body = queue.get("https://api.deezer.com/search/track?q=${q(query)}&limit=8", cacheKey, 300, bypassDailyBudget = true) ?: continue
            val items = arrOf(parse(body)?.get("data"))
            val scored = items.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val prev = o.str("preview")
                if (prev.isEmpty()) return@mapNotNull null
                val candArtist = o["artist"].str("name")
                val candTitle = o.str("title")
                val aMatch = if (Affinity.artistKey(candArtist) == targetArtistKey) 1.0
                else tokenOverlap(cleanA, candArtist)
                val tMatch = tokenOverlap(cleanT, cleanSearchTitle(candTitle))
                if (tMatch < 0.40 || (cleanA.isNotEmpty() && aMatch < 0.30)) return@mapNotNull null
                val score = 0.55 * tMatch + 0.45 * aMatch
                val alb = o["album"] as? JsonObject
                val art = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
                score to DeezerSearchMeta(
                    trackId = o.str("id"),
                    previewUrl = prev,
                    artworkUrl = art,
                    album = alb.str("title"),
                    artist = candArtist,
                    title = candTitle,
                )
            }.maxByOrNull { it.first }
            if (scored != null) return scored.second
        }
        return null
    }

    /**
     * Ordered fallback list of legal 30-second preview URLs (strictly Deezer / iTunes, never YouTube):
     *  1. Non-expired existing URL (if provided)
     *  2. Fresh Deezer track/:id lookup (5m TTL, checks signed exp= timestamp)
     *  3. Deezer track search (handles tracks from Last.fm / ListenBrainz / MusicBrainz / seed without deezer_track ID)
     *  4. iTunes Search (limit=8, cleaned title, requires non-empty previewUrl)
     */
    fun freshPreviewUrls(
        artist: String,
        title: String,
        deezerTrackId: String = "",
        existingUrl: String = "",
        onDeezerFound: ((DeezerSearchMeta) -> Unit)? = null,
    ): List<String> {
        val out = LinkedHashSet<String>()
        if (existingUrl.isNotBlank() && !isDeezerUrlExpired(existingUrl)) {
            out += existingUrl
        }
        if (deezerTrackId.isNotEmpty()) {
            // 5-minute TTL (Deezer HMAC tokens expire ~15 min); bypass cache if returned URL is expired.
            val o = parse(queue.get("https://api.deezer.com/track/$deezerTrackId", "dz:trk2:$deezerTrackId", 300, bypassDailyBudget = true))
            val p = o.str("preview")
            if (p.isNotEmpty() && !isDeezerUrlExpired(p)) {
                out += p
            } else {
                val fresh = parse(queue.get("https://api.deezer.com/track/$deezerTrackId", null, 0, bypassDailyBudget = true))
                val fp = fresh.str("preview")
                if (fp.isNotEmpty() && !isDeezerUrlExpired(fp)) out += fp
            }
        }
        if (out.isEmpty() || deezerTrackId.isEmpty()) {
            lookupDeezerSearch(artist, title)?.let { dz ->
                if (dz.previewUrl.isNotEmpty() && !isDeezerUrlExpired(dz.previewUrl)) {
                    out += dz.previewUrl
                    onDeezerFound?.invoke(dz)
                }
            }
        }
        lookupItunes(artist, title)?.previewUrl?.takeIf { it.isNotEmpty() }?.let { out += it }
        return out.toList()
    }

    /** Refresh an expired Deezer preview URL (or look one up via Deezer Search / iTunes) — strictly never YouTube. */
    fun freshPreviewUrl(artist: String, title: String, deezerTrackId: String = ""): String? =
        freshPreviewUrls(artist, title, deezerTrackId).firstOrNull()

    data class ItunesMeta(
        val artworkUrl: String,
        val previewUrl: String,
        val genre: String,
        val album: String,
        val releaseDate: String,
        val trackViewUrl: String,
    )

    fun lookupItunes(artist: String, title: String): ItunesMeta? {
        val cleanA = cleanSearchArtist(artist)
        val cleanT = cleanSearchTitle(title)
        val key = normalizeKey(cleanA.ifEmpty { artist }, cleanT.ifEmpty { title })
        val terms = buildList {
            add("$cleanA $cleanT".trim())
            val raw = "${artist.trim()} ${title.trim()}".trim()
            if (raw != firstOrNull()) add(raw)
        }.filter { it.isNotBlank() }

        val targetAk = Affinity.artistKey(cleanA.ifEmpty { artist })
        var bestFallback: ItunesMeta? = null

        for ((idx, term) in terms.withIndex()) {
            val cacheKey = "itunes2:$key:$idx"
            val body = queue.get(
                "https://itunes.apple.com/search?term=${q(term)}&media=music&entity=song&limit=8",
                cacheKey, 86400, bypassDailyBudget = true,
            ) ?: continue
            val results = arrOf(parse(body)?.get("results"))
            if (results.isEmpty()) continue

            val scored = results.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val candArtist = o.str("artistName")
                val candTitle = o.str("trackName")
                val prev = o.str("previewUrl")
                val aMatch = if (Affinity.artistKey(candArtist) == targetAk) 1.0
                else tokenOverlap(cleanA, candArtist)
                val tMatch = tokenOverlap(cleanT.ifEmpty { title }, cleanSearchTitle(candTitle))
                if (tMatch < 0.35 && aMatch < 0.50) return@mapNotNull null
                val score = 0.50 * tMatch + 0.40 * aMatch + (if (prev.isNotEmpty()) 0.35 else 0.0)
                val meta = ItunesMeta(
                    artworkUrl = o.str("artworkUrl100").replace("100x100bb", "600x600bb"),
                    previewUrl = prev,
                    genre = o.str("primaryGenreName"),
                    album = o.str("collectionName"),
                    releaseDate = o.str("releaseDate").take(10),
                    trackViewUrl = o.str("trackViewUrl"),
                )
                score to meta
            }.sortedByDescending { it.first }

            val withPreview = scored.firstOrNull { it.second.previewUrl.isNotEmpty() }?.second
            if (withPreview != null) return withPreview
            if (bestFallback == null) bestFallback = scored.firstOrNull()?.second
        }
        return bestFallback
    }

    /** Enrich a single candidate in-place (returns true if any field was added). */
    fun enrichCandidate(c: Candidate, lastfmKey: String = ""): Boolean {
        var changed = false
        val needArt = c.externalIds["artwork_url"].isNullOrEmpty()
        val needTags = c.tags.isEmpty() || c.cluster == "other"
        val needPreview = c.previewUrl.isEmpty()
        if (!needArt && !needTags && !needPreview) return false

        val dzTrackId = c.externalIds["deezer_track"] ?: ""
        var dzAlbumId = c.externalIds["deezer_album"] ?: ""
        // Fast path: when artwork & a fresh preview are already known and we have the album ID,
        // skip the redundant /track/:id call and fetch /album/:id directly for genres/date/label.
        val canSkipTrackCall = dzAlbumId.isNotEmpty() &&
            !c.externalIds["artwork_url"].isNullOrEmpty() &&
            c.previewUrl.isNotEmpty() && !isDeezerUrlExpired(c.previewUrl)
        if (dzTrackId.isNotEmpty() && !canSkipTrackCall) {
            val tr = parse(queue.get("https://api.deezer.com/track/$dzTrackId", "dz:trkm:$dzTrackId", 30L * 86400))
            if (tr != null) {
                val alb = tr["album"] as? JsonObject
                val art = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
                if (art.isNotEmpty() && c.externalIds["artwork_url"].isNullOrEmpty()) {
                    c.externalIds["artwork_url"] = art; changed = true
                }
                if (c.album.isEmpty() && alb.str("title").isNotEmpty()) {
                    c.album = alb.str("title"); changed = true
                }
                if (c.releaseDate.isEmpty() && tr.str("release_date").length >= 10) {
                    c.releaseDate = tr.str("release_date").take(10); changed = true
                }
                val prev = tr.str("preview")
                if (prev.isNotEmpty() && c.previewUrl.isEmpty()) {
                    c.previewUrl = prev; changed = true
                }
                val fetchedAlbId = alb.str("id")
                if (fetchedAlbId.isNotEmpty()) {
                    dzAlbumId = fetchedAlbId
                    if (c.externalIds["deezer_album"].isNullOrEmpty()) {
                        c.externalIds["deezer_album"] = fetchedAlbId
                    }
                }
            }
        }
        if (dzAlbumId.isNotEmpty() && (c.tags.isEmpty() || c.externalIds["label"].isNullOrEmpty() || c.releaseDate.isEmpty())) {
            val ao = parse(queue.get("https://api.deezer.com/album/$dzAlbumId", "dz:album:$dzAlbumId", 90L * 86400))
            if (ao != null) {
                val gs = Refill.cleanCrowdTags(arrOf((ao["genres"] as? JsonObject)?.get("data")).map { it.str("name") })
                if (gs.isNotEmpty()) {
                    c.tags = (c.tags + gs).distinct(); changed = true
                }
                if (c.releaseDate.isEmpty() && ao.str("release_date").length >= 10) {
                    c.releaseDate = ao.str("release_date").take(10); changed = true
                }
                val lbl = ao.str("label")
                if (lbl.isNotEmpty() && c.externalIds["label"].isNullOrEmpty()) {
                    c.externalIds["label"] = lbl; changed = true
                }
                val art = ao.str("cover_big").ifEmpty { ao.str("cover_medium") }
                if (art.isNotEmpty() && c.externalIds["artwork_url"].isNullOrEmpty()) {
                    c.externalIds["artwork_url"] = art; changed = true
                }
            }
        }

        if (c.externalIds["artwork_url"].isNullOrEmpty() || c.previewUrl.isEmpty() || c.externalIds["deezer_track"].isNullOrEmpty()) {
            lookupDeezerSearch(c.artist, c.title)?.let { dz ->
                if (dz.trackId.isNotEmpty() && c.externalIds["deezer_track"].isNullOrEmpty()) {
                    c.externalIds["deezer_track"] = dz.trackId; changed = true
                }
                if (dz.artworkUrl.isNotEmpty() && c.externalIds["artwork_url"].isNullOrEmpty()) {
                    c.externalIds["artwork_url"] = dz.artworkUrl; changed = true
                }
                if (dz.previewUrl.isNotEmpty() && (c.previewUrl.isEmpty() || isDeezerUrlExpired(c.previewUrl))) {
                    c.previewUrl = dz.previewUrl; changed = true
                }
                if (dz.album.isNotEmpty() && c.album.isEmpty()) {
                    c.album = dz.album; changed = true
                }
            }
        }

        if (c.externalIds["artwork_url"].isNullOrEmpty() || c.tags.isEmpty() || c.previewUrl.isEmpty()) {
            lookupItunes(c.artist, c.title)?.let { itm ->
                if (itm.artworkUrl.isNotEmpty() && c.externalIds["artwork_url"].isNullOrEmpty()) {
                    c.externalIds["artwork_url"] = itm.artworkUrl; changed = true
                }
                if (itm.previewUrl.isNotEmpty() && c.previewUrl.isEmpty()) {
                    c.previewUrl = itm.previewUrl; changed = true
                }
                if (itm.album.isNotEmpty() && c.album.isEmpty()) {
                    c.album = itm.album; changed = true
                }
                if (itm.releaseDate.length >= 10 && c.releaseDate.isEmpty()) {
                    c.releaseDate = itm.releaseDate; changed = true
                }
                if (itm.trackViewUrl.isNotEmpty() && c.externalIds["itunes_url"].isNullOrEmpty()) {
                    c.externalIds["itunes_url"] = itm.trackViewUrl; changed = true
                }
                val cleanGenre = Refill.cleanCrowdTags(listOf(itm.genre))
                if (cleanGenre.isNotEmpty()) {
                    val merged = (c.tags + cleanGenre).distinct()
                    if (merged != c.tags) { c.tags = merged; changed = true }
                }
            }
        }

        if (lastfmKey.isNotBlank() && c.tags.size < 3) {
            val base = "https://ws.audioscrobbler.com/2.0/?format=json&api_key=${q(lastfmKey)}"
            val tk = normalizeKey(c.artist, c.title)
            val body = queue.get("$base&method=track.gettoptags&artist=${q(c.artist)}&track=${q(c.title)}", "lfm:ttags:$tk", 30L * 86400)
            val ltags = Refill.cleanCrowdTags(arrOf(parse(body)?.get("toptags")?.let { (it as? JsonObject)?.get("tag") }).map { it.str("name") })
            if (ltags.isNotEmpty()) {
                val merged = (c.tags + ltags).distinct()
                if (merged != c.tags) { c.tags = merged; changed = true }
            }
        }

        if (changed) {
            val newCluster = Clusters.assign(c.tags, c.artist, c.title)
            if (newCluster != "other") c.cluster = newCluster
            CandidateQuality.stampClusterTags(c)
        }
        return changed
    }

    /** Backfill tags/artwork/previews for up to [limit] unenriched candidates in the store. */
    fun enrichBatch(limit: Int = 20, lastfmKey: String = ""): Int {
        var count = 0
        for (pool in listOf("proven", "fresh")) {
            for (c in store.candidates(pool)) {
                if (count >= limit) return count
                if (c.tags.isNotEmpty() && !c.externalIds["artwork_url"].isNullOrEmpty()) continue
                if (enrichCandidate(c, lastfmKey)) {
                    store.updateCandidate(pool, c)
                    count++
                }
            }
        }
        if (count > 0) log("enrich: updated $count candidates with tags/artwork/previews")
        return count
    }
}

/**
 * Musical-space Random Seed / Wildcard explorer:
 * Samples a genre/sub-genre weighted inversely by tags the user has already rated
 * so every press probes genuinely unexplored musical territory, fetches a real track
 * via Deezer / iTunes (artwork + tags + legal 30s preview), and lets the user train
 * the taste model on brand-new regions of musical space.
 */
object RandomExplorer {
    val STYLE_TAXONOMY: List<String> = (
        GenreTaxonomy.GROUPS.filter { it.name != "Moods" }.flatMap { it.genres } +
            listOf("italian library music", "krautrock")
        ).distinct()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private fun q(s: String) = YouTubeIds.quotePlus(s)
    private fun parse(body: String?): JsonObject? = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
    private fun JsonElement?.str(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull ?: ""
    private fun JsonElement?.dbl(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.doubleOrNull
    private fun arrOf(e: JsonElement?): List<JsonElement> = when (e) {
        is JsonArray -> e.toList()
        is JsonObject -> listOf(e)
        else -> emptyList()
    }

    /** Pick a style weighted inversely by how often the user has already rated that tag. */
    fun pickUnexploredStyle(
        ratedTagCounts: Map<String, Int>,
        random: kotlin.random.Random,
        excludeStyles: Set<String> = emptySet(),
        styles: List<String> = STYLE_TAXONOMY,
        styleWeight: (String) -> Double = { 1.0 },
    ): String {
        val excl = excludeStyles.map { Py.casefold(it) }.toSet()
        val pool = styles.filter { Py.casefold(it) !in excl }.ifEmpty { styles }
        val weights = pool.map { style ->
            val seen = ratedTagCounts[Py.casefold(style)] ?: 0
            styleWeight(style) / (1.0 + seen * 2.0)
        }
        val total = weights.sum()
        var r = random.nextDouble() * total
        for (i in pool.indices) {
            r -= weights[i]
            if (r <= 0.0) return pool[i]
        }
        return pool.last()
    }

    /** Fetch one unique, unrated, non-blocked random track from an unexplored corner of musical space. */
    fun fetchWildcard(
        store: EngineStore,
        queue: RequestQueue,
        enricher: MetadataEnricher,
        ratedTagCounts: Map<String, Int>,
        lastfmKey: String,
        random: kotlin.random.Random,
        excludeKeys: Set<String> = emptySet(),
        excludeStyles: Set<String> = emptySet(),
        styles: List<String> = STYLE_TAXONOMY,
        friendLoves: Map<String, String> = emptyMap(),
        localTracks: List<Candidate> = emptyList(),
        evaluator: CriteriaEvaluator? = null,
        rankByCriteria: Boolean = evaluator != null,
    ): Pair<Candidate, String>? {
        if (styles.isEmpty()) return null
        val blocked = store.blockedKeys() + excludeKeys
        val blockedVids = store.blockedVideoIds()
        val skip = SeedImporter.skipList(store)
        val tried = HashSet<String>(excludeStyles.map { Py.casefold(it) })

        repeat(3) {
            val style = pickUnexploredStyle(ratedTagCounts, random, tried, styles) { evaluator?.styleWeight(it) ?: 1.0 }
            if (!tried.add(Py.casefold(style))) return@repeat
            val endorsed = localTracks.filter { it.key() in friendLoves && hasStyle(it, style) }
            if (endorsed.isNotEmpty() && random.nextBoolean()) {
                val chosen = endorsed.random(random).deepCopy()
                chosen.why = "Exploring $style. Loved by ${friendLoves.getValue(chosen.key())}, who shares some of your favorites."
                return chosen to style
            }
            val candidates = ArrayList<Candidate>()

            // Take a sample from the strongest search results within the chosen style.
            val dzBody = queue.get("https://api.deezer.com/search/track?q=${q(style)}&limit=25", null, 0)
            for (e in arrOf(parse(dzBody)?.get("data"))) {
                val o = e as? JsonObject ?: continue
                val title = o.str("title")
                val artist = o["artist"].str("name")
                if (evaluator?.artistEligible(artist) == false) continue
                val alb = o["album"] as? JsonObject
                val artUrl = alb.str("cover_big").ifEmpty { alb.str("cover_medium") }
                val ext = linkedMapOf("wildcard_metadata" to "1")
                val trId = o.str("id")
                if (trId.isNotEmpty()) ext["deezer_track"] = trId
                val albId = alb.str("id")
                if (albId.isNotEmpty()) ext["deezer_album"] = albId
                val arId = o["artist"].str("id")
                if (arId.isNotEmpty()) ext["deezer_artist"] = arId
                if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
                val c = Candidate(
                    artist = artist,
                    title = title,
                    album = alb.str("title"),
                    sourceSignals = linkedMapOf("wildcard" to 1.0, "deezer" to 0.7),
                    popularity = o.dbl("rank"),
                    externalIds = ext,
                    previewUrl = o.str("preview"),
                )
                if (SeedImporter.cleanCandidate(c, skip, blocked, blockedVids)) candidates += c
            }

            // 2) Fallback to iTunes Search if Deezer returned nothing
            if (candidates.isEmpty()) {
                val itBody = queue.get(
                    "https://itunes.apple.com/search?term=${q(style)}&media=music&entity=song&limit=25",
                    null, 0,
                )
                for (e in arrOf(parse(itBody)?.get("results"))) {
                    val o = e as? JsonObject ?: continue
                    val artist = o.str("artistName")
                    if (evaluator?.artistEligible(artist) == false) continue
                    val art = o.str("artworkUrl100").replace("100x100bb", "600x600bb")
                    val ext = linkedMapOf("wildcard_metadata" to "1")
                    if (art.isNotEmpty()) ext["artwork_url"] = art
                    val tvu = o.str("trackViewUrl")
                    if (tvu.isNotEmpty()) ext["itunes_url"] = tvu
                    val genreTag = o.str("primaryGenreName")
                    val c = Candidate(
                        artist = artist,
                        title = o.str("trackName"),
                        album = o.str("collectionName"),
                        releaseDate = o.str("releaseDate").take(10),
                        sourceSignals = linkedMapOf("wildcard" to 1.0),
                        tags = Refill.cleanCrowdTags(listOf(genreTag)),
                        externalIds = ext,
                        previewUrl = o.str("previewUrl"),
                    )
                    if (SeedImporter.cleanCandidate(c, skip, blocked, blockedVids)) candidates += c
                }
            }

            if (candidates.isNotEmpty()) {
                val shortlist = if (!rankByCriteria) listOf(pickStandout(candidates, random))
                    else standoutTracks(candidates, evaluator).take(3)
                val verified = shortlist.mapNotNull { track ->
                    runCatching { enricher.enrichCandidate(track, lastfmKey) }
                    CandidateQuality.stampClusterTags(track)
                    track.takeIf { evaluator?.evaluate(it)?.eligible != false }
                }
                if (verified.isEmpty()) return@repeat
                val chosen = pickStandout(verified, random, evaluator)
                val friend = friendLoves[chosen.key()]
                chosen.why = when {
                    friend != null -> "Exploring $style. Loved by $friend, who shares some of your favorites."
                    chosen.popularity != null -> "Exploring $style. High Deezer rank among the tracks found for this style."
                    else -> "Exploring $style. One of the top catalog search results for this style."
                }
                return chosen to style
            }
        }
        return null
    }

    fun hasStyle(track: Candidate, style: String): Boolean =
        GenreTaxonomy.matchesTagSet((track.tags + track.cluster).map { Py.casefold(it) }.toSet(), listOf(style))

    private fun standoutTracks(tracks: List<Candidate>, evaluator: CriteriaEvaluator?): List<Candidate> =
        tracks.distinctBy { it.key() }.sortedWith(
            compareByDescending<Candidate> { evaluator?.evaluate(it)?.bonus ?: 0.0 }
                .thenByDescending { it.previewUrl.isNotBlank() }
                .thenByDescending { it.popularity ?: -1.0 },
        )

    fun pickStandout(tracks: List<Candidate>, random: kotlin.random.Random, evaluator: CriteriaEvaluator? = null): Candidate {
        val ranked = standoutTracks(tracks, evaluator)
        val bestBonus = evaluator?.evaluate(ranked.first())?.bonus ?: 0.0
        return ranked.takeWhile { (evaluator?.evaluate(it)?.bonus ?: 0.0) == bestBonus }
            .take(5)
            .random(random)
    }
}

/** Friends mode broad appeal B (parity with `engine/friends.py`). Missing component = 0.5. */
object BroadAppeal {
    const val MIN_B = 0.70
    val TAG_MAINSTREAM = mapOf(
        "pop" to 0.9, "dance" to 0.8, "hip hop" to 0.85, "rap" to 0.8, "rock" to 0.8, "r&b" to 0.8, "rnb" to 0.8,
        "country" to 0.75, "latin" to 0.75, "electronic" to 0.6, "edm" to 0.75, "house" to 0.65, "vocal" to 0.6,
        "soundtrack" to 0.55, "indie" to 0.5, "piano" to 0.5, "game" to 0.45, "trance" to 0.45, "jazz" to 0.4,
        "classical" to 0.4, "folk" to 0.4, "instrumental" to 0.4, "metal" to 0.35, "ambient" to 0.3, "ragtime" to 0.25,
    )
    val REACTION_UTILITY = mapOf("liked" to 1.0, "didnt_work" to -1.0, "mixed" to 0.25)

    /** Fraction of the reference values ≤ x; null when unknown. */
    fun ecdf(sortedRef: List<Double>, x: Double?): Double? {
        if (x == null || sortedRef.isEmpty()) return null
        var lo = 0; var hi = sortedRef.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (sortedRef[mid] <= x) lo = mid + 1 else hi = mid }
        return lo.toDouble() / sortedRef.size
    }

    fun tagMainstream(tags: List<String>): Double? {
        val vals = tags.mapNotNull { TAG_MAINSTREAM[Py.casefold(it).trim()] }
        return if (vals.isEmpty()) null else vals.sum() / vals.size
    }

    fun appeal(trackListeners: Double?, artistListeners: Double?, tags: List<String>, refTrack: List<Double>, refArtist: List<Double>): Double {
        val t = ecdf(refTrack, trackListeners) ?: 0.5
        val a = ecdf(refArtist, artistListeners) ?: 0.5
        val m = tagMainstream(tags) ?: 0.5
        return 0.5 * t + 0.3 * a + 0.2 * m
    }
}
