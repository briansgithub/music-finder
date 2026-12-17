package com.brian.musicrec.core.engine

import com.brian.musicrec.core.DialState
import com.brian.musicrec.core.Recommendation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/** Port of `engine/lanes.py`. */
object Lanes {
    fun applyRecency(cands: List<Candidate>, recency: String, today: LocalDate): List<Candidate> {
        val cutoff = when (recency) {
            "week" -> today.minusDays(7)
            "month" -> today.minusDays(30)
            "year" -> today.minusDays(365)
            else -> return cands
        }
        return cands.filter { c -> Reissues.parseYmd(c.releaseDate)?.let { !it.isBefore(cutoff) } ?: false }
    }

    fun contextMetrics(c: Candidate, today: LocalDate): LinkedHashMap<String, MetricValue> {
        var freshnessDays: Double? = null
        var eraYear: Double? = null
        Reissues.parseYmd(c.releaseDate)?.let {
            freshnessDays = ChronoUnit.DAYS.between(it, today).toDouble()
            eraYear = it.year.toDouble()
        }
        val obscurity = c.popularity?.let { maxOf(0.0, minOf(1.0, 1.0 - (it / (EngineConfig.MAINSTREAM_FAN_THRESHOLD * 2)))) }
        val nSrc = c.sourceSignals.count { (k, v) -> v > 0 && !k.startsWith("m_") }
        return Metrics.build(
            linkedMapOf(
                "freshness_days" to freshnessDays, "obscurity" to obscurity,
                "era_year" to eraYear, "source_agreement" to nSrc.toDouble(),
            ),
        )
    }

    private fun mergedMetrics(store: EngineStore, c: Candidate, today: LocalDate): LinkedHashMap<String, MetricValue> {
        val m = LinkedHashMap(store.metricsFor(c.key()) ?: emptyMap())
        m.putAll(contextMetrics(c, today))
        return m
    }

    fun selectProven(
        store: EngineStore, cands: List<Candidate>, weights: Map<String, Double>,
        obscurity: Double = 0.0, adventurous: Boolean = false, genre: String = "",
        dials: DialSet? = null, calib: Calibration.Calib? = null, today: LocalDate,
    ): Pair<List<Candidate>, Map<String, Int>> {
        val scored = ArrayList<Candidate>()
        var rejects = 0
        var weak = 0
        for (c in cands) {
            val metrics = mergedMetrics(store, c, today)
            if (dials != null && dials.filters.isNotEmpty() && !dials.passesFilters(metrics).first) { rejects++; continue }
            Scorer.score(c, weights, "proven", obscurity, adventurous, genre, dials, calib, metrics, today)
            val nSrc = c.sourceSignals.count { (k, v) -> v > 0 && k != "obscurity" && k != "adventurous" }
            val strong = nSrc >= EngineConfig.PROVEN_MIN_SOURCES || (
                nSrc >= 1 && (c.sourceSignals["artist_overlap"] ?: 0.0) >= 0.6 &&
                    c.confidence >= EngineConfig.PROVEN_MIN_CONFIDENCE
                )
            if (strong && c.confidence >= EngineConfig.PROVEN_MIN_CONFIDENCE * 0.85) scored += c else weak++
        }
        val sorted = scored.sortedWith(compareByDescending<Candidate> { it.score }.thenByDescending { it.confidence })
        return sorted to mapOf("filter_rejects" to rejects, "weak_or_low_confidence_rejects" to weak, "scored" to sorted.size)
    }

    fun selectFresh(
        store: EngineStore, cands: List<Candidate>, weights: Map<String, Double>,
        obscurity: Double = 0.0, adventurous: Boolean = false, genre: String = "",
        dials: DialSet? = null, calib: Calibration.Calib? = null, today: LocalDate,
        minConfidence: Double = EngineConfig.FRESH_MIN_CONFIDENCE,
        freshDays: Int = EngineConfig.FRESH_DAYS,
    ): Pair<List<Candidate>, Map<String, Int>> {
        val scored = ArrayList<Candidate>()
        var rejects = 0
        var reissue = 0
        var lowConf = 0
        var tooOld = 0
        var weak = 0
        val cutoff = today.minusDays(freshDays.toLong())
        for (c in cands) {
            if (Reissues.isReissueOrOld(c.title, c.album, c.releaseDate, c.externalIds["original_date"], freshDays, today, c.artist)) {
                reissue++; continue
            }
            val rd = Reissues.parseYmd(c.releaseDate)
            if (rd != null && rd.isBefore(cutoff)) { tooOld++; continue }
            val metrics = mergedMetrics(store, c, today)
            if (dials != null && dials.filters.isNotEmpty() && !dials.passesFilters(metrics).first) { rejects++; continue }
            Scorer.score(c, weights, "fresh", obscurity, adventurous, genre, dials, calib, metrics, today)
            val chartOnly = (c.sourceSignals["deezer_chart"] ?: 0.0) > 0.0 &&
                (c.sourceSignals["deezer_fresh"] ?: 0.0) <= 0.0 &&
                (c.sourceSignals["musicbrainz_fresh"] ?: 0.0) <= 0.0 &&
                (c.sourceSignals["watched_artist"] ?: 0.0) <= 0.0
            if (chartOnly && (c.sourceSignals["artist_overlap"] ?: 0.0) < 0.25) { weak++; continue }
            if ((c.sourceSignals["artist_overlap"] ?: 0.0) < 0.15 && (c.sourceSignals["freshness"] ?: 0.0) < 0.5) { weak++; continue }
            if (c.confidence < minConfidence) { lowConf++; continue }
            scored += c
        }
        val sorted = scored.sortedWith(compareByDescending<Candidate> { it.score }.thenByDescending { it.confidence })
        return sorted to mapOf(
            "filter_rejects" to rejects, "reissue_rejects" to reissue, "too_old_rejects" to tooOld,
            "weak_overlap_rejects" to weak, "low_confidence_rejects" to lowConf, "scored" to sorted.size,
        )
    }
}

/**
 * The on-device engine: port of `engine/recommend.py::Recommender` plus
 * affinity-2, session vibe momentum, Seed Radio, Daily Picks, Library history,
 * multi-source refill, metadata enrichment, and Odesli + MusicBrainz video resolve.
 * No AI/LLM anywhere; playback is always YouTube Music handoff (never YT streaming).
 */
class LocalEngine(
    val store: EngineStore,
    net: NetFetcher? = null,
    allowNetworkResolve: () -> Boolean = { false },
    private val random: Random = Random.Default,
    private val clock: () -> Double = { System.currentTimeMillis() / 1000.0 },
    private val today: () -> LocalDate = { LocalDate.now() },
    private val log: (String) -> Unit = {},
) {
    val session = SessionMemory()
    val learning = Learning(store, clock)
    val vocab = Vocabulary(store, clock)
    val resolver = VideoResolver(store, net, allowNetworkResolve, clock, log)
    private var sessionDials = DialSet()
    private var cacheProven: List<Candidate> = emptyList()
    private var cacheFresh: List<Candidate> = emptyList()
    private var cachedDiscoveryEvidence: DiscoveryEvidence? = null
    private var cachedMusicalTaste: MusicalTaste? = null
    private var builtFor: Any? = null
        set(value) {
            field = value
            if (value == null) {
                cachedDiscoveryEvidence = null
                cachedMusicalTaste = null
            }
        }

    /** Fresh lane minimum confidence (Settings-tunable); below it the card comes from proven. */
    var freshMinConfidence: Double = EngineConfig.FRESH_MIN_CONFIDENCE
        @Synchronized set(v) {
            val c = v.coerceIn(0.0, 1.0)
            if (c != field) { field = c; builtFor = null; invalidatePrefetch("fresh min confidence") }
        }

    /** Discovery balance: 0.0 = familiar, 0.5 = balanced, 1.0 = deep discovery. */
    var discoveryBias: Double = 0.5
        @Synchronized set(v) {
            val c = v.coerceIn(0.0, 1.0)
            if (c != field) { field = c; builtFor = null; invalidatePrefetch("discovery bias") }
        }

    /** Grooveshark-style Seed Radio anchor track. */
    data class RadioSeed(
        val artist: String,
        val title: String,
        val tags: List<String> = emptyList(),
        val relatedArtists: List<String> = emptyList(),
    ) {
        val label: String get() = "$artist – $title"
        val artistKey: String get() = Affinity.artistKey(artist)
        val featureVec: Map<String, Double> get() = SessionMemory.vibeFeatures(artist, tags, "", relatedArtists)
    }

    @Volatile var radioSeed: RadioSeed? = null
        private set

    /** Active recommendation algorithm scope: Global, a specific Vibe Playlist / Friends bucket, or a Social Friend / Blend. */
    sealed class FeedScope {
        object Global : FeedScope()
        data class Bucket(val bucketId: String) : FeedScope()
        data class SocialFriend(val peerId: String, val blendWithSelf: Boolean = false) : FeedScope()

        fun key(): String = when (this) {
            is Global -> "global"
            is Bucket -> "bucket:$bucketId"
            is SocialFriend -> "social:$peerId:${if (blendWithSelf) "blend" else "pure"}"
        }
    }

    private val vibeByScope = HashMap<String, List<SessionMemory.VibeEvent>>()

    @Volatile var activeScope: FeedScope = FeedScope.Global
        @Synchronized set(v) {
            if (v != field) {
                vibeByScope[field.key()] = session.snapshotVibe()
                field = v
                session.restoreVibe(vibeByScope[v.key()].orEmpty())
                builtFor = null
                invalidatePrefetch("feed scope → ${v.key()}")
            }
        }

    private var defaultCriteria: RecommendationCriteria? = null
    private val criteriaByScope = mutableMapOf<String, RecommendationCriteria>()

    @Synchronized
    fun initializeRecommendationCriteria(legacy: RecommendationCriteria) {
        val migrationKey = "recommendation_criteria_migration"
        val stored = store.meta(migrationKey)
        val migrated = RecommendationCriteria.fromJson(stored, legacy) ?: legacy
        if (stored != migrated.toJson()) store.setMeta(migrationKey, migrated.toJson())
        defaultCriteria = migrated
        builtFor = null
        invalidatePrefetch("initialize recommendation criteria")
    }

    @Synchronized
    fun recommendationCriteria(): RecommendationCriteria? {
        val scope = activeScope.key()
        return criteriaByScope[scope] ?: RecommendationCriteria.fromJson(
            store.meta("recommendation_criteria:$scope"), defaultCriteria ?: RecommendationCriteria(),
        )?.also { criteriaByScope[scope] = it } ?: defaultCriteria
    }

    @Synchronized
    fun saveRecommendationCriteria(scope: FeedScope, criteria: RecommendationCriteria): Boolean {
        if (scope != activeScope) return false
        store.setMeta("recommendation_criteria:${scope.key()}", criteria.toJson())
        criteriaByScope[scope.key()] = criteria
        builtFor = null
        invalidatePrefetch("recommendation criteria")
        return true
    }

    @Synchronized
    fun resolveFeedScope(key: String): FeedScope = when {
        key.startsWith("bucket:") -> {
            val id = key.removePrefix("bucket:")
            if (store.buckets().any { it.id == id && it.ownerId == "self" }) FeedScope.Bucket(id) else FeedScope.Global
        }
        key.startsWith("social:") -> {
            val rest = key.removePrefix("social:")
            val id = rest.substringBeforeLast(':')
            if (store.socialPeers().any { it.peerId == id }) FeedScope.SocialFriend(id, rest.endsWith(":blend"))
            else FeedScope.Global
        }
        else -> FeedScope.Global
    }

    @Synchronized
    private fun discoveryEvidence(): DiscoveryEvidence {
        cachedDiscoveryEvidence?.let { return it }
        val latest = store.ratings(100_000).distinctBy { it.key }
        val resets = store.feedbackRows(ARTIST_SKIP_RESET).groupingBy { Affinity.artistKey(it.artist) }
            .fold(Double.NEGATIVE_INFINITY) { previous, row -> maxOf(previous, row.createdAt) }
        val savedArtists = store.buckets().filter { it.ownerId == "self" }.flatMap { bucket ->
            activeBucketEntries(bucket.id).values.filter { it.isPositive() }.map { it.artist }
        }
        val familiarArtists = store.feedbackRows("already_known").map { it.artist }
        return DiscoveryEvidence.fromHistory(latest, store.seedArtists() + savedArtists + familiarArtists, resets)
            .also { cachedDiscoveryEvidence = it }
    }

    @Synchronized
    private fun musicalTaste(): MusicalTaste {
        cachedMusicalTaste?.let { return it }
        fun personal() = MusicalTaste.fromLikedTags(
            personalJudgments().filter { it.rating == "love" || it.rating == "like" }.map { row ->
                row.features.filter { it.startsWith("tag:") }.map { it.removePrefix("tag:") }
            },
        )
        fun MusicalTaste.orPersonal() = if (moods.isEmpty() && genres.isEmpty()) personal() else this
        val taste = when (val scope = activeScope) {
            is FeedScope.Global -> personal()
            is FeedScope.Bucket -> tasteFromEntries(activeBucketEntries(scope.bucketId).values).orPersonal()
            is FeedScope.SocialFriend -> {
                val peerBuckets = store.buckets().filter { it.ownerId == scope.peerId }
                val peer = tasteFromEntries(peerBuckets.flatMap { activeBucketEntries(it.id).values })
                if (scope.blendWithSelf) {
                    val self = personal()
                    MusicalTaste(self.moods + peer.moods, self.genres + peer.genres)
                } else peer.orPersonal()
            }
        }
        return taste.also { cachedMusicalTaste = it }
    }

    private fun BucketEntryRow.isPositive() = rating == "love" || rating == "like"

    private fun tasteFromEntries(entries: Collection<BucketEntryRow>): MusicalTaste =
        MusicalTaste.fromLikedTags(entries.filter { it.isPositive() }.distinctBy { it.key }.map { entry ->
            SocialProfile.parseTagsJson(entry.tagsJson).ifEmpty { store.candidateByKey(entry.key)?.tags.orEmpty() }
        })

    private fun criteriaEvaluator(criteria: RecommendationCriteria? = recommendationCriteria(), day: LocalDate = today()): CriteriaEvaluator {
        val selected = criteria ?: RecommendationCriteria()
        val artistHistory = discoveryEvidence()
        val evidence = if (selected.musicalFit == MusicalFit.ANY) artistHistory
            else artistHistory.copy(taste = musicalTaste())
        return selected.evaluator(day, evidence)
    }

    @Synchronized
    fun autoSkippedArtists(): List<String> = discoveryEvidence().skippedArtists.values.sortedBy { Py.casefold(it) }

    @Synchronized
    fun isAutoSkippedArtist(artist: String): Boolean = Affinity.artistKey(artist) in discoveryEvidence().skippedArtists

    @Synchronized
    fun allowSkippedArtist(artist: String) {
        val key = Affinity.artistKey(artist)
        if (key !in discoveryEvidence().skippedArtists) return
        store.addFeedback(key, ARTIST_SKIP_RESET, artist, "", "", "", clock())
        builtFor = null
        invalidatePrefetch("artist allowed again")
    }

    data class BucketSummary(
        val bucket: BucketRow,
        val trackCount: Int,
        val loveCount: Int,
    )

    data class BucketTrack(
        val rating: String,
        val createdAt: Double,
        val rec: Recommendation,
    )

    data class PreparedWildcard(
        val cand: Candidate,
        val styleLabel: String,
        val rec: Recommendation,
        internal val scope: FeedScope,
        internal val criteria: RecommendationCriteria?,
        val unconstrained: Boolean = false,
    ) {
        val key: String get() = cand.key()
    }

    /** How long next() waits for an online video lookup before handing off as a YTM search. */
    var resolveWaitMs: Long = 800

    private val netAvailable = net != null
    private val bg: java.util.concurrent.ExecutorService? = if (net != null) {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mf-video-resolve").apply { isDaemon = true } }
    } else null
    private val pendingResolves = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<ResolveResult>>()
    var lastFilterStats: Map<String, Any> = emptyMap()
        private set

    // ---- affinity / diversity / supply / enrichment / friends ----
    val sessionId: String = java.util.UUID.randomUUID().toString()
    val modelVersion: String = "${EngineConfig.VERSION}/${Affinity.MODEL_VERSION}"
    private val history = ArrayList<Diversity.Served>()
    private var model: Affinity.Model? = null
    var lastExhaustion: Map<String, Any>? = null
        private set
    var freshExpandDays: Int? = null
        @Synchronized set(v) { if (v != field) { field = v; builtFor = null; invalidatePrefetch("fresh window") } }
    @Volatile var lastfmApiKey: String = ""
    val queue = RequestQueue(store, net, clock, log)
    private val refiller = Refill(store, queue, clock, today, log)
    val enricher = MetadataEnricher(store, queue, log)

    init {
        resolver.queue = queue
        ensureBuiltInBuckets()
    }
    var lastSlot: String = ""
        private set

    /** Everything needed to reverse one rating / not-now / bucket action exactly. */
    private data class UndoEntry(
        val kind: String,
        val rec: Recommendation,
        val ratingId: Long?,
        val feedbackId: Long?,
        val weights: List<Pair<Pair<String, String>, WeightRow?>>,
        val tags: List<Pair<Pair<String, String>, TagRow?>>,
        val artistCf: String,
        val sessionPatterns: Set<String>?,
        val vibeSnapshot: List<SessionMemory.VibeEvent>,
        val bucketEntryIds: List<Long> = emptyList(),
        val secondaryFeedbackIds: List<Long> = emptyList(),
    )

    private val undoStack = ArrayDeque<UndoEntry>()
    private val servedLogIds = HashMap<String, Long>()

    data class UndoResult(val rec: Recommendation, val remaining: Int)

    companion object {
        const val MAX_UNDO = 10
        const val FRIENDS_BUCKET_ID = "friends"
        val AUDIENCE_UTILITY: Map<String, Double?> = BroadAppeal.REACTION_UTILITY.mapKeys { "group_${it.key}" }
    }

    @Synchronized
    fun hasSeed(): Boolean = store.meta("seed_version") != null

    @Synchronized
    fun seedExportedRaw(): String? = store.meta("seed_exported_raw")

    @Synchronized
    fun importText(text: String): SeedImporter.Summary {
        invalidatePrefetch("import")
        if (SocialProfile.isSocialProfile(text)) {
            val sp = importSocialProfile(text)
            return SeedImporter.Summary(kind = "social", seeds = sp.tracksImported, candidates = sp.candidatesAdded)
        }
        if (SyncSnapshot.isSyncSnapshot(text)) {
            val ms = mergeSyncSnapshot(text)
            return SeedImporter.Summary(
                kind = "sync",
                seeds = ms.seedsAdded,
                ratingsAdded = ms.ratingsAdded,
                tags = ms.tagsMerged,
                resolves = ms.resolvesAdded,
                corrections = ms.correctionsAdded,
                newRatings = ms.newRatings,
                enabledGenres = ms.remoteEnabledGenres,
                enabledGenresPresent = ms.remoteEnabledGenresPresent,
            )
        }
        val s = SeedImporter(store).importText(text, clock())
        for (r in s.newRatings) {
            if (s.kind == "seed") continue
            learning.updateFromRating(featuresFor(r.key, r.lane), r.rating, r.lane.ifEmpty { "proven" }, r.cluster)
            learning.updateArtistAffinity(r.artist, r.rating)
        }
        if (s.kind == "export" && s.enabledGenresPresent) {
            sessionDials = sessionDials.copy(enabledGenres = s.enabledGenres?.toSet())
        }
        builtFor = null
        return s
    }

    /** Export complete cross-device profile snapshot (for Google Drive appDataFolder & full backup). */
    @Synchronized
    fun exportSyncSnapshot(
        settings: Map<String, String> = emptyMap(),
        settingsUpdatedAt: Double = 0.0,
    ): String = SyncSnapshot.export(store, dials(), settings, settingsUpdatedAt, clock())

    /** Merge a remote cross-device snapshot idempotently and replay newly imported ratings into weights. */
    @Synchronized
    fun mergeSyncSnapshot(jsonText: String): SyncSnapshot.MergeSummary {
        invalidatePrefetch("sync merge")
        val ms = SyncSnapshot.merge(store, jsonText, clock())
        for (r in ms.newRatings) {
            learning.updateFromRating(featuresFor(r.key, r.lane), r.rating, r.lane.ifEmpty { "proven" }, r.cluster)
            learning.updateArtistAffinity(r.artist, r.rating)
        }
        if (ms.remoteEnabledGenresPresent || ms.remoteLane != null) {
            sessionDials = sessionDials.copy(
                lane = ms.remoteLane ?: sessionDials.lane,
                enabledGenres = if (ms.remoteEnabledGenresPresent) ms.remoteEnabledGenres?.toSet() else sessionDials.enabledGenres,
            )
        }
        builtFor = null
        log("sync merged: $ms")
        return ms
    }

    private fun familiarKeys(): Set<String> =
        store.feedbackRows("already_known").map { it.key }.toSet()

    private fun overlappingFriends(): Map<String, String> {
        val favorites = personalJudgments().filter { it.rating == "love" || it.rating == "like" }.map { it.key }.toSet()
        if (favorites.isEmpty()) return emptyMap()
        val byPeer = store.buckets(includeArchived = false).groupBy { it.ownerId }
        return buildMap {
            for (peer in store.socialPeers()) {
                val entries = byPeer[peer.peerId].orEmpty().flatMap { activeBucketEntries(it.id).values }
                if (entries.none { it.key in favorites && (it.rating == "love" || it.rating == "like") }) continue
                for (love in entries.filter { it.rating == "love" }) put(love.key, peer.displayName)
            }
        }
    }

    /**
     * Prepare one random unexplored track off-lock WITHOUT serving/logging it yet
     * (used to pre-queue 3 instant Random cards + cached 30s previews in the background).
     */
    fun prepareWildcard(
        excludeKeys: Set<String> = emptySet(),
        excludeStyles: Set<String> = emptySet(),
        enabledGenres: List<String>? = null,
        resolveVideoOnline: Boolean = true,
        unconstrained: Boolean = false,
    ): PreparedWildcard? {
        val (scope, criteria, evaluator) = synchronized(this) {
            if (unconstrained) {
                Triple(activeScope, null, criteriaEvaluator(RecommendationCriteria()))
            } else {
                val current = recommendationCriteria()
                Triple(activeScope, current, criteriaEvaluator(current))
            }
        }
        val requiredGenres = if (unconstrained) null else criteria?.requiredGenres ?: enabledGenres.takeIf { criteria == null }?.toSet()
        val styles = if (requiredGenres == null) RandomExplorer.STYLE_TAXONOMY else
            RandomExplorer.STYLE_TAXONOMY.filter { GenreTaxonomy.matchesTagSet(setOf(it), requiredGenres) }
        val (ratedTags, friends, localTracks) = synchronized(this) {
            val counts = HashMap<String, Int>()
            for (j in personalJudgments()) {
                for (f in j.features) {
                    if (f.startsWith("tag:")) {
                        val t = f.removePrefix("tag:")
                        counts[t] = (counts[t] ?: 0) + 1
                    }
                }
            }
            val blocked = store.blockedKeys() + familiarKeys() + excludeKeys
            val videos = store.blockedVideoIds()
            val proven = store.candidates("proven")
            val catalog = (if (!unconstrained && criteria?.provenOnly == true) proven else proven + store.candidates("fresh"))
                .distinctBy { it.key() }.filterNot { Originality.isBlocked(it, blocked, videos) }
            val genreFilter = if (unconstrained) null else enabledGenres.takeIf { criteria == null }?.toSet()
            val eligible = CandidateQuality.apply(catalog, session, genreFilter).kept
                .filter { evaluator.evaluate(it).eligible }
            Triple(counts, overlappingFriends(), eligible)
        }
        val fetched = if (netAvailable && (unconstrained || criteria?.provenOnly != true)) {
            runCatching {
                RandomExplorer.fetchWildcard(
                    store, queue, enricher, ratedTags, lastfmApiKey.trim(), random,
                    excludeKeys = synchronized(this) { excludeKeys + familiarKeys() + session.blockedKeys },
                    excludeStyles = excludeStyles, styles = styles, friendLoves = friends, localTracks = localTracks,
                    evaluator = evaluator,
                    rankByCriteria = !unconstrained && criteria?.hasRules == true,
                )
            }.onFailure { log("prepareWildcard failed: ${it.message}") }.getOrNull()
        } else null

        val (cand, styleLabel) = synchronized(this) {
            if (fetched != null) {
                fetched.first to fetched.second
            } else {
                if (localTracks.isEmpty()) return null
                val available = styles.filter { style ->
                    style !in excludeStyles && localTracks.any { RandomExplorer.hasStyle(it, style) }
                }
                val style = available.takeIf { it.isNotEmpty() }
                    ?.let { choices ->
                        RandomExplorer.pickUnexploredStyle(ratedTags, random, styles = choices) { style ->
                            val bestBonus = localTracks.asSequence().filter { RandomExplorer.hasStyle(it, style) }
                                .maxOfOrNull { evaluator.evaluate(it).bonus } ?: 0.0
                            1.0 + 5.0 * bestBonus
                        }
                    }
                val inStyle = if (style == null) localTracks else localTracks.filter { RandomExplorer.hasStyle(it, style) }
                val endorsed = inStyle.filter { it.key() in friends }
                val pick = (if (endorsed.isNotEmpty() && random.nextBoolean()) endorsed.random(random)
                    else RandomExplorer.pickStandout(inStyle, random, evaluator)).deepCopy()
                val label = style ?: pick.tags.firstOrNull() ?: "local catalog"
                pick.why = friends[pick.key()]?.let {
                    "Exploring $label. Loved by $it, who shares some of your favorites."
                } ?: "Exploring $label. Selected from tracks available in your local catalog."
                pick to label
            }
        }
        cand.lane = "proven"
        val rec = synchronized(this) {
            toRecommendation(cand, observe = false, slot = "wildcard", allowNetwork = false).copy(
                matchLabel = "Random · $styleLabel",
                laneLabel = "random",
            )
        }
        // RandomExplorer.fetchWildcard already ran enrichCandidate in place; only enrich local fallbacks.
        val enrichedRec = if (netAvailable && fetched == null) {
            runCatching { enrichRecommendation(rec) }.getOrNull() ?: rec
        } else rec
        val withVid = if (resolveVideoOnline && netAvailable && enrichedRec.videoId.length != 11) {
            val candVid = candVideoId(cand)
            val dzId = cand.externalIds["deezer_track"] ?: ""
            val itUrl = cand.externalIds["itunes_url"] ?: ""
            val res = runCatching { resolver.resolve(cand.artist, cand.title, candVid, allowNetworkLookup = true, deezerTrackId = dzId, itunesUrl = itUrl) }.getOrNull()
            if (res != null && res.ok && res.videoId.length == 11) withVideo(enrichedRec, res.videoId, res.source) else enrichedRec
        } else enrichedRec
        return PreparedWildcard(cand, styleLabel, withVid, scope, criteria, unconstrained)
    }

    /** Serve a previously prepared wildcard immediately (< 2 ms). */
    @Synchronized
    fun servePreparedWildcard(w: PreparedWildcard): Recommendation? {
        val criteria = if (w.unconstrained) null else recommendationCriteria()
        if (!w.unconstrained && (w.scope != activeScope || w.criteria != criteria)) return null
        val cand = w.cand.deepCopy()
        val evaluator = criteriaEvaluator(if (w.unconstrained) RecommendationCriteria() else criteria)
        if (!evaluator.evaluate(cand).eligible) return null
        val blocked = store.blockedKeys() + familiarKeys()
        if (Originality.isBlocked(cand, blocked, store.blockedVideoIds()) ||
            CandidateQuality.apply(listOf(cand), session, null).kept.isEmpty()
        ) return null
        cand.lane = "proven"
        store.putCandidate("proven", cand)
        val m = model ?: buildModel(listOf(cand))
        val parts = Affinity.parts(m, cand)
        cand.affinity = parts.z
        lastSlot = "wildcard"
        serveCandidate(Diversity.Pick(cand, "wildcard", 0.0, false), "proven", m)
        vocab.observe(cand.artist, "artist")
        if (cand.cluster.isNotEmpty() && cand.cluster != "other") vocab.observe(cand.cluster, "genre")
        cand.tags.forEach { vocab.observe(it, "tag") }
        if (!w.unconstrained) invalidatePrefetch("random wildcard")
        prefetchVideoIds()
        return w.rec.copy(
            affinity = cand.affinity,
            selection = cand.selection,
            criteriaDetails = if (w.unconstrained) emptyList() else evaluator.explanation(cand),
            isKnownArtist = if (w.unconstrained || criteria != null) evaluator.isExplored(cand.artist) else w.rec.isKnownArtist,
            matchLabel = "Random · ${w.styleLabel}",
            laneLabel = "random",
            slot = "wildcard",
        )
    }

    /**
     * Toss in a completely random, unique song from an unexplored corner of musical space
     * so the user can rate it (or launch Radio from it) to cover new musical territory.
     */
    fun tossRandomWildcard(): Recommendation? {
        val w = prepareWildcard() ?: return null
        return servePreparedWildcard(w)
    }

    // ---- Seed Radio ----

    /** Side-effect-free peek of the top [count] Radio tracks for a given card (used for instant Radio preloading). */
    @Synchronized
    fun peekRadioFor(
        artist: String,
        title: String,
        tags: List<String> = emptyList(),
        relatedArtists: List<String> = emptyList(),
        count: Int = 2,
    ): List<Recommendation> {
        val tempSeed = RadioSeed(artist.trim(), title.trim(), tags, relatedArtists)
        val seedKey = normalizeKey(artist, title)
        ensurePool(dials = sessionDials)
        val pool = (cacheProven + cacheFresh)
            .distinctBy { it.key() }
            .filter { it.key() != seedKey }
            .sortedByDescending { c ->
                val rb = radioBoostFor(c, tempSeed)
                c.selection + rb * 2.0
            }
            .take(count)
        return pool.map { c -> toRecommendation(c, observe = false, slot = "radio", allowNetwork = false) }
    }

    /** Silently warm the local pool for Seed Radio on a card only when local strong matches are sparse. */
    fun warmRadioFor(
        artist: String,
        title: String,
        tags: List<String> = emptyList(),
        relatedArtists: List<String> = emptyList(),
        minLocalMatches: Int = 3,
    ) {
        if (!netAvailable || queue.budgetLeft() < 25) return
        val tempSeed = RadioSeed(artist.trim(), title.trim(), tags, relatedArtists)
        val strongLocal = synchronized(this) {
            ensurePool(dials = sessionDials)
            (cacheProven + cacheFresh).count { radioBoostFor(it, tempSeed) >= 0.15 }
        }
        if (strongLocal >= minLocalMatches) return
        runCatching {
            val rep = refiller.refillForTrack(lastfmApiKey.trim(), artist, title, maxNew = 12)
            if (rep.added() > 0) synchronized(this) { builtFor = null }
        }.onFailure { log("warmRadioFor failed: ${it.message}") }
    }

    @Synchronized
    fun startRadio(artist: String, title: String, tags: List<String> = emptyList(), relatedArtists: List<String> = emptyList()): RadioSeed {
        val seed = RadioSeed(artist.trim(), title.trim(), tags, relatedArtists)
        radioSeed = seed
        builtFor = null
        invalidatePrefetch("radio → ${seed.label}")
        log("radio started: ${seed.label}")
        return seed
    }

    @Synchronized
    fun clearRadio() {
        if (radioSeed == null) return
        radioSeed = null
        builtFor = null
        invalidatePrefetch("radio cleared")
        log("radio cleared")
    }

    fun refillForRadio(): Refill.Report? {
        val seed = radioSeed ?: return null
        val rep = refiller.refillForTrack(lastfmApiKey.trim(), seed.artist, seed.title)
        synchronized(this) { builtFor = null }
        return rep
    }

    fun radioBoost(c: Candidate): Double {
        val seed = radioSeed ?: return 0.0
        return radioBoostFor(c, seed)
    }

    private fun radioBoostFor(c: Candidate, seed: RadioSeed): Double {
        val ak = Affinity.artistKey(c.artist)
        var boost = 0.0
        if (ak == seed.artistKey) boost = maxOf(boost, 0.30)
        if (c.relatedToArtists.any { Affinity.artistKey(it) == seed.artistKey }) boost = maxOf(boost, 0.38)
        val sim = Diversity.similarity(SessionMemory.vibeFeatures(c.artist, c.tags, c.cluster, c.relatedToArtists), seed.featureVec)
        if (sim > 0.0) boost = maxOf(boost, 0.30 * sim)
        return boost.coerceIn(0.0, 0.45)
    }

    private fun ensurePool(
        genre: String = "", adventurous: Boolean = false, obscurity: Double = 0.0,
        recency: String = "any", dials: DialSet?, force: Boolean = false,
        draft: RecommendationCriteria? = null,
    ): Pair<List<Candidate>, List<Candidate>>? {
        val scope = activeScope
        val criteria = draft ?: recommendationCriteria()
        val day = today()
        val evaluator = criteriaEvaluator(criteria, day)
        val dialKey = listOf(
            dials?.filters?.toSortedMap()?.toList(), dials?.targets?.toSortedMap()?.toList(),
            dials?.preset ?: "", dials?.enabledGenresKey(),
            Py.round(discoveryBias, 2), radioSeed?.label ?: "", scope.key(), criteria, day,
        )
        val key = listOf(genre, adventurous, Py.round(obscurity, 2), recency, dialKey)
        if (draft == null && !force && builtFor == key && (cacheProven.isNotEmpty() || cacheFresh.isNotEmpty())) return null
        if (draft == null) learning.ensurePriors()
        val blocked: Set<String>
        val blockedVids: Set<String>
        when (scope) {
            is FeedScope.Bucket -> {
                // Inside a custom vibe playlist / Friends feed: hide tracks already judged in THIS bucket
                // or globally disliked, while allowing past global likes to be discovered for a new playlist!
                val bucketKeys = activeBucketEntries(scope.bucketId).keys
                val globalDisliked = personalJudgments().filter { it.rating == "dislike" }.map { it.key }.toSet()
                blocked = bucketKeys + globalDisliked
                blockedVids = emptySet()
            }
            else -> {
                blocked = store.blockedKeys()
                blockedVids = store.blockedVideoIds()
            }
        }
        val calib = store.latestCalibration()

        val allProven = store.candidates("proven")
        val allFresh = store.candidates("fresh")
        val nProven = allProven.size
        val nFresh = allFresh.size
        val excluded = blocked + familiarKeys()
        val provenRawAll = allProven.filter { !Originality.isBlocked(it, excluded, blockedVids) }
        val freshRawAll = allFresh.filter { !Originality.isBlocked(it, excluded, blockedVids) }
        var provenRaw = provenRawAll
        var freshRaw = freshRawAll
        val enabled = dials?.enabledGenres.takeIf { criteria == null }
        val qp = CandidateQuality.apply(provenRaw, session, enabled)
        val qf = CandidateQuality.apply(freshRaw, session, enabled)
        provenRaw = qp.kept.filter { evaluator.evaluate(it).eligible }
        freshRaw = if (criteria?.provenOnly == true) emptyList()
            else qf.kept.filter { evaluator.evaluate(it).eligible }
        if (recency.isNotEmpty() && recency != "any") {
            provenRaw = Lanes.applyRecency(provenRaw, recency, day)
            freshRaw = Lanes.applyRecency(freshRaw, recency, day)
        }
        val cluster = Clusters.assign(if (genre.isNotEmpty()) listOf(genre) else emptyList(), "", "")
        val artistW = learning.artistWeights() // Dislike down-weights (soft score penalty)
        val weightRandom = if (draft == null) random else kotlin.random.Random(0)
        val wProven = learning.sampleWeights("proven", cluster, weightRandom, initializePriors = draft == null) + artistW
        val wFresh = learning.sampleWeights("fresh", cluster, weightRandom, initializePriors = draft == null) + artistW
        val freshDays = freshExpandDays ?: EngineConfig.FRESH_DAYS
        val (m, scopeCentroid, bucketProfile) = buildModelForScope(scope, provenRawAll + freshRawAll, artistW)

        // When inside a playlist with training data, gate & heavily bias candidates toward THAT playlist's taste
        // so unrelated global tracks never bleed in, while Global remains holistic across all training data.
        val bucketActive = scope is FeedScope.Bucket && bucketProfile != null && bucketProfile.hasPositives
        val allowOutsidePlaylist = criteria?.musicalFit == MusicalFit.BRIDGE || criteria?.musicalFit == MusicalFit.DIFFERENT
        val gateToPlaylist = bucketActive && !allowOutsidePlaylist
        val (proven, ps) = if (gateToPlaylist) {
            val aligned = filterForBucketAlignment(provenRaw, bucketProfile!!)
            aligned.forEach { c ->
                val metrics = Lanes.contextMetrics(c, day)
                Scorer.score(c, emptyMap(), "proven", obscurity, adventurous, genre, dials, calib, metrics, day)
            }
            aligned to mapOf("filter_rejects" to 0, "weak_or_low_confidence_rejects" to (provenRaw.size - aligned.size), "scored" to aligned.size)
        } else {
            Lanes.selectProven(store, provenRaw, wProven, obscurity, adventurous, genre, dials, calib, day)
        }
        val (fresh, fs) = if (gateToPlaylist) {
            val aligned = filterForBucketAlignment(freshRaw, bucketProfile!!)
            Lanes.selectFresh(store, aligned, emptyMap(), obscurity, adventurous, genre, dials, calib, day, minConfidence = 0.0, freshDays = freshDays)
        } else {
            Lanes.selectFresh(store, freshRaw, wFresh, obscurity, adventurous, genre, dials, calib, day, freshMinConfidence, freshDays)
        }

        val vibeFn: (Candidate) -> Double = { session.vibeScore(it) }
        val radioFn: (Candidate) -> Double = { c ->
            val rb = radioBoost(c)
            val sb = if (bucketActive) {
                val align = playlistAlignment(c, bucketProfile!!)
                (0.65 * align).coerceIn(0.0, 0.70)
            } else if (scopeCentroid.isNotEmpty()) {
                val sim = Diversity.similarity(SessionMemory.vibeFeatures(c.artist, c.tags, c.cluster, c.relatedToArtists), scopeCentroid)
                (0.28 * sim).coerceIn(0.0, 0.30)
            } else 0.0
            maxOf(rb, sb)
        }
        fun rank(pool: List<Candidate>): List<Candidate> {
            val ranked = Affinity.rank(m, pool, vibeFn = vibeFn, radioFn = radioFn)
            if (criteria?.hasRules != true) return ranked
            ranked.forEach { it.selection += evaluator.evaluate(it).bonus }
            return ranked.sortedWith(compareByDescending<Candidate> { it.selection }.thenByDescending { it.confidence })
        }
        val rankedProven = rank(proven)
        val rankedFresh = rank(fresh)
        if (draft != null) return rankedProven to rankedFresh
        model = m
        cacheProven = rankedProven
        cacheFresh = rankedFresh
        lastFilterStats = mapOf(
            "proven" to ps, "fresh" to fs, "quality" to mapOf("proven" to qp.stats, "fresh" to qf.stats),
            "funnel" to mapOf(
                "proven" to funnel(nProven, nProven - provenRawAll.size, qp.stats, provenRawAll.size - qp.kept.size, qp.kept.size - provenRaw.size, ps, cacheProven.size),
                "fresh" to funnel(nFresh, nFresh - freshRawAll.size, qf.stats, freshRawAll.size - qf.kept.size, qf.kept.size - freshRaw.size, fs, cacheFresh.size),
            ),
            "fresh_days" to freshDays,
            "model" to modelVersion,
        )
        builtFor = key
        log("pool rebuilt: proven=${cacheProven.size} fresh=${cacheFresh.size} (fresh window $freshDays d) funnel=${lastFilterStats["funnel"]}")
        return null
    }

    @Synchronized
    fun previewRecommendationCriteria(scope: FeedScope, draft: RecommendationCriteria): CriteriaPreview {
        if (scope != activeScope) return CriteriaPreview(emptyList(), 0)
        val (proven, fresh) = checkNotNull(ensurePool(dials = requestDials("auto", null), draft = draft))
        val combined = if (draft.provenOnly) proven else proven + fresh
        val eligible = combined.sortedByDescending { it.selection }.distinctBy { it.key() }
        val evaluator = criteriaEvaluator(draft)
        return CriteriaPreview(
            eligible.take(3).map { CriteriaPreviewTrack(it.artist, it.title, evaluator.explanation(it)) },
            eligible.size,
        )
    }

    private fun chooseRecommendationLane(
        lane: String, proven: List<Candidate>, fresh: List<Candidate>, served: List<Diversity.Served>,
    ): String? {
        val evaluator = recommendationCriteria()?.takeIf { it.hasRules }?.let { criteriaEvaluator(it) }
        return Diversity.chooseLane(lane, proven, fresh, served) {
            it.affinity + (evaluator?.evaluate(it)?.bonus ?: 0.0)
        }
    }

    /** Recommender.next */
    @Synchronized
    fun nextCandidate(
        lane: String = "auto", genre: String = "", adventurous: Boolean = false,
        obscurity: Double = 0.0, recency: String = "any", dials: DialSet? = null,
    ): Candidate? {
        val lanePref = if (dials != null && dials.lane.isNotEmpty() && dials.lane != "auto") dials.lane else lane
        ensurePool(genre, adventurous, obscurity, recency, dials)
        lastExhaustion = null
        val chosen = chooseRecommendationLane(lanePref, cacheProven, cacheFresh, history)
        if (chosen == null) {
            if (lanePref == "fresh") {
                @Suppress("UNCHECKED_CAST")
                lastExhaustion = mapOf(
                    "lane" to "fresh", "fresh_days" to (freshExpandDays ?: EngineConfig.FRESH_DAYS),
                    "can_expand" to (freshExpandDays == null),
                    "funnel" to ((lastFilterStats["funnel"] as? Map<String, Any>)?.get("fresh") ?: emptyMap<String, Any>()),
                )
                log("fresh lane exhausted: $lastExhaustion")
            }
            return null
        }
        val pool = if (chosen == "fresh") cacheFresh else cacheProven
        val m = model ?: return null
        val topK = if (m.bucketMode) minOf(20, pool.size) else Diversity.TOP_K
        val pick = Diversity.pick(pool, history, m.stats, m.knownArtists, topK = topK) ?: return null
        return serveCandidate(pick, chosen, m)
    }

    @Synchronized
    fun nextDiscoveryPick(
        lane: String,
        enabledGenres: List<String>?,
        kind: DiscoveryPick = DiscoveryPick.CLOSE,
        anchor: Recommendation? = null,
        trait: DiscoveryTrait? = null,
    ): Recommendation? {
        require(kind != DiscoveryPick.WILDCARD) { "Use wildcard preparation for Random picks" }
        require(trait == null || anchor != null) { "A trait needs an anchor track" }
        val dials = requestDials(lane, enabledGenres)
        ensurePool(dials = dials)
        val m = model ?: return null
        val groups = GenreTaxonomy.GROUPS.filter { it.name != "Moods" }
        fun families(tags: List<String>): Set<String> {
            val normalized = tags.map { Py.casefold(it) }.toSet()
            return groups.filter { GenreTaxonomy.matchesTagSet(normalized, it.genres) }.map { it.name }.toSet()
        }

        val seed = anchor?.let { RadioSeed(it.artist, it.title, it.tags, it.relatedToArtists) }
        val seedFamilies = anchor?.let { families(it.tags + it.cluster) }.orEmpty()
        val positiveTags = m.stats.s.filter { (feature, value) -> feature.startsWith("tag:") && value > 0.0 }
        fun sharedTag(c: Candidate): String? = Affinity.features(c).filter { it in positiveTags }
            .maxByOrNull { positiveTags.getValue(it) }?.removePrefix("tag:")
        val eligible: (Candidate) -> Boolean = { c ->
            when {
                trait != null -> {
                    val candidateFamilies = families(c.tags + c.cluster)
                    seed != null && Affinity.artistKey(c.artist) != seed.artistKey &&
                        trait.matches(c.tags) && seedFamilies.isNotEmpty() && candidateFamilies.isNotEmpty() &&
                        candidateFamilies.intersect(seedFamilies).isEmpty()
                }
                seed != null -> c.key() != normalizeKey(seed.artist, seed.title) && radioBoostFor(c, seed) >= 0.10
                kind == DiscoveryPick.BRIDGE -> Affinity.artistKey(c.artist) !in m.knownArtists && sharedTag(c) != null
                else -> true
            }
        }
        val proven = cacheProven.filter(eligible)
        val fresh = cacheFresh.filter(eligible)
        val chosen = chooseRecommendationLane(dials.lane, proven, fresh, history) ?: return null
        val pool = if (chosen == "fresh") fresh else proven
        val pick = if (seed != null || kind == DiscoveryPick.BRIDGE) {
            val ordered = if (seed == null) pool else pool.sortedByDescending { it.selection + radioBoostFor(it, seed) }
            Diversity.pick(ordered, history, m.stats, m.knownArtists)
        } else {
            val evaluator = recommendationCriteria()?.let { criteriaEvaluator(it) }
            val closest = pool.sortedByDescending { it.affinity + (evaluator?.evaluate(it)?.bonus ?: 0.0) }
            val recent = history.takeLast(Diversity.ARTIST_SPACING - 1).map { it.artistKey }.toSet()
            val c = closest.firstOrNull { Affinity.artistKey(it.artist) !in recent } ?: closest.first()
            Diversity.Pick(c, "close", 0.0, Affinity.artistKey(c.artist) in recent)
        } ?: return null
        val c = pick.cand.deepCopy()
        val (slot, label) = when {
            trait != null -> "trait" to "Keep the ${trait.label.lowercase()}"
            seed != null -> "detour" to "Radio detour"
            kind == DiscoveryPick.BRIDGE -> "bridge" to "Bridge · ${sharedTag(c)}"
            else -> "close" to "Close match"
        }
        c.why = when (slot) {
            "trait" -> "Shares the ${trait!!.label.lowercase()} tag family with ${anchor!!.title}, in a different genre."
            "detour" -> "Seed Radio match for ${anchor!!.title}. ${c.why}"
            "bridge" -> "Shares the “${sharedTag(c)}” tag with music you've rated positively, from an unfamiliar artist."
            else -> c.why
        }
        serveCandidate(pick.copy(cand = c, slot = slot), chosen, m)
        val rec = toRecommendation(c, slot = slot)
        prefetchVideoIds()
        return rec.copy(matchLabel = label)
    }

    private fun serveCandidate(pick: Diversity.Pick, chosen: String, m: Affinity.Model): Candidate {
        val cand = pick.cand
        lastSlot = if (radioSeed != null && radioBoost(cand) > 0.1) "radio" else pick.slot
        cacheProven = cacheProven.filter { it.key() != cand.key() }
        cacheFresh = cacheFresh.filter { it.key() != cand.key() }
        session.recordServed(cand.artist, cand.title)
        history += Diversity.served(cand, m.knownArtists)
        val parts = Affinity.parts(m, cand)
        // Persist actual source signals so rate() trains the real sources instead of hardcoded defaults.
        if (cand.sourceSignals.isNotEmpty()) {
            store.setMeta("sig:${cand.key()}", buildJsonObject {
                cand.sourceSignals.forEach { (k, v) -> put(k, v) }
            }.toString())
        }
        val snapshot = JsonCodec.metricsJson(cand.metrics).toMutableMap()
        snapshot["_log"] = buildJsonObject {
            put("session", sessionId); put("model", modelVersion); put("slot", pick.slot); put("slot_no", history.size)
            put("lane_choice", chosen); put("affinity", cand.affinity); put("selection", cand.selection)
            put("p_like", cand.confidence); put("legacy_score", cand.score); put("mmr_penalty", pick.mmrPenalty)
            put("spacing_relaxed", pick.relaxed); put("seed", parts.seed); put("tags", parts.tags)
            put("artist", parts.artist); put("label", parts.label); put("collab", parts.collab)
        }
        servedLogIds[cand.key()] = store.logRecommendation(
            LogRow(
                cand.artist, cand.title, cand.key(), cand.lane, cand.confidence, cand.why,
                JsonCodec.whyPartsJson(cand.whyParts).toString(), JsonObject(snapshot).toString(), clock(),
            ),
        )
        log("serve[$sessionId #${history.size}] ${pick.slot} ${cand.lane} ${cand.artist} – ${cand.title} Z=${"%.3f".format(cand.affinity)} sel=${"%.3f".format(cand.selection)} p=${"%.3f".format(cand.confidence)} mmr=${"%.3f".format(pick.mmrPenalty)}")
        return cand
    }

    /** `GET /next` — `enabledGenres` null = use session dials; else OR-include allow-list for this call. */
    @Synchronized
    fun next(lane: String = "auto", enabledGenres: List<String>? = null): Recommendation? {
        val dials = requestDials(lane, enabledGenres)
        val c = nextCandidate(lane = dials.lane, dials = dials) ?: return null
        val rec = toRecommendation(c)
        prefetchVideoIds()
        return rec
    }

    /** NetEase-style Daily Picks: diverse batch of up to [count] picks with zero side effects (not served/logged). */
    @Synchronized
    fun dailyPicks(count: Int = 25, enabledGenres: List<String>? = null): List<Recommendation> =
        peekUpcoming(count = count, lane = "auto", enabledGenres = enabledGenres)

    /**
     * Peek the next [count] upcoming cards for [lane] / [enabledGenres] with zero side effects
     * (used for preloading the next 1–2 30s previews and for Daily Picks).
     */
    @Synchronized
    fun peekUpcoming(count: Int = 2, lane: String = "auto", enabledGenres: List<String>? = null): List<Recommendation> {
        val dials = requestDials(lane, enabledGenres)
        val lanePref = dials.lane
        ensurePool(dials = dials)
        val m = model ?: return emptyList()
        var cp = cacheProven.toList()
        var cf = cacheFresh.toList()
        val simHistory = history.toMutableList()
        val out = ArrayList<Recommendation>(count)
        repeat(count) {
            val chosen = chooseRecommendationLane(lanePref, cp, cf, simHistory) ?: return out
            val pool = if (chosen == "fresh") cf else cp
            val topK = if (m.bucketMode) minOf(20, pool.size) else Diversity.TOP_K
            val pk = Diversity.pick(pool, simHistory, m.stats, m.knownArtists, topK = topK) ?: return out
            val c = pk.cand
            cp = cp.filter { it.key() != c.key() }
            cf = cf.filter { it.key() != c.key() }
            simHistory += Diversity.served(c, m.knownArtists)
            out += toRecommendation(c, observe = false, slot = pk.slot, allowNetwork = false)
        }
        return out
    }

    /** Library / History view: active latest ratings with video/artwork/playlist info for re-rating or starting Radio. */
    data class HistoryItem(
        val rating: String,
        val createdAt: Double,
        val rec: Recommendation,
        val friendsRating: String? = null,
        val playlists: List<String> = emptyList(),
    )

    @Synchronized
    fun ratedHistory(filter: String? = null, limit: Int = 200): List<HistoryItem> {
        ensureBuiltInBuckets()
        val selfBuckets = store.buckets(includeArchived = false).filter { it.ownerId == "self" }.associateBy { it.id }
        val keyBucketRatings = HashMap<String, LinkedHashMap<String, String>>()
        for (e in store.allBucketEntries(50_000)) {
            if (e.bucketId !in selfBuckets) continue
            keyBucketRatings.getOrPut(e.key) { LinkedHashMap() }[e.bucketId] = e.rating
        }
        if (filter == "friends") {
            val latestPersonal = LinkedHashMap<String, RatingRow>()
            for (r in store.ratings(100_000)) if (r.key !in latestPersonal) latestPersonal[r.key] = r
            return bucketTracks(FRIENDS_BUCKET_ID).take(limit).map { bt ->
                val k = normalizeKey(bt.rec.artist, bt.rec.title)
                val bMap = keyBucketRatings[k].orEmpty()
                val plNames = bMap.entries.filter { it.value == "love" || it.value == "like" }.mapNotNull { selfBuckets[it.key]?.name }
                HistoryItem(latestPersonal[k]?.rating ?: bt.rating, bt.createdAt, bt.rec, bt.rating, plNames)
            }
        }
        val surpriseKeys = if (filter == "surprise_favorites") {
            store.feedbackRows("surprise_love").map { it.key }.toSet()
        } else emptySet()
        val alreadyKnown = if (filter == "surprise_favorites") familiarKeys() else emptySet()
        val seen = HashSet<String>()
        val out = ArrayList<HistoryItem>()
        for (r in store.ratings(10_000)) {
            if (!seen.add(r.key)) continue
            if (filter == "surprise_favorites") {
                if (r.rating != "love" || r.key in alreadyKnown) continue
                if (r.key !in surpriseKeys && !wasWildcard(r.key)) continue
            } else if (filter != null && r.rating != filter) continue
            val cand = store.candidateByKey(r.key)
            val tags = cand?.tags?.takeIf { it.isNotEmpty() }
                ?: store.meta("feat:${r.key}")?.split('\u0001')
                    ?.filter { it.startsWith("tag:") }?.map { it.removePrefix("tag:") }
                ?: emptyList()
            val candVid = cand?.let { candVideoId(it) } ?: ""
            val res = resolver.resolve(r.artist, r.title, candVid, allowNetworkLookup = false)
            val vid = if (res.ok && res.videoId.length == 11) res.videoId else ""
            val search = YouTubeIds.searchUrl(r.artist, r.title)
            val rec = Recommendation(
                artist = r.artist, title = r.title, lane = r.lane.ifEmpty { "proven" },
                confidence = r.predictedConfidence ?: 0.0, cluster = r.cluster, tags = tags,
                ytmUrl = if (vid.isNotEmpty()) YouTubeIds.watchUrl(vid) else search,
                ytmSearchUrl = search, ytmIntent = YouTubeIds.intentUri(r.artist, r.title, vid),
                ytmHandoff = if (vid.isNotEmpty()) "watch" else "search_fallback",
                videoId = vid, resolveSource = res.source,
                album = cand?.album ?: "", releaseDate = cand?.releaseDate ?: "",
                artworkUrl = cand?.externalIds?.get("artwork_url") ?: "",
                previewUrl = cand?.previewUrl ?: "",
                deezerTrackId = cand?.externalIds?.get("deezer_track") ?: "",
                relatedToArtists = cand?.relatedToArtists ?: emptyList(),
            )
            val bMap = keyBucketRatings[r.key].orEmpty()
            val fr = bMap[FRIENDS_BUCKET_ID]?.takeIf { it == "love" || it == "like" }
            val plNames = bMap.entries.filter { it.value == "love" || it.value == "like" }.mapNotNull { selfBuckets[it.key]?.name }
            out += HistoryItem(r.rating, r.createdAt, rec, fr, plNames)
            if (out.size >= limit) break
        }
        return out
    }

    /** Add a track shared from YouTube Music (or manual entry) directly into seeds + exact video ID cache. */
    @Synchronized
    fun addManualSeed(artist: String, title: String, videoId: String = "", alsoLove: Boolean = true): Recommendation {
        val a = artist.trim()
        val t = title.trim()
        val key = normalizeKey(a, t)
        val vid = YouTubeIds.extract(videoId) ?: ""
        val now = clock()
        store.tx {
            if (!store.hasSeedKey(key)) {
                store.putSeed(SeedRow(a, t, key, "yt_shared", vid, holdout = false))
            }
            store.putBlockedKey(key)
            if (vid.length == 11) {
                store.putBlockedVideoId(vid)
                store.putResolve(ResolveRow(key, a, t, vid, 1.0, t, "ok", "yt_shared", null, now))
            }
        }
        val cluster = Clusters.assign(emptyList(), a, t)
        val search = YouTubeIds.searchUrl(a, t)
        val rec = Recommendation(
            artist = a, title = t, lane = "proven", cluster = cluster,
            ytmUrl = if (vid.length == 11) YouTubeIds.watchUrl(vid) else search,
            ytmSearchUrl = search, ytmIntent = YouTubeIds.intentUri(a, t, vid),
            ytmHandoff = if (vid.length == 11) "watch" else "search_fallback",
            videoId = vid, resolveSource = if (vid.length == 11) "yt_shared" else "",
        )
        if (alsoLove) {
            rate(a, t, "love", "proven", cluster, predictedConfidence = 1.0, shown = rec)
        } else {
            builtFor = null
            invalidatePrefetch("manual seed added")
        }
        log("seed added from share: $a – $t (vid=$vid, love=$alsoLove)")
        return rec
    }

    /** True when the ready proven pool is running low and a background refill is worthwhile. */
    @Synchronized
    fun needsAutoRefill(minReady: Int = 120): Boolean {
        if (!netAvailable || queue.budgetLeft() < 20) return false
        val lastAt = runCatching {
            store.meta("refill_last")?.let {
                Regex("\"at\"\\s*:\\s*([0-9.eE+-]+)").find(it)?.groupValues?.get(1)?.toDoubleOrNull()
            }
        }.getOrNull() ?: 0.0
        if (clock() - lastAt < 3600.0) return false // at most once per hour automatically
        ensurePool(dials = DialSet())
        return cacheProven.size < minReady
    }

    // ================= next-card prefetch =================

    @Volatile var stateGen: Long = 0
        private set

    private fun invalidatePrefetch(why: String) { stateGen++; log("prefetch invalidated: $why") }

    data class Prefetched(
        val rec: Recommendation,
        internal val pick: Diversity.Pick,
        internal val chosen: String,
        internal val gen: Long,
        internal val requestKey: String,
        internal val historySize: Int,
        val computeMs: Long,
        internal val queued: Boolean = false,
    ) { val key: String get() = pick.cand.key() }

    private fun requestDials(lane: String, enabledGenres: List<String>?): DialSet {
        val criteria = recommendationCriteria()
        if (criteria != null) {
            return sessionDials.copy(lane = if (criteria.provenOnly) "proven" else "auto", enabledGenres = null)
        }
        var dials = sessionDials
        if (lane.isNotEmpty() && lane != "auto") dials = dials.withLane(lane)
        if (enabledGenres != null) dials = dials.copy(enabledGenres = enabledGenres.map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        return dials
    }

    private fun requestKey(lane: String, d: DialSet): String =
        listOf(
            lane.ifEmpty { "auto" }, d.lane, d.preset, d.enabledGenresKey(),
            d.filters.toSortedMap(), d.targets.toSortedMap(),
            Py.round(discoveryBias, 2), radioSeed?.label ?: "", activeScope.key(),
        ).toString()

    fun prefetchNext(lane: String = "auto", enabledGenres: List<String>? = null, videoWaitMs: Long = 2_500): Prefetched? {
        val t0 = System.nanoTime()
        val pre = synchronized(this) {
            val dials = requestDials(lane, enabledGenres)
            val lanePref = dials.lane
            ensurePool(dials = dials)
            val chosen = chooseRecommendationLane(lanePref, cacheProven, cacheFresh, history) ?: return null
            val m = model ?: return null
            val pool = if (chosen == "fresh") cacheFresh else cacheProven
            val topK = if (m.bucketMode) minOf(20, pool.size) else Diversity.TOP_K
            val pick = Diversity.pick(pool, history, m.stats, m.knownArtists, topK = topK) ?: return null
            val rec = toRecommendation(pick.cand, observe = false, slot = pick.slot)
            Prefetched(rec, pick, chosen, stateGen, requestKey(lane, dials), history.size, 0)
        }
        val rec = if (pre.rec.videoId.length != 11) awaitVideo(pre.rec, videoWaitMs) ?: pre.rec else pre.rec
        val ms = (System.nanoTime() - t0) / 1_000_000
        log("prefetch ready in $ms ms: ${rec.artist} – ${rec.title} (${rec.ytmHandoff}, ${pre.pick.slot})")
        return pre.copy(rec = rec, computeMs = ms)
    }

    /**
     * Prefetch additional distinct upcoming cards (up to [count] total including [existing])
     * with zero side effects and full artist-spacing diversity across the queue.
     */
    fun prefetchQueued(
        count: Int = 3,
        existing: List<Prefetched> = emptyList(),
        lane: String = "auto",
        enabledGenres: List<String>? = null,
        videoWaitMs: Long = 0L,
    ): List<Prefetched> {
        val needed = count - existing.size
        if (needed <= 0) return emptyList()
        val t0 = System.nanoTime()
        val raw = synchronized(this) {
            val dials = requestDials(lane, enabledGenres)
            val lanePref = dials.lane
            ensurePool(dials = dials)
            val m = model ?: return emptyList()
            val reqKey = requestKey(lane, dials)
            val genNow = stateGen
            val excludedKeys = existing.map { it.key }.toMutableSet()
            var cp = cacheProven.filter { it.key() !in excludedKeys }
            var cf = cacheFresh.filter { it.key() !in excludedKeys }
            val simHistory = history.toMutableList()
            existing.forEach { simHistory += Diversity.served(it.pick.cand, m.knownArtists) }
            val out = ArrayList<Prefetched>(needed)
            repeat(needed) {
                val chosen = chooseRecommendationLane(lanePref, cp, cf, simHistory) ?: return@repeat
                val pool = if (chosen == "fresh") cf else cp
                val topK = if (m.bucketMode) minOf(20, pool.size) else Diversity.TOP_K
                val pick = Diversity.pick(pool, simHistory, m.stats, m.knownArtists, topK = topK) ?: return@repeat
                val c = pick.cand
                cp = cp.filter { it.key() != c.key() }
                cf = cf.filter { it.key() != c.key() }
                simHistory += Diversity.served(c, m.knownArtists)
                val rec = toRecommendation(c, observe = false, slot = pick.slot, allowNetwork = videoWaitMs > 0L)
                out += Prefetched(rec, pick, chosen, genNow, reqKey, history.size, 0, queued = true)
            }
            out
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        return raw.map { pre ->
            val rec = if (videoWaitMs > 0L && pre.rec.videoId.length != 11) awaitVideo(pre.rec, videoWaitMs) ?: pre.rec else pre.rec
            pre.copy(rec = rec, computeMs = ms)
        }
    }

    @Synchronized
    fun prefetchInvalidReason(p: Prefetched, lane: String = "auto", enabledGenres: List<String>? = null): String? {
        val c = p.pick.cand
        val dials = requestDials(lane, enabledGenres)
        val blocked = when (val scope = activeScope) {
            is FeedScope.Bucket -> activeBucketEntries(scope.bucketId).keys +
                personalJudgments().filter { it.rating == "dislike" }.map { it.key }.toSet()
            else -> store.blockedKeys()
        }
        val blockedVids = if (activeScope is FeedScope.Bucket) emptySet() else store.blockedVideoIds()
        return when {
            p.gen != stateGen -> "state changed (undo / dials / import / settings / friends / radio)"
            p.requestKey != requestKey(lane, dials) -> "lane or chips changed"
            !criteriaEvaluator().evaluate(c).eligible -> "recommendation criteria"
            !p.queued && p.historySize != history.size -> "another card was served"
            history.any { it.key == c.key() } -> "already served"
            Originality.isBlocked(c, blocked + familiarKeys(), blockedVids) -> "blocked"
            CandidateQuality.apply(listOf(c), session, dials.enabledGenres).kept.isEmpty() ->
                "suppressed by session (meh/dislike/skip on this artist or work) or genre chips"
            !p.pick.relaxed && Affinity.artistKey(c.artist) in history.takeLast(Diversity.ARTIST_SPACING - 1).map { it.artistKey } ->
                "artist spacing"
            activeScope !is FeedScope.Bucket && store.ratings(50).any { it.key == c.key() } -> "already rated"
            learning.artistWeights()["artist:${Learning.artistKey(c.artist)}"]?.let { it < 0 } == true &&
                store.ratings(1).firstOrNull()?.let { it.rating == "dislike" && Learning.artistKey(it.artist) == Learning.artistKey(c.artist) } == true ->
                "artist just disliked"
            else -> null
        }
    }

    data class Shown(val rec: Recommendation?, val usedPrefetch: Boolean, val reason: String?)

    @Synchronized
    fun showPrefetched(p: Prefetched, lane: String = "auto", enabledGenres: List<String>? = null): Shown {
        val why = prefetchInvalidReason(p, lane, enabledGenres)
        if (why == null) {
            ensurePool(dials = requestDials(lane, enabledGenres))
            val m = model
            if (m != null) {
                lastExhaustion = null
                serveCandidate(p.pick, p.chosen, m)
                p.pick.cand.let { c ->
                    vocab.observe(c.artist, "artist")
                    if (c.cluster.isNotEmpty() && c.cluster != "other") vocab.observe(c.cluster, "genre")
                    c.tags.forEach { vocab.observe(it, "tag") }
                }
                val rec = p.rec.copy(matchLabel = Affinity.matchLabel(p.rec.affinity, m.ratingsCount, p.rec.confidence, p.pick.slot == "exploration"))
                prefetchVideoIds()
                return Shown(rec, true, null)
            }
        }
        log("prefetch miss: ${p.rec.artist} – ${p.rec.title}: ${why ?: "no model"} → fresh pick")
        return Shown(next(lane, enabledGenres), false, why ?: "no model")
    }

    @Synchronized
    fun rateAndShowPrefetched(
        shown: Recommendation, rating: String, p: Prefetched, lane: String = "auto", enabledGenres: List<String>? = null,
    ): Pair<Int, Shown> {
        if (rating == "not_now") notNow(shown.artist, shown.title, shown.lane, shown = shown)
        else rate(shown.artist, shown.title, rating, shown.lane, shown.cluster, shown.confidence, shown = shown)
        return undoDepth() to showPrefetched(p, lane, enabledGenres)
    }

    private fun candVideoId(c: Candidate): String =
        YouTubeIds.extract(c.youtubeUrl) ?: c.externalIds["youtube"] ?: c.externalIds["youtube_id"] ?: ""

    private fun resolveInBackground(
        artist: String,
        title: String,
        candVid: String,
        deezerTrackId: String = "",
        itunesUrl: String = "",
    ): java.util.concurrent.Future<ResolveResult>? {
        val ex = bg ?: return null
        val key = normalizeKey(artist, title)
        pendingResolves[key]?.let { if (!it.isDone || runCatching { it.get().ok }.getOrDefault(false)) return it }
        if (pendingResolves.size > 200) pendingResolves.entries.removeIf { it.value.isDone }
        return ex.submit<ResolveResult> {
            resolver.resolve(artist, title, candVid, allowNetworkLookup = true, deezerTrackId = deezerTrackId, itunesUrl = itunesUrl)
        }.also { pendingResolves[key] = it }
    }

    private fun prefetchVideoIds(n: Int = 3) {
        if (!netAvailable) return
        for (c in (cacheProven.take(n - 1) + cacheFresh.take(1))) {
            val dzId = c.externalIds["deezer_track"] ?: ""
            val itUrl = c.externalIds["itunes_url"] ?: ""
            val local = resolver.resolve(c.artist, c.title, candVideoId(c), allowNetworkLookup = false)
            if (!local.ok && resolver.canLookup(c.artist, c.title)) {
                resolveInBackground(c.artist, c.title, candVideoId(c), dzId, itUrl)
            }
        }
    }

    fun awaitVideo(r: Recommendation, timeoutMs: Long = 10_000): Recommendation? {
        if (r.videoId.length == 11) return null
        val f = pendingResolves[normalizeKey(r.artist, r.title)] ?: return null
        val res = try { f.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) { return null }
        val final = resolver.resolve(r.artist, r.title, "", allowNetworkLookup = false).takeIf { it.ok } ?: res
        if (!final.ok || final.videoId.length != 11) return null
        return withVideo(r, final.videoId, final.source)
    }

    /** Enrich a displayed card on-demand (artwork, tags, album, release date, legal 30s preview) off-lock. */
    fun enrichRecommendation(r: Recommendation): Recommendation? {
        if (!netAvailable) return null
        val key = normalizeKey(r.artist, r.title)
        val cand = synchronized(this) { store.candidateByKey(key) } ?: Candidate(
            artist = r.artist, title = r.title, album = r.album, releaseDate = r.releaseDate,
            tags = r.tags, previewUrl = r.previewUrl,
            externalIds = LinkedHashMap<String, String>().apply {
                if (r.deezerTrackId.isNotEmpty()) put("deezer_track", r.deezerTrackId)
                if (r.artworkUrl.isNotEmpty()) put("artwork_url", r.artworkUrl)
            },
        )
        val changed = enricher.enrichCandidate(cand, lastfmApiKey.trim())
        if (!changed) return null
        synchronized(this) {
            val pool = if (r.lane == "fresh") "fresh" else "proven"
            if (store.candidateByKey(key) != null) store.updateCandidate(pool, cand)
            cand.tags.forEach { vocab.observe(it, "tag") }
        }
        return r.copy(
            album = cand.album.ifEmpty { r.album },
            releaseDate = cand.releaseDate.ifEmpty { r.releaseDate },
            artworkUrl = cand.externalIds["artwork_url"] ?: r.artworkUrl,
            previewUrl = cand.previewUrl.ifEmpty { r.previewUrl },
            tags = cand.tags.ifEmpty { r.tags },
            cluster = if (cand.cluster.isNotEmpty() && cand.cluster != "other") cand.cluster else r.cluster,
        )
    }

    fun enrichPoolBatch(limit: Int = 20): Int {
        if (!netAvailable) return 0
        val n = enricher.enrichBatch(limit, lastfmApiKey.trim())
        if (n > 0) synchronized(this) { builtFor = null }
        return n
    }

    fun freshPreviewUrls(r: Recommendation): List<String> {
        if (!netAvailable) return listOfNotNull(r.previewUrl.takeIf { it.isNotEmpty() })
        return enricher.freshPreviewUrls(
            artist = r.artist,
            title = r.title,
            deezerTrackId = r.deezerTrackId,
            existingUrl = r.previewUrl,
            onDeezerFound = { dz ->
                val key = normalizeKey(r.artist, r.title)
                synchronized(this) {
                    val existing = store.candidateByKey(key)
                    if (existing != null) {
                        var dirty = false
                        if (dz.trackId.isNotEmpty() && existing.externalIds["deezer_track"].isNullOrEmpty()) {
                            existing.externalIds["deezer_track"] = dz.trackId; dirty = true
                        }
                        if (dz.artworkUrl.isNotEmpty() && existing.externalIds["artwork_url"].isNullOrEmpty()) {
                            existing.externalIds["artwork_url"] = dz.artworkUrl; dirty = true
                        }
                        if (dz.previewUrl.isNotEmpty()) {
                            existing.previewUrl = dz.previewUrl; dirty = true
                        }
                        if (dirty) {
                            val pool = if (r.lane == "fresh") "fresh" else "proven"
                            store.updateCandidate(pool, existing)
                        }
                    }
                }
            },
        )
    }

    fun freshPreviewUrl(r: Recommendation): String? = freshPreviewUrls(r).firstOrNull()

    private fun withVideo(r: Recommendation, vid: String, source: String) = r.copy(
        videoId = vid, ytmUrl = YouTubeIds.watchUrl(vid), ytmHandoff = "watch",
        ytmIntent = YouTubeIds.intentUri(r.artist, r.title, vid), resolveSource = source,
    )

    private fun toRecommendation(
        c: Candidate,
        observe: Boolean = true,
        slot: String = lastSlot,
        allowNetwork: Boolean = true,
    ): Recommendation {
        val candVid = candVideoId(c)
        val dzId = c.externalIds["deezer_track"] ?: ""
        val itUrl = c.externalIds["itunes_url"] ?: ""
        var res = resolver.resolve(c.artist, c.title, candVid, allowNetworkLookup = false)
        if (allowNetwork && !res.ok && resolver.canLookup(c.artist, c.title)) {
            val f = resolveInBackground(c.artist, c.title, candVid, dzId, itUrl)
            res = try {
                f?.get(resolveWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS) ?: res
            } catch (_: java.util.concurrent.TimeoutException) {
                log("resolve: ${c.artist} – ${c.title} still looking up in background (>${resolveWaitMs} ms)")
                res.copy(status = "pending", chain = res.chain + "background")
            } catch (_: Exception) {
                res
            }
        }
        val vid = if (res.ok && res.videoId.length == 11) res.videoId else ""
        if (observe) {
            vocab.observe(c.artist, "artist")
            if (c.cluster.isNotEmpty() && c.cluster != "other") vocab.observe(c.cluster, "genre")
            c.tags.forEach { vocab.observe(it, "tag") }
        }
        val search = YouTubeIds.searchUrl(c.artist, c.title)
        val nRatings = model?.ratingsCount ?: 0
        val expanded = c.lane == "fresh" && (freshExpandDays ?: EngineConfig.FRESH_DAYS) > EngineConfig.FRESH_DAYS
        val evaluator = recommendationCriteria()?.let { criteriaEvaluator(it) }
        val known = evaluator?.isExplored(c.artist) ?: (model?.knownArtists?.contains(Affinity.artistKey(c.artist)) == true)
        return Recommendation(
            artist = c.artist, title = c.title, lane = c.lane, confidence = c.confidence, score = c.score,
            why = c.why, ytmUrl = if (vid.isNotEmpty()) YouTubeIds.watchUrl(vid) else search,
            ytmSearchUrl = search, ytmIntent = YouTubeIds.intentUri(c.artist, c.title, vid),
            ytmHandoff = if (vid.isNotEmpty()) "watch" else "search_fallback",
            videoId = vid, tags = c.tags, cluster = c.cluster, resolveSource = res.source,
            affinity = c.affinity, selection = c.selection, slot = slot,
            matchLabel = Affinity.matchLabel(c.affinity, nRatings, c.confidence, slot == "exploration"),
            laneLabel = if (expanded) "fresh (${freshExpandDays}-day)" else c.lane,
            album = c.album, releaseDate = c.releaseDate,
            artworkUrl = c.externalIds["artwork_url"] ?: "",
            previewUrl = c.previewUrl, deezerTrackId = dzId,
            isKnownArtist = known, relatedToArtists = c.relatedToArtists,
            criteriaDetails = evaluator?.explanation(c).orEmpty(),
        )
    }

    /** `POST /rate`. [shown] is the card as displayed (re-shown verbatim on undo). */
    @Synchronized
    fun rate(
        artist: String, title: String, rating: String, lane: String = "", cluster: String = "",
        predictedConfidence: Double? = null, shown: Recommendation? = null,
    ) {
        require(rating in Learning.RATINGS) { "rating must be love|like|meh|skip|dislike|not_now" }
        val key = normalizeKey(artist, title)
        val cl = cluster.ifEmpty { Clusters.assign(shown?.tags ?: emptyList(), artist, title) }
        val conf = predictedConfidence ?: store.lastLog(key)?.confidence
        val rec = shown ?: Recommendation(
            artist = artist, title = title, lane = lane, confidence = conf ?: 0.0, cluster = cl,
            ytmSearchUrl = YouTubeIds.searchUrl(artist, title), ytmUrl = YouTubeIds.searchUrl(artist, title),
            ytmHandoff = "search_fallback",
        )
        val artistCf = Py.casefold(artist).trim()
        val sessionBefore = session.blockedPatterns[artistCf]?.toSet()
        val vibeBefore = session.snapshotVibe()
        if (rating == "not_now") {
            val fid = store.addFeedback(key, "not_now", artist, title, "", lane, clock())
            pushUndo(UndoEntry("not_now", rec, null, fid, emptyList(), emptyList(), artistCf, sessionBefore, vibeBefore))
            if (sessionDials.lane != "auto") sessionDials = sessionDials.copy(lane = "auto")
            return
        }
        val features = featuresFor(key, lane)
        val learnLane = lane.ifEmpty { "proven" }
        learning.ensurePriors()
        val weightSnap = (learning.affectedKeys(features, rating, learnLane, cl) + learning.artistAffinityKeys(artist, rating))
            .distinct().map { it to store.getWeight(it.first, it.second) }
        val tagSnap = listOfNotNull(vocab.rowKey(artist, "artist")).map { it to store.getTag(it.first, it.second) }
        if (rating == "meh" || rating == "skip" || rating == "dislike") {
            session.recordNegative(artist, title, rating)
        }
        session.recordVibe(artist, rec.tags, rec.cluster.ifEmpty { cl }, rating, rec.relatedToArtists)
        builtFor = null
        val cand = store.candidateByKey(key)
        val effTags = rec.tags.ifEmpty { cand?.tags ?: emptyList() }
        val effLabel = cand?.externalIds?.get("label")
        if (store.meta("feat:$key") == null || effTags.isNotEmpty()) {
            store.setMeta("feat:$key", Affinity.features(artist, effTags, rec.cluster.ifEmpty { cl }, effLabel).joinToString("\u0001"))
        }
        val (rid, surpriseId) = store.tx {
            val now = clock()
            val id = store.addRating(RatingRow(artist, title, key, rating, lane, cl, conf, now))
            learning.updateFromRating(features, rating, learnLane, cl)
            learning.updateArtistAffinity(artist, rating)
            vocab.observe(artist, "artist")
            val ratedCard = if (shown == null && rating == "love" && wasWildcard(key)) rec.copy(slot = "wildcard") else rec
            id to recordSurpriseLove(ratedCard, key, rating, now)
        }
        pushUndo(UndoEntry(rating, rec, rid, surpriseId, weightSnap, tagSnap, artistCf, sessionBefore, vibeBefore))
    }

    private fun wasWildcard(key: String): Boolean {
        val log = store.lastLog(key) ?: return false
        return runCatching {
            val fields = Json.parseToJsonElement(log.metricsSnapshot).jsonObject
            JsonCodec.str(fields["_log"]?.jsonObject ?: return false, "slot") == "wildcard"
        }.getOrDefault(false)
    }

    private fun recordSurpriseLove(rec: Recommendation, key: String, rating: String, now: Double): Long? =
        if (rating == "love" && rec.slot == "wildcard") {
            store.addFeedback(key, "surprise_love", rec.artist, rec.title, "", rec.lane, now)
        } else null

    @Synchronized
    fun markAlreadyKnown(shown: Recommendation, love: Boolean): Int =
        rateAndBucket(shown, if (love) "love" else null, emptyMap(), alreadyKnown = true)

    @Synchronized
    fun notNow(artist: String, title: String, lane: String = "", shown: Recommendation? = null) =
        rate(artist, title, "not_now", lane, shown = shown)

    private fun pushUndo(e: UndoEntry) {
        undoStack.addLast(e)
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
    }

    @Synchronized
    fun readyPoolKeys(): Set<String> {
        ensurePool(dials = sessionDials)
        return (cacheProven + cacheFresh).map { it.key() }.toSet()
    }

    @Synchronized
    fun undoDepth(): Int = undoStack.size

    @Synchronized
    fun undo(displacedKey: String? = null): UndoResult? {
        val e = undoStack.removeLastOrNull() ?: return null
        invalidatePrefetch("undo")
        val key = normalizeKey(e.rec.artist, e.rec.title)
        store.tx {
            e.ratingId?.let { store.deleteRating(it) }
            e.feedbackId?.let { store.deleteFeedback(it) }
            e.secondaryFeedbackIds.forEach { store.deleteFeedback(it) }
            e.bucketEntryIds.forEach { store.deleteBucketEntry(it) }
            for ((k, row) in e.weights) {
                if (row == null) store.deleteWeight(k.first, k.second)
                else store.putWeight(k.first, k.second, row, clock())
            }
            for ((k, row) in e.tags) {
                if (row == null) store.deleteTag(k.first, k.second) else store.putTag(row)
            }
            if (displacedKey != null && displacedKey != key) {
                servedLogIds.remove(displacedKey)?.let { store.deleteLog(it) }
                session.blockedKeys.remove(displacedKey)
                history.indexOfLast { it.key == displacedKey }.takeIf { it >= 0 }?.let { history.removeAt(it) }
            }
        }
        if (e.artistCf.isNotEmpty()) {
            if (e.sessionPatterns == null) session.blockedPatterns.remove(e.artistCf)
            else session.blockedPatterns[e.artistCf] = e.sessionPatterns.toMutableSet()
        }
        session.restoreVibe(e.vibeSnapshot)
        session.recordServed(e.rec.artist, e.rec.title)
        cacheProven = cacheProven.filter { it.key() != key }
        cacheFresh = cacheFresh.filter { it.key() != key }
        builtFor = null
        return UndoResult(e.rec, undoStack.size)
    }

    // ================= affinity & funnel helpers =================

    private fun featuresOfJudged(r: RatingRow): List<String> =
        store.meta("feat:${r.key}")?.split('\u0001')?.filter { it.isNotEmpty() }
            ?: Affinity.features(r.artist, emptyList(), r.cluster, null)

    private fun personalJudgments(): List<Affinity.Judgment> =
        Affinity.activeJudgments(store.ratings(100_000).asReversed().map { Affinity.Judgment(it.key, it.rating, featuresOfJudged(it)) })

    private fun buildModel(pool: List<Candidate>, artistDislikes: Map<String, Double> = learning.artistWeights()): Affinity.Model {
        val active = personalJudgments()
        val sc = store.seedArtistCounts()
        return Affinity.Model(
            stats = Affinity.stats(active),
            profile = Affinity.seedProfile(sc, active),
            idf = Affinity.idf(pool),
            ratingsCount = active.size,
            knownArtists = Affinity.knownArtistsFromSeeds(sc),
            artistDislikes = artistDislikes,
            discoveryBias = discoveryBias,
        )
    }

    private data class BucketProfile(
        val artists: Set<String>,
        val tags: Set<String>,
        val clusters: Set<String>,
        val centroid: Map<String, Double>,
        val hasPositives: Boolean,
    )

    private data class ScopeModel(
        val model: Affinity.Model,
        val centroid: Map<String, Double>,
        val bucketProfile: BucketProfile? = null,
    )

    /** Alignment score in [0, 1] measuring how strongly candidate [c] matches a playlist's positive training data. */
    private fun playlistAlignment(c: Candidate, profile: BucketProfile): Double {
        if (!profile.hasPositives) return 0.0
        var score = 0.0
        val ak = Affinity.artistKey(c.artist)
        if (ak.isNotEmpty() && ak in profile.artists) score = maxOf(score, 1.0)
        if (c.relatedToArtists.any { Affinity.artistKey(it) in profile.artists }) score = maxOf(score, 0.85)

        val candTags = CandidateQuality.tagSet(c)
        if (candTags.isNotEmpty() && profile.tags.isNotEmpty()) {
            val overlap = candTags.count { it in profile.tags }
            if (overlap > 0) {
                val ratio = overlap.toDouble() / minOf(candTags.size, 4).toDouble()
                score = maxOf(score, (0.35 + 0.45 * ratio.coerceAtMost(1.0)).coerceAtMost(0.82))
            }
        }
        val cl = Py.casefold(c.cluster).trim()
        if (cl.isNotEmpty() && cl != "other" && cl in profile.clusters) {
            score = maxOf(score, 0.45)
        }
        if (profile.centroid.isNotEmpty()) {
            val sim = Diversity.similarity(SessionMemory.vibeFeatures(c.artist, c.tags, c.cluster, c.relatedToArtists), profile.centroid)
            if (sim > 0.0) score = maxOf(score, (0.80 * sim).coerceAtMost(0.80))
        }
        return score.coerceIn(0.0, 1.0)
    }

    /** Gate candidate pool strictly to tracks aligned with the active playlist (with graceful fallback only if local pool is tiny). */
    private fun filterForBucketAlignment(cands: List<Candidate>, profile: BucketProfile): List<Candidate> {
        if (!profile.hasPositives || cands.isEmpty()) return cands
        val scored = cands.map { it to playlistAlignment(it, profile) }
        val strict = scored.filter { it.second >= 0.15 }.map { it.first }
        if (strict.size >= 8) return strict
        val loose = scored.filter { it.second >= 0.05 }.map { it.first }
        if (loose.isNotEmpty()) return loose
        return cands
    }

    /**
     * Build a scope-specific [Affinity.Model] plus an optional centroid vibe vector:
     *  - Global: all personal ratings + seeds (holistic)
     *  - Bucket (Friends or custom playlist): isolated & strongly biased to THAT bucket's training data
     *  - SocialFriend: anchored on a friend's shared tracks (pure or 50/50 blended with self)
     */
    private fun buildModelForScope(
        scope: FeedScope,
        pool: List<Candidate>,
        artistDislikes: Map<String, Double>,
    ): ScopeModel {
        when (scope) {
            is FeedScope.Global -> return ScopeModel(buildModel(pool, artistDislikes), emptyMap())
            is FeedScope.Bucket -> {
                ensureBuiltInBuckets()
                val activeMap = activeBucketEntries(scope.bucketId)
                val judgments = activeMap.values.filter { it.rating != "removed" }.map { e ->
                    val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { store.candidateByKey(e.key)?.tags ?: emptyList() }
                    val cl = Clusters.assign(tags, e.artist, e.title)
                    Affinity.Judgment(e.key, e.rating, Affinity.features(e.artist, tags, cl, null))
                }
                if (judgments.isEmpty()) {
                    // Empty newly-created playlist: gracefully fall back to global model until user adds 1+ tracks
                    return ScopeModel(buildModel(pool, artistDislikes), emptyMap())
                }
                val bucketArtists = LinkedHashMap<String, Int>()
                val positiveArtistKeys = HashSet<String>()
                val positiveRawTags = HashSet<String>()
                val positiveClusters = HashSet<String>()
                val centroid = LinkedHashMap<String, Double>()
                val bucketDislikes = HashMap<String, Double>()
                var positiveCount = 0

                for (e in activeMap.values) {
                    if (e.rating == "removed") continue
                    val ak = Affinity.artistKey(e.artist)
                    if (e.rating == "dislike" && ak.isNotEmpty()) {
                        bucketDislikes["artist:$ak"] = minOf(bucketDislikes["artist:$ak"] ?: 0.0, -0.6)
                        continue
                    }
                    if (e.rating != "love" && e.rating != "like") continue
                    positiveCount++
                    val mult = if (e.rating == "love") 2 else 1
                    if (Sanitize.isPlausibleArtist(e.artist)) {
                        bucketArtists[e.artist] = (bucketArtists[e.artist] ?: 0) + mult
                    }
                    if (ak.isNotEmpty()) positiveArtistKeys += ak
                    val cand = store.candidateByKey(e.key)
                    val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { cand?.tags ?: emptyList() }
                    val cl = Clusters.assign(tags, e.artist, e.title)
                    if (cl.isNotEmpty() && cl != "other") {
                        positiveClusters += Py.casefold(cl)
                        positiveRawTags += Py.casefold(cl)
                    }
                    tags.forEach { t -> Py.casefold(t).trim().takeIf { it.isNotEmpty() }?.let { positiveRawTags += it } }
                    val fv = SessionMemory.vibeFeatures(e.artist, tags, cl, cand?.relatedToArtists ?: emptyList())
                    val w = if (e.rating == "love") 1.0 else 0.65
                    fv.forEach { (k, v) -> centroid[k] = maxOf(centroid[k] ?: 0.0, v * w) }
                }

                // Expand positive tags via GenreTaxonomy so subgenres/parent genres align seamlessly
                val expandedTags = if (positiveRawTags.isNotEmpty()) {
                    positiveRawTags + GenreTaxonomy.expandedMatchSet(positiveRawTags)
                } else emptySet()
                val profile = BucketProfile(
                    artists = positiveArtistKeys,
                    tags = expandedTags,
                    clusters = positiveClusters,
                    centroid = centroid,
                    hasPositives = positiveCount > 0,
                )
                val mergedDislikes = HashMap<String, Double>().apply {
                    artistDislikes.forEach { (k, v) -> put(k, v * 0.25) }
                    bucketDislikes.forEach { (k, v) -> put(k, minOf(get(k) ?: 0.0, v)) }
                }
                val m = Affinity.Model(
                    stats = Affinity.stats(judgments),
                    profile = Affinity.seedProfile(bucketArtists, judgments),
                    idf = Affinity.idf(pool),
                    ratingsCount = judgments.size,
                    knownArtists = Affinity.knownArtistsFromSeeds(bucketArtists),
                    artistDislikes = mergedDislikes,
                    discoveryBias = discoveryBias,
                    bucketMode = positiveCount > 0,
                    tagKappa = 1.5,
                    artistKappa = 1.0,
                )
                return ScopeModel(m, centroid, profile)
            }
            is FeedScope.SocialFriend -> {
                val peerBuckets = store.buckets(includeArchived = false).filter { it.ownerId == scope.peerId }
                val peerEntries = LinkedHashMap<String, BucketEntryRow>()
                for (b in peerBuckets) {
                    for ((k, e) in activeBucketEntries(b.id)) {
                        if (e.rating == "love" || e.rating == "like") {
                            val prev = peerEntries[k]
                            if (prev == null || (e.rating == "love" && prev.rating != "love")) peerEntries[k] = e
                        }
                    }
                }
                if (peerEntries.isEmpty()) return ScopeModel(buildModel(pool, artistDislikes), emptyMap())
                val peerJudgments = peerEntries.values.map { e ->
                    val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { store.candidateByKey(e.key)?.tags ?: emptyList() }
                    Affinity.Judgment(e.key, e.rating, Affinity.features(e.artist, tags, Clusters.assign(tags, e.artist, e.title), null))
                }
                val peerArtists = LinkedHashMap<String, Int>()
                val centroid = LinkedHashMap<String, Double>()
                for (e in peerEntries.values) {
                    if (Sanitize.isPlausibleArtist(e.artist)) {
                        peerArtists[e.artist] = (peerArtists[e.artist] ?: 0) + (if (e.rating == "love") 2 else 1)
                    }
                    val tags = SocialProfile.parseTagsJson(e.tagsJson)
                    SessionMemory.vibeFeatures(e.artist, tags, Clusters.assign(tags, e.artist, e.title))
                        .forEach { (k, v) -> centroid[k] = maxOf(centroid[k] ?: 0.0, v * 0.8) }
                }
                if (!scope.blendWithSelf) {
                    val m = Affinity.Model(
                        stats = Affinity.stats(peerJudgments),
                        profile = Affinity.seedProfile(peerArtists, peerJudgments),
                        idf = Affinity.idf(pool),
                        ratingsCount = peerJudgments.size,
                        knownArtists = Affinity.knownArtistsFromSeeds(peerArtists),
                        artistDislikes = artistDislikes.mapValues { it.value * 0.5 },
                        discoveryBias = discoveryBias,
                    )
                    return ScopeModel(m, centroid)
                }
                // 50/50 Blend: Me + Friend
                val selfActive = personalJudgments()
                val selfProf = Affinity.seedProfile(store.seedArtistCounts(), selfActive)
                val peerProf = Affinity.seedProfile(peerArtists, peerJudgments)
                val blendedProf = LinkedHashMap<String, Double>()
                for (k in selfProf.keys + peerProf.keys) {
                    blendedProf[k] = 0.5 * (selfProf[k] ?: 0.0) + 0.5 * (peerProf[k] ?: 0.0)
                }
                val blendedJudgments = selfActive + peerJudgments
                val m = Affinity.Model(
                    stats = Affinity.stats(blendedJudgments),
                    profile = blendedProf,
                    idf = Affinity.idf(pool),
                    ratingsCount = blendedJudgments.size,
                    knownArtists = Affinity.knownArtistsFromSeeds(store.seedArtistCounts()) + Affinity.knownArtistsFromSeeds(peerArtists),
                    artistDislikes = artistDislikes,
                    discoveryBias = discoveryBias,
                )
                return ScopeModel(m, centroid)
            }
        }
    }

    // ================= Taste Buckets (Playlists, Friends & Social) =================

    @Synchronized
    fun ensureBuiltInBuckets() {
        if (store.getBucket(FRIENDS_BUCKET_ID) == null) {
            val now = clock()
            store.putBucket(
                BucketRow(
                    id = FRIENDS_BUCKET_ID, name = "Friends", kind = "friends",
                    ownerId = "self", emoji = "👥", visibility = "friends",
                    createdAt = 1.0, updatedAt = now,
                ),
            )
        }
        if (store.meta("friends_bucket_migrated_v1") == null) {
            val existing = activeBucketEntries(FRIENDS_BUCKET_ID)
            for (f in store.feedbackRows("profile_judgment")) {
                val obj = runCatching { Json.parseToJsonElement(f.detail) as? JsonObject }.getOrNull() ?: continue
                if (JsonCodec.str(obj, "profile") != "personal_friends_context") continue
                val rating = JsonCodec.str(obj, "rating")
                if (rating !in setOf("love", "like", "meh", "dislike")) continue
                if (existing[f.key]?.rating == rating) continue
                val feats = (obj["features"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
                val tags = feats.filter { it.startsWith("tag:") }.map { it.removePrefix("tag:") }
                store.addBucketEntry(
                    BucketEntryRow(
                        bucketId = FRIENDS_BUCKET_ID, key = f.key, artist = f.artist, title = f.title,
                        rating = rating, tagsJson = JsonArray(tags.map { JsonPrimitive(it) }).toString(),
                        createdAt = f.createdAt,
                    ),
                )
            }
            store.setMeta("friends_bucket_migrated_v1", "1")
        }
    }

    private fun activeBucketEntries(bucketId: String): LinkedHashMap<String, BucketEntryRow> {
        val latest = LinkedHashMap<String, BucketEntryRow>()
        for (e in store.bucketEntries(bucketId)) latest[e.key] = e
        return latest
    }

    @Synchronized
    fun listBuckets(includeSocial: Boolean = false): List<BucketSummary> {
        ensureBuiltInBuckets()
        val buckets = store.buckets(includeArchived = false)
            .filter { includeSocial || it.ownerId == "self" }
        return buckets.map { b ->
            val pos = activeBucketEntries(b.id).values.filter { it.rating == "love" || it.rating == "like" }
            BucketSummary(b, pos.size, pos.count { it.rating == "love" })
        }
    }

    @Synchronized
    fun createPlaylist(name: String, emoji: String = "🎵"): BucketRow {
        ensureBuiltInBuckets()
        val clean = name.trim().ifEmpty { "My Vibe" }
        val now = clock()
        val id = "pl_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val row = BucketRow(id = id, name = clean, kind = "playlist", ownerId = "self", emoji = emoji.ifBlank { "🎵" }, createdAt = now, updatedAt = now)
        store.putBucket(row)
        return row
    }

    @Synchronized
    fun renamePlaylist(bucketId: String, newName: String, emoji: String? = null) {
        val prev = store.getBucket(bucketId) ?: return
        val clean = newName.trim().ifEmpty { prev.name }
        store.putBucket(prev.copy(name = clean, emoji = emoji ?: prev.emoji, updatedAt = clock()))
    }

    @Synchronized
    fun linkBucketYouTubePlaylist(bucketId: String, ytPlaylistId: String) {
        val prev = store.getBucket(bucketId) ?: return
        store.putBucket(prev.copy(ytPlaylistId = ytPlaylistId.trim(), updatedAt = clock()))
    }

    @Synchronized
    fun deletePlaylist(bucketId: String) {
        if (bucketId == FRIENDS_BUCKET_ID) return
        val prev = store.getBucket(bucketId) ?: return
        store.putBucket(prev.copy(archived = true, updatedAt = clock()))
        if ((activeScope as? FeedScope.Bucket)?.bucketId == bucketId) activeScope = FeedScope.Global
    }

    @Synchronized
    fun bucketsContainingTrack(key: String): Map<String, String> {
        ensureBuiltInBuckets()
        val selfIds = store.buckets(includeArchived = false).filter { it.ownerId == "self" }.map { it.id }.toSet()
        val latest = LinkedHashMap<String, String>()
        for (e in store.allBucketEntries(50_000)) {
            if (e.key == key && e.bucketId in selfIds) latest[e.bucketId] = e.rating
        }
        return latest.filterValues { it == "love" || it == "like" }
    }

    @Synchronized
    fun bucketTracks(bucketId: String): List<BucketTrack> {
        ensureBuiltInBuckets()
        return activeBucketEntries(bucketId).values
            .filter { it.rating == "love" || it.rating == "like" }
            .sortedWith(compareByDescending<BucketEntryRow> { if (it.rating == "love") 2 else 1 }.thenByDescending { it.createdAt })
            .map { e ->
                val cand = store.candidateByKey(e.key)
                val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { cand?.tags ?: emptyList() }
                val res = resolver.resolve(e.artist, e.title, e.videoId.ifEmpty { cand?.let { candVideoId(it) } ?: "" }, allowNetworkLookup = false)
                val vid = if (res.ok && res.videoId.length == 11) res.videoId else e.videoId.takeIf { it.length == 11 } ?: ""
                val search = YouTubeIds.searchUrl(e.artist, e.title)
                val rec = Recommendation(
                    artist = e.artist, title = e.title, lane = "proven",
                    cluster = Clusters.assign(tags, e.artist, e.title), tags = tags,
                    ytmUrl = if (vid.isNotEmpty()) YouTubeIds.watchUrl(vid) else search,
                    ytmSearchUrl = search, ytmIntent = YouTubeIds.intentUri(e.artist, e.title, vid),
                    ytmHandoff = if (vid.isNotEmpty()) "watch" else "search_fallback",
                    videoId = vid, resolveSource = res.source,
                    album = e.album.ifEmpty { cand?.album ?: "" },
                    releaseDate = e.releaseDate.ifEmpty { cand?.releaseDate ?: "" },
                    artworkUrl = e.artworkUrl.ifEmpty { cand?.externalIds?.get("artwork_url") ?: "" },
                    previewUrl = e.previewUrl.ifEmpty { cand?.previewUrl ?: "" },
                    deezerTrackId = cand?.externalIds?.get("deezer_track") ?: "",
                    relatedToArtists = cand?.relatedToArtists ?: emptyList(),
                )
                BucketTrack(e.rating, e.createdAt, rec)
            }
    }

    /** Toggle or set a single track's membership in a playlist/bucket without advancing cards (for Library / Save & Stay). */
    @Synchronized
    fun setTrackBucket(rec: Recommendation, bucketId: String, rating: String) {
        ensureBuiltInBuckets()
        val key = normalizeKey(rec.artist, rec.title)
        val now = clock()
        val tagsJson = JsonArray(rec.tags.map { JsonPrimitive(it) }).toString()
        store.tx {
            store.addBucketEntry(
                BucketEntryRow(
                    bucketId = bucketId, key = key, artist = rec.artist, title = rec.title,
                    rating = rating, tagsJson = tagsJson, videoId = rec.videoId,
                    artworkUrl = rec.artworkUrl, previewUrl = rec.previewUrl,
                    album = rec.album, releaseDate = rec.releaseDate, createdAt = now,
                ),
            )
            if (bucketId == FRIENDS_BUCKET_ID && rating in setOf("love", "like", "meh", "dislike", "removed")) {
                val detail = buildJsonObject {
                    put("profile", "personal_friends_context"); put("rating", rating)
                    put("features", JsonArray(Affinity.features(rec.artist, rec.tags, rec.cluster, null).map { JsonPrimitive(it) }))
                }
                store.addFeedback(key, "profile_judgment", rec.artist, rec.title, detail.toString(), rec.lane, now)
            }
        }
        // Always rebuild & drop stale cached session vibe for that bucket when modified
        if (rating == "removed") {
            val scopeKey = FeedScope.Bucket(bucketId).key()
            val ak = Affinity.artistKey(rec.artist)
            if (ak.isNotEmpty()) {
                val filterOut: (List<SessionMemory.VibeEvent>) -> List<SessionMemory.VibeEvent> = { evs ->
                    evs.filterNot { ("artist:$ak") in it.features }
                }
                vibeByScope[scopeKey]?.let { vibeByScope[scopeKey] = filterOut(it) }
                if (activeScope.key() == scopeKey) session.restoreVibe(filterOut(session.snapshotVibe()))
            }
        }
        builtFor = null
        invalidatePrefetch("bucket updated: $bucketId ($rating)")
    }

    /**
     * Remove a track from [bucketId], purging its training influence on that playlist's algorithm,
     * and return its previous active rating (e.g. "love" or "like") so Undo can restore it cleanly.
     */
    @Synchronized
    fun removeTrackFromBucket(rec: Recommendation, bucketId: String): String? {
        ensureBuiltInBuckets()
        val key = normalizeKey(rec.artist, rec.title)
        val prev = activeBucketEntries(bucketId)[key]?.rating?.takeIf { it != "removed" }
        setTrackBucket(rec, bucketId, "removed")
        return prev
    }

    /** Restore a previously removed track back into [bucketId] with its exact prior rating & training weight. */
    @Synchronized
    fun restoreTrackToBucket(rec: Recommendation, bucketId: String, previousRating: String) {
        val rating = previousRating.takeIf { it in setOf("love", "like", "meh", "dislike") } ?: "like"
        setTrackBucket(rec, bucketId, rating)
    }

    /**
     * Atomically record an optional personal global rating AND 1+ Taste Bucket ratings (e.g. Me + Friends,
     * Friends Only, or multi-playlist quick-bucketing) with ONE single UndoEntry that reverses everything cleanly!
     */
    @Synchronized
    fun rateAndBucket(
        shown: Recommendation,
        personalRating: String?,
        bucketRatings: Map<String, String>,
        alreadyKnown: Boolean = false,
        invalidatePrefetch: Boolean = true,
    ): Int {
        ensureBuiltInBuckets()
        val key = normalizeKey(shown.artist, shown.title)
        val cl = shown.cluster.ifEmpty { Clusters.assign(shown.tags, shown.artist, shown.title) }
        val lane = shown.lane.ifEmpty { "proven" }
        val now = clock()
        val artistCf = Py.casefold(shown.artist).trim()
        val sessionBefore = session.blockedPatterns[artistCf]?.toSet()
        val vibeBefore = session.snapshotVibe()
        val tagsJson = JsonArray(shown.tags.map { JsonPrimitive(it) }).toString()

        var ratingId: Long? = null
        var weightSnap: List<Pair<Pair<String, String>, WeightRow?>> = emptyList()
        var tagSnap: List<Pair<Pair<String, String>, TagRow?>> = emptyList()
        val bucketEntryIds = ArrayList<Long>()
        val secondaryFeedbackIds = ArrayList<Long>()

        val cand = store.candidateByKey(key)
        val effTags = shown.tags.ifEmpty { cand?.tags ?: emptyList() }
        val effLabel = cand?.externalIds?.get("label")
        if (store.meta("feat:$key") == null || effTags.isNotEmpty()) {
            store.setMeta("feat:$key", Affinity.features(shown.artist, effTags, cl, effLabel).joinToString("\u0001"))
        }

        val features = if (personalRating != null && personalRating != "not_now") featuresFor(key, lane) else emptyMap()
        if (personalRating != null && personalRating != "not_now") {
            require(personalRating in Learning.RATINGS) { "invalid rating $personalRating" }
            learning.ensurePriors()
            weightSnap = (learning.affectedKeys(features, personalRating, lane, cl) + learning.artistAffinityKeys(shown.artist, personalRating))
                .distinct().map { it to store.getWeight(it.first, it.second) }
            tagSnap = listOfNotNull(vocab.rowKey(shown.artist, "artist")).map { it to store.getTag(it.first, it.second) }
            if (personalRating == "meh" || personalRating == "skip" || personalRating == "dislike") {
                session.recordNegative(shown.artist, shown.title, personalRating)
            }
            session.recordVibe(shown.artist, shown.tags, cl, personalRating, shown.relatedToArtists)
        } else {
            // Playlist/Friends-only judgment still marks track served in session and nudges session vibe
            session.recordServed(shown.artist, shown.title)
            bucketRatings.values.firstOrNull()?.let { r ->
                session.recordVibe(shown.artist, shown.tags, cl, r, shown.relatedToArtists)
            }
        }

        store.tx {
            if (personalRating != null && personalRating != "not_now") {
                val conf = shown.confidence.takeIf { it > 0.0 } ?: store.lastLog(key)?.confidence
                ratingId = store.addRating(RatingRow(shown.artist, shown.title, key, personalRating, lane, cl, conf, now))
                learning.updateFromRating(features, personalRating, lane, cl)
                learning.updateArtistAffinity(shown.artist, personalRating)
                vocab.observe(shown.artist, "artist")
                if (!alreadyKnown) recordSurpriseLove(shown, key, personalRating, now)?.let { secondaryFeedbackIds += it }
            }
            if (alreadyKnown) {
                secondaryFeedbackIds += store.addFeedback(key, "already_known", shown.artist, shown.title, "", lane, now)
            }
            for ((bid, bRating) in bucketRatings) {
                if (bRating.isBlank()) continue
                bucketEntryIds += store.addBucketEntry(
                    BucketEntryRow(
                        bucketId = bid, key = key, artist = shown.artist, title = shown.title,
                        rating = bRating, tagsJson = tagsJson, videoId = shown.videoId,
                        artworkUrl = shown.artworkUrl, previewUrl = shown.previewUrl,
                        album = shown.album, releaseDate = shown.releaseDate, createdAt = now,
                    ),
                )
                if (bid == FRIENDS_BUCKET_ID && bRating in setOf("love", "like", "meh", "dislike")) {
                    val detail = buildJsonObject {
                        put("profile", "personal_friends_context"); put("rating", bRating)
                        put("features", JsonArray(Affinity.features(shown.artist, shown.tags, cl, null).map { JsonPrimitive(it) }))
                    }
                    secondaryFeedbackIds += store.addFeedback(key, "profile_judgment", shown.artist, shown.title, detail.toString(), lane, now)
                }
            }
        }
        builtFor = null
        if (invalidatePrefetch) invalidatePrefetch("rateAndBucket")
        pushUndo(
            UndoEntry(
                kind = personalRating ?: "bucket",
                rec = shown,
                ratingId = ratingId,
                feedbackId = null,
                weights = weightSnap,
                tags = tagSnap,
                artistCf = artistCf,
                sessionPatterns = sessionBefore,
                vibeSnapshot = vibeBefore,
                bucketEntryIds = bucketEntryIds,
                secondaryFeedbackIds = secondaryFeedbackIds,
            ),
        )
        return undoDepth()
    }

    /**
     * Asymmetric scope-aware rating:
     *  - In Global / SocialFriend: normal personal rating.
     *  - In a Bucket (Friends / custom vibe playlist):
     *      - Positive (love/like) adds to the playlist AND teaches Global taste!
     *      - Negative (meh/dislike) rejects it ONLY for this playlist's vibe (leaves Global solo taste intact!).
     */
    @Synchronized
    fun rateInActiveScope(shown: Recommendation, rating: String): Int {
        val scope = activeScope
        if (scope is FeedScope.Bucket && rating != "skip" && rating != "not_now") {
            return if (rating == "love" || rating == "like") {
                rateAndBucket(shown, personalRating = rating, bucketRatings = mapOf(scope.bucketId to rating), invalidatePrefetch = false)
            } else {
                rateAndBucket(shown, personalRating = null, bucketRatings = mapOf(scope.bucketId to rating), invalidatePrefetch = false)
            }
        }
        if (rating == "not_now") notNow(shown.artist, shown.title, shown.lane, shown = shown)
        else rate(shown.artist, shown.title, rating, shown.lane, shown.cluster, shown.confidence, shown = shown)
        return undoDepth()
    }

    /** Fast atomically-prefetched rate for active scope or explicit Me+Friends / multi-bucket actions. */
    @Synchronized
    fun rateAndBucketWithPrefetch(
        shown: Recommendation,
        personalRating: String?,
        bucketRatings: Map<String, String>,
        p: Prefetched,
        lane: String = "auto",
        enabledGenres: List<String>? = null,
    ): Pair<Int, Shown> {
        val depth = rateAndBucket(shown, personalRating, bucketRatings, invalidatePrefetch = false)
        return depth to showPrefetched(p, lane, enabledGenres)
    }

    // ---- Social Peers & Portable Profile Sharing ----

    @Synchronized
    fun socialPeers(): List<SocialPeerRow> = store.socialPeers()

    @Synchronized
    fun socialPeerBuckets(peerId: String): List<BucketSummary> =
        store.buckets(includeArchived = false).filter { it.ownerId == peerId }.map { b ->
            val pos = activeBucketEntries(b.id).values.filter { it.rating == "love" || it.rating == "like" }
            BucketSummary(b, pos.size, pos.count { it.rating == "love" })
        }

    @Synchronized
    fun deleteSocialPeer(peerId: String) {
        store.buckets(includeArchived = true).filter { it.ownerId == peerId }.forEach { store.deleteBucket(it.id) }
        store.deleteSocialPeer(peerId)
        if ((activeScope as? FeedScope.SocialFriend)?.peerId == peerId) activeScope = FeedScope.Global
    }

    @Synchronized
    fun exportShareableProfile(displayName: String, bucketIds: List<String>? = null, includeGlobalLikes: Boolean = true): String {
        ensureBuiltInBuckets()
        return SocialProfile.export(store, displayName, bucketIds, includeGlobalLikes, clock())
    }

    @Synchronized
    fun importSocialProfile(jsonText: String): SocialProfile.ImportSummary {
        val sum = SocialProfile.import(store, jsonText, clock())
        builtFor = null
        invalidatePrefetch("social profile imported")
        return sum
    }

    // ---- Categorized Genre Counts & On-Demand Genre / Bucket Refill ----

    @Synchronized
    fun genreMatchCounts(): Map<String, Int> {
        val blocked = store.blockedKeys()
        val blockedVids = store.blockedVideoIds()
        val ready = (store.candidates("proven") + store.candidates("fresh"))
            .filter { !Originality.isBlocked(it, blocked, blockedVids) }
            .map { CandidateQuality.stampClusterTags(it); CandidateQuality.tagSet(it) }
        val counts = LinkedHashMap<String, Int>()
        for (g in GenreTaxonomy.ALL_GENRES) {
            val exp = GenreTaxonomy.expandedMatchSet(listOf(g))
            counts[g] = ready.count { ts -> ts.any { it in exp } }
        }
        return counts
    }

    fun refillForGenres(genres: Collection<String>, maxNew: Int = 36): Refill.Report {
        val rep = refiller.refillForGenres(genres, lastfmApiKey.trim(), maxNew)
        if (rep.added() > 0) synchronized(this) { builtFor = null; invalidatePrefetch("genre refill") }
        return rep
    }

    fun refillForBucket(bucketId: String, maxNew: Int = 40): Refill.Report {
        val (tracks, topTags) = synchronized(this) {
            val pos = activeBucketEntries(bucketId).values.filter { it.rating == "love" || it.rating == "like" }
            val tagCounts = HashMap<String, Int>()
            for (e in pos) {
                val mult = if (e.rating == "love") 2 else 1
                val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { store.candidateByKey(e.key)?.tags ?: emptyList() }
                for (t in tags) {
                    val norm = Py.casefold(t).trim()
                    if (norm.isNotEmpty() && norm != "other") tagCounts[norm] = (tagCounts[norm] ?: 0) + mult
                }
            }
            val sortedTags = tagCounts.entries.sortedByDescending { it.value }.map { it.key }.take(5)
            pos.map { it.artist to it.title } to sortedTags
        }
        if (tracks.isEmpty()) return Refill.Report(emptyMap(), listOf("bucket empty"))
        val rep = refiller.refillForBucket(lastfmApiKey.trim(), tracks, maxNew, bucketTags = topTags)
        if (rep.added() > 0) synchronized(this) { builtFor = null; invalidatePrefetch("bucket refill") }
        return rep
    }

    // ---- Editable Skip List & YouTube Liked Songs Importer ----

    @Synchronized
    fun skipList(): List<String> =
        (YouTubeLikedClassifier.DEFAULT_SKIP_ARTISTS + SeedImporter.skipList(store))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { Py.casefold(it) }

    @Synchronized
    fun addToSkipList(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val next = (skipList() + clean).distinctBy { Py.casefold(it) }
        store.setMeta("skip_list", JsonArray(next.map { JsonPrimitive(it) }).toString())
    }

    @Synchronized
    fun removeFromSkipList(name: String) {
        val cf = Py.casefold(name.trim())
        val next = SeedImporter.skipList(store).filterNot { Py.casefold(it.trim()) == cf }
        store.setMeta("skip_list", JsonArray(next.map { JsonPrimitive(it) }).toString())
    }

    data class ImportLikedSummary(
        val imported: Int,
        val alreadyLoved: Int,
        val skipped: Int,
    ) {
        override fun toString(): String = buildString {
            append("Imported $imported Loved song(s)")
            if (alreadyLoved > 0) append(" · $alreadyLoved already Loved")
            if (skipped > 0) append(" · $skipped skipped")
        }
    }

    /**
     * Batch-import verified YouTube Liked songs as full "love" ratings + seeds + resolved video IDs.
     * Idempotent: already-Loved songs are skipped without double-counting.
     */
    @Synchronized
    fun importLikedSongsAsLoved(items: List<YouTubeLikedClassifier.ClassifiedVideo>): ImportLikedSummary {
        val latestRatings = LinkedHashMap<String, RatingRow>()
        for (r in store.ratings(100_000)) {
            if (r.key !in latestRatings) latestRatings[r.key] = r
        }
        var imported = 0
        var alreadyLoved = 0
        var skipped = 0
        var ts = clock()
        learning.ensurePriors()

        store.tx {
            for (item in items) {
                val a = item.parsedArtist.trim()
                val t = item.parsedTitle.trim()
                if (a.isEmpty() || t.isEmpty() || a == "Unknown") {
                    skipped++; continue
                }
                val key = normalizeKey(a, t)
                val vid = YouTubeIds.extract(item.video.videoId) ?: ""
                if (latestRatings[key]?.rating == "love") {
                    // Still backfill exact video ID if missing
                    if (vid.length == 11 && store.resolveCacheOk(key) == null) {
                        store.putResolve(ResolveRow(key, a, t, vid, 1.0, t, "ok", "yt_liked_import", null, ts))
                    }
                    alreadyLoved++; continue
                }
                ts += 0.001
                val cleanTags = Refill.cleanCrowdTags(item.video.tags, maxTags = 6)
                val cl = Clusters.assign(cleanTags, a, t)
                if (!store.hasSeedKey(key)) {
                    store.putSeed(SeedRow(a, t, key, "yt_liked_import", vid, holdout = false))
                }
                store.putBlockedKey(key)
                if (vid.length == 11) {
                    store.putBlockedVideoId(vid)
                    store.putResolve(ResolveRow(key, a, t, vid, 1.0, t, "ok", "yt_liked_import", null, ts))
                }
                if (store.meta("feat:$key") == null || cleanTags.isNotEmpty()) {
                    store.setMeta("feat:$key", Affinity.features(a, cleanTags, cl, null).joinToString("\u0001"))
                }
                val row = RatingRow(a, t, key, "love", "proven", cl, 1.0, ts)
                store.addRating(row)
                latestRatings[key] = row
                learning.updateFromRating(mapOf("artist_overlap" to 0.7), "love", "proven", cl)
                learning.updateArtistAffinity(a, "love")
                vocab.observe(a, "artist")
                cleanTags.forEach { vocab.observe(it, "tag") }
                imported++
            }
        }
        if (imported > 0) {
            builtFor = null
            invalidatePrefetch("youtube liked songs imported ($imported)")
        }
        log("importLikedSongsAsLoved: imported=$imported alreadyLoved=$alreadyLoved skipped=$skipped")
        return ImportLikedSummary(imported, alreadyLoved, skipped)
    }

    private fun funnel(
        total: Int, blocked: Int, quality: Map<String, Int>, qualityDropped: Int, recencyDropped: Int,
        lane: Map<String, Int>, served: Int,
    ): Map<String, Any> = linkedMapOf(
        "candidates" to total,
        "rejected_blocked" to blocked,
        "rejected_quality" to qualityDropped,
        "quality_detail" to quality,
        "rejected_recency_filter" to recencyDropped,
        "lane_detail" to lane,
        "eligible" to served,
    )

    @Synchronized
    fun funnelReport(): Map<String, Any> {
        ensurePool(dials = sessionDials)
        @Suppress("UNCHECKED_CAST")
        return (lastFilterStats["funnel"] as? Map<String, Any> ?: emptyMap()) +
            mapOf("refill_last" to (store.meta("refill_last") ?: ""), "queue" to queue.status())
    }

    // ---- supply: multi-source on-device refill ----

    fun refill(maxNew: Int = 120, enableExtendedSources: Boolean = true): Refill.Report {
        val (tracks, artists, seeds) = synchronized(this) {
            val active = personalJudgments().filter { Affinity.UTILITY[it.rating]?.let { u -> u > 0 } == true }
            val byKey = store.ratings(100_000).associateBy { it.key }
            val t = active.asReversed().mapNotNull { j -> byKey[j.key]?.let { it.artist to it.title } }.take(25)
            val skip = SeedImporter.skipList(store)
            val a = (t.map { it.first } + store.seedArtistCounts().entries.sortedByDescending { it.value }.map { it.key })
                .filter { Sanitize.isPlausibleArtist(it) && !TitleFilters.artistSkipped(it, skip) }
                .distinctBy { Affinity.artistKey(it) }.take(40)
            val s = store.allSeeds(2000)
                .filter { Sanitize.isPlausibleArtist(it.artist) && !TitleFilters.artistSkipped(it.artist, skip) }
                .map { it.artist to it.title }
            Triple(t, a, s)
        }
        val rep = refiller.run(lastfmApiKey.trim(), tracks, artists, maxNew, seeds, enableExtendedSources)
        synchronized(this) { builtFor = null }
        return rep
    }

    // ---- friends mode ----

    data class FriendsCard(val rec: Recommendation, val personal: Double, val broad: Double, val audience: Double)

    private fun listenerRef(kind: String): List<Double> =
        store.metaWithPrefix("lfm_listeners:$kind:").values.mapNotNull { it.toDoubleOrNull() }.sorted()

    private fun catalogPopRef(): List<Double> =
        (store.candidates("proven") + store.candidates("fresh")).mapNotNull { it.popularity }.sorted()

    private fun broadAppealOf(
        artist: String,
        title: String,
        tags: List<String>,
        refT: List<Double>,
        refA: List<Double>,
        catalogPop: Double? = null,
        refCatalog: List<Double> = emptyList(),
    ): Double {
        val t = store.meta("lfm_listeners:track:${normalizeKey(artist, title)}")?.toDoubleOrNull()
        val a = store.meta("lfm_listeners:artist:${Affinity.artistKey(artist)}")?.toDoubleOrNull()
        if (t != null || a != null || refT.isNotEmpty() || refA.isNotEmpty()) {
            return BroadAppeal.appeal(t, a, tags, refT, refA)
        }
        if (catalogPop != null && refCatalog.isNotEmpty()) {
            val e = BroadAppeal.ecdf(refCatalog, catalogPop) ?: 0.5
            val m = BroadAppeal.tagMainstream(tags) ?: 0.5
            return 0.75 * e + 0.25 * m
        }
        return BroadAppeal.appeal(null, null, tags, refT, refA)
    }

    private fun profileJudgments(profile: String): List<Affinity.Judgment> {
        val rows = store.feedbackRows("profile_judgment").mapNotNull { r ->
            val d = runCatching { Json.parseToJsonElement(r.detail) as JsonObject }.getOrNull() ?: return@mapNotNull null
            if ((d["profile"] as? JsonPrimitive)?.content != profile) return@mapNotNull null
            val rating = (d["rating"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val feats = (d["features"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                ?: Affinity.features(r.artist, emptyList(), "", null)
            Affinity.Judgment(r.key, rating, feats)
        }
        val baseUtil = if (profile == "audience:group") AUDIENCE_UTILITY else Affinity.UTILITY
        val withTombstone = baseUtil + ("removed" to null)
        return Affinity.activeJudgments(rows, withTombstone).filter { it.rating != "removed" }
    }

    /**
     * Friends playback queue: my Loved/Liked tracks (+ my YouTube likes at A=0.5)
     * whose broad appeal B ≥ [minB], ranked by A·B. When [useCatalogFallback] is true
     * (Android UI), uses Deezer catalog popularity if Last.fm listener counts aren't loaded yet.
     */
    @Synchronized
    fun friendsQueue(
        limit: Int = 30,
        minB: Double = BroadAppeal.MIN_B,
        useCatalogFallback: Boolean = false,
    ): List<FriendsCard> {
        ensureBuiltInBuckets()
        val refT = listenerRef("track")
        val refA = listenerRef("artist")
        val refCat = if (useCatalogFallback && refT.isEmpty()) catalogPopRef() else emptyList()
        val artistPopMax = if (refCat.isNotEmpty()) {
            val m = HashMap<String, Double>()
            for (c in store.candidates("proven") + store.candidates("fresh")) {
                val p = c.popularity ?: continue
                val ak = Affinity.artistKey(c.artist)
                m[ak] = maxOf(m[ak] ?: 0.0, p)
            }
            m
        } else emptyMap()
        val aud = Affinity.stats(profileJudgments("audience:group"), AUDIENCE_UTILITY)
        val seen = HashSet<String>()
        val explicitOut = ArrayList<Pair<Int, FriendsCard>>()
        val autoOut = ArrayList<FriendsCard>()

        // 1. Explicitly tagged Friends songs (Friends Love / Friends Like) ALWAYS surface first, even if broadAppeal < minB!
        for (e in activeBucketEntries(FRIENDS_BUCKET_ID).values) {
            val tier = when (e.rating) { "love" -> 2; "like" -> 1; else -> continue }
            if (!seen.add(e.key)) continue
            val cand = store.candidateByKey(e.key)
            val tags = SocialProfile.parseTagsJson(e.tagsJson).ifEmpty { cand?.tags ?: emptyList() }
            val pop = if (useCatalogFallback) cand?.popularity ?: artistPopMax[Affinity.artistKey(e.artist)] else null
            val b = broadAppealOf(e.artist, e.title, tags, refT, refA, pop, refCat)
            val a = if (tier == 2) 1.0 else 0.75
            val cl = Clusters.assign(tags, e.artist, e.title)
            val card = friendsCard(
                e.artist, e.title, cl, tags, a, b, aud, Affinity.features(e.artist, tags, cl, null),
                videoId = e.videoId, cand = cand,
            )
            val labeled = card.copy(
                rec = card.rec.copy(
                    matchLabel = if (tier == 2) "Friends Love" else "Friends Like",
                    why = "Picked for Friends (${e.rating}) · broad appeal ${"%.2f".format(b)}",
                    artworkUrl = e.artworkUrl.ifEmpty { card.rec.artworkUrl },
                    previewUrl = e.previewUrl.ifEmpty { card.rec.previewUrl },
                ),
            )
            explicitOut += (tier to labeled)
        }

        // 2. Algorithmic broad-appeal solo Loves/Likes
        val byKey = store.ratings(100_000).associateBy { it.key }
        for (j in personalJudgments()) {
            val a = when (j.rating) { "love" -> 1.0; "like" -> 0.5; else -> continue }
            val r = byKey[j.key] ?: continue
            if (!seen.add(j.key)) continue
            val cand = store.candidateByKey(j.key)
            val tags = j.features.filter { it.startsWith("tag:") }.map { it.removePrefix("tag:") }
            val pop = if (useCatalogFallback) cand?.popularity ?: artistPopMax[Affinity.artistKey(r.artist)] else null
            val b = broadAppealOf(r.artist, r.title, tags, refT, refA, pop, refCat)
            if (b >= minB) autoOut += friendsCard(r.artist, r.title, r.cluster, tags, a, b, aud, j.features, cand = cand)
        }
        for (s in store.likedSeeds()) {
            if (s.holdout || !seen.add(s.key)) continue
            val pop = if (useCatalogFallback) artistPopMax[Affinity.artistKey(s.artist)] else null
            val b = broadAppealOf(s.artist, s.title, emptyList(), refT, refA, pop, refCat)
            if (b >= minB) autoOut += friendsCard(s.artist, s.title, "", emptyList(), 0.5, b, aud, Affinity.features(s.artist, emptyList(), "", null), s.videoId)
        }

        val sortedExplicit = explicitOut
            .sortedWith(compareByDescending<Pair<Int, FriendsCard>> { it.first }.thenByDescending { it.second.personal * it.second.broad + 0.3 * it.second.audience })
            .map { it.second }
        val sortedAuto = autoOut.sortedByDescending { it.personal * it.broad }
        return (sortedExplicit + sortedAuto).take(limit)
    }

    private fun friendsCard(
        artist: String, title: String, cluster: String, tags: List<String>, a: Double, b: Double,
        aud: Affinity.Stats, feats: List<String>, videoId: String = "", cand: Candidate? = null,
    ): FriendsCard {
        val audScore = 0.6 * aud.family("tag", feats) + 0.4 * aud.family("artist", feats)
        val vid = resolver.resolve(artist, title, videoId.ifEmpty { cand?.let { candVideoId(it) } ?: "" }, allowNetworkLookup = false)
            .let { if (it.ok && it.videoId.length == 11) it.videoId else "" }
        val search = YouTubeIds.searchUrl(artist, title)
        val rec = Recommendation(
            artist = artist, title = title, lane = "friends", confidence = a * b, cluster = cluster, tags = tags,
            why = "Your ${if (a >= 1.0) "Love" else "Like"} · broad appeal ${"%.2f".format(b)}",
            ytmUrl = if (vid.isNotEmpty()) YouTubeIds.watchUrl(vid) else search, ytmSearchUrl = search,
            ytmIntent = YouTubeIds.intentUri(artist, title, vid), ytmHandoff = if (vid.isNotEmpty()) "watch" else "search_fallback",
            videoId = vid, matchLabel = "Crowd-pleaser", laneLabel = "friends", broadAppeal = b,
            album = cand?.album ?: "", releaseDate = cand?.releaseDate ?: "",
            artworkUrl = cand?.externalIds?.get("artwork_url") ?: "",
            previewUrl = cand?.previewUrl ?: "", deezerTrackId = cand?.externalIds?.get("deezer_track") ?: "",
        )
        return FriendsCard(rec, a, b, audScore)
    }

    @Synchronized
    fun friendsAudition(limit: Int = 20): List<FriendsCard> {
        val refT = listenerRef("track")
        val refA = listenerRef("artist")
        val refCat = if (refT.isEmpty()) catalogPopRef() else emptyList()
        val aud = Affinity.stats(profileJudgments("audience:group"), AUDIENCE_UTILITY)
        val rated = store.ratings(100_000).map { it.key }.toSet()
        val blocked = store.blockedKeys()
        val skippedArtists = discoveryEvidence().skippedArtists
        return (store.candidates("proven") + store.candidates("fresh"))
            .filter { it.key() !in rated && it.key() !in blocked && Affinity.artistKey(it.artist) !in skippedArtists }
            .map { c ->
                val f = Affinity.features(c)
                val b = broadAppealOf(c.artist, c.title, c.tags, refT, refA, c.popularity, refCat)
                val audF = 0.6 * aud.family("tag", f) + 0.4 * aud.family("artist", f)
                val card = friendsCard(c.artist, c.title, c.cluster, c.tags, 0.0, b, aud, f, cand = c)
                card.copy(rec = card.rec.copy(lane = "audition", laneLabel = "audition", matchLabel = "Audition",
                    why = "Broad appeal ${"%.2f".format(b)} · group fit ${"%.2f".format(audF)}",
                    confidence = 0.6 * b + 0.4 * (audF + 1) / 2), audience = audF)
            }
            .sortedByDescending { it.rec.confidence }
            .take(limit)
    }

    private fun addProfileJudgment(profile: String, rec: Recommendation, rating: String, reaction: String?): Long {
        val key = normalizeKey(rec.artist, rec.title)
        val detail = buildJsonObject {
            put("profile", profile); put("rating", rating); reaction?.let { put("reaction", it) }
            put("features", JsonArray(Affinity.features(rec.artist, rec.tags, rec.cluster, null).map { JsonPrimitive(it) }))
        }
        invalidatePrefetch("friends mode")
        val id = store.addFeedback(key, "profile_judgment", rec.artist, rec.title, detail.toString(), rec.lane, clock())
        pushUndo(UndoEntry("profile", rec, null, id, emptyList(), emptyList(), "", null, session.snapshotVibe()))
        return id
    }

    @Synchronized
    fun groupReact(rec: Recommendation, reaction: String): Long {
        require(reaction in BroadAppeal.REACTION_UTILITY) { "reaction must be liked|didnt_work|mixed" }
        return addProfileJudgment("audience:group", rec, "group_$reaction", reaction)
    }

    @Synchronized
    fun friendsContextRate(rec: Recommendation, rating: String): Long {
        require(rating in Affinity.UTILITY) { "rating must be love|like|meh|dislike|skip" }
        ensureBuiltInBuckets()
        val fid = addProfileJudgment("personal_friends_context", rec, rating, null)
        if (rating in setOf("love", "like", "meh", "dislike")) {
            val key = normalizeKey(rec.artist, rec.title)
            val tagsJson = JsonArray(rec.tags.map { JsonPrimitive(it) }).toString()
            store.addBucketEntry(
                BucketEntryRow(
                    bucketId = FRIENDS_BUCKET_ID, key = key, artist = rec.artist, title = rec.title,
                    rating = rating, tagsJson = tagsJson, videoId = rec.videoId,
                    artworkUrl = rec.artworkUrl, previewUrl = rec.previewUrl,
                    album = rec.album, releaseDate = rec.releaseDate, createdAt = clock(),
                ),
            )
        }
        return fid
    }

    @Synchronized
    fun teachPersonal(rec: Recommendation, rating: String) {
        invalidatePrefetch("friends mode: teach personal")
        rate(rec.artist, rec.title, rating, lane = if (rec.lane == "fresh") "fresh" else "proven", cluster = rec.cluster, shown = rec)
    }

    @Synchronized
    fun profileSizes(): Map<String, Int> = mapOf(
        "personal" to personalJudgments().size,
        "personal_friends_context" to profileJudgments("personal_friends_context").size,
        "audience:group" to profileJudgments("audience:group").size,
    )

    @Synchronized
    fun lessLike(factor: String, lane: String = "", cluster: String = "other") {
        learning.lessLike(factor, lane, cluster)
        store.addFeedback("", "less_like", "", "", factor, lane, clock())
    }

    /** Uses the candidate's actual source signals (saved at serve time or in candidate pool) instead of hardcoded defaults. */
    fun featuresFor(key: String, lane: String): Map<String, Double> {
        val f = LinkedHashMap<String, Double>()
        val realSignals = store.meta("sig:$key")?.let { raw ->
            runCatching {
                val o = Json.parseToJsonElement(raw).jsonObject
                LinkedHashMap<String, Double>().apply {
                    o.forEach { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { if (it > 0.0) put(k, it) } }
                }
            }.getOrNull()
        } ?: store.candidateByKey(key)?.sourceSignals?.filterValues { it > 0.0 }

        if (!realSignals.isNullOrEmpty()) {
            f.putAll(realSignals)
        } else {
            f["artist_overlap"] = 0.5
            if (lane == "fresh") { f["freshness"] = 1.0; f["deezer_fresh"] = 0.5 }
            else { f["deezer"] = 0.5; f["listenbrainz"] = 0.3 }
        }
        store.lastLog(key)?.metricsSnapshot?.takeIf { it.isNotEmpty() }?.let { snap ->
            runCatching {
                Json.parseToJsonElement(snap).jsonObject.forEach { (name, m) ->
                    val norm = ((m as? JsonObject)?.get("norm") as? JsonPrimitive)?.doubleOrNull
                    if (norm != null) f["m_$name"] = norm
                }
            }
        }
        store.metricsFor(key)?.forEach { (name, m) -> m.norm?.let { f["m_$name"] = it } }
        return f
    }

    @Synchronized
    fun dials(): DialState = DialState(
        lane = sessionDials.lane,
        preset = sessionDials.preset,
        availableTagDials = vocab.dialTags(),
        presets = SeedImporter.presets(store).keys.toList(),
        availableGenres = vocab.availableGenreChips(),
        enabledGenres = sessionDials.enabledGenres?.sorted(),
        discoveryBias = discoveryBias,
        radioSeedLabel = radioSeed?.label ?: "",
    )

    @Synchronized
    fun setDials(lane: String, preset: String = "", enabledGenres: List<String>?): DialState {
        var d = DialSet(lane = lane.ifEmpty { "auto" }, preset = preset)
        if (preset.isNotEmpty()) d = runCatching { d.applyPreset(preset, SeedImporter.presets(store)) }.getOrDefault(d)
        d = d.copy(enabledGenres = enabledGenres?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet())
        if (d != sessionDials) invalidatePrefetch("dials / chips / lane")
        sessionDials = d
        return dials()
    }

    @Synchronized
    fun correctVideo(artist: String, title: String, videoIdOrUrl: String): ResolveResult =
        resolver.recordCorrection(artist, title, videoIdOrUrl).also { invalidatePrefetch("video correction") }

    @Synchronized
    fun recalibrate(): Calibration.Calib {
        val pairs = store.ratings(100_000).mapNotNull { r -> r.predictedConfidence?.let { it to r.rating } }
        val c = Calibration.fit(pairs)
        store.saveCalibration(c, clock())
        builtFor = null
        return c
    }

    /** `GET /export` (full ratings export — no silent 500-row truncation). */
    @Synchronized
    fun exportJson(): String = buildJsonObject {
        put("format", "musicfinder-export")
        put("engine", "android-local ${EngineConfig.VERSION}")
        put("exported_at", clock())
        put("ratings", buildJsonArray {
            store.ratings(100_000).forEach { r ->
                add(buildJsonObject {
                    put("artist", r.artist); put("title", r.title); put("key", r.key); put("rating", r.rating)
                    put("lane", r.lane); put("cluster", r.cluster); put("predicted_confidence", r.predictedConfidence)
                    put("created_at", r.createdAt)
                })
            }
        })
        val d = dials()
        put("dials", buildJsonObject {
            put("lane", d.lane); put("preset", d.preset)
            put("enabled_genres", d.enabledGenres?.let { JsonArray(it.map { g -> JsonPrimitive(g) }) } ?: JsonNull)
            put("available_genres", JsonArray(d.availableGenres.map { JsonPrimitive(it) }))
            put("genre_match", "or_include_enabled_casefold_tag_or_cluster")
        })
        put("tags", buildJsonArray {
            store.listTags(limit = 500).forEach { t ->
                add(buildJsonObject {
                    put("tag", t.tag); put("kind", t.kind); put("count", t.count); put("as_dial", if (t.asDial) 1 else 0)
                    put("first_seen", t.firstSeen); put("last_seen", t.lastSeen)
                })
            }
        })
    }.toString()

    @Synchronized
    fun stats(): Map<String, Any?> = mapOf(
        "seed_version" to store.meta("seed_version"),
        "pool" to store.candidateCounts(),
        "pool_ready" to mapOf("proven" to cacheProven.size, "fresh" to cacheFresh.size),
        "ratings" to store.ratings(100_000).size,
        "recommendations_logged" to store.logCount(),
        "weights" to store.weightCount(),
        "calibration" to store.latestCalibration()?.kind,
        "last_filter_stats" to lastFilterStats,
        "fresh_min_confidence" to freshMinConfidence,
        "discovery_bias" to discoveryBias,
        "radio_seed" to (radioSeed?.label ?: ""),
        "video_ids" to videoCoverage(),
        "session_id" to sessionId,
        "model_version" to modelVersion,
        "fresh_days" to (freshExpandDays ?: EngineConfig.FRESH_DAYS),
        "last_exhaustion" to lastExhaustion,
        "lastfm_key_set" to lastfmApiKey.isNotBlank(),
        "refill_last" to store.meta("refill_last"),
        "request_queue" to queue.status(),
        "profiles" to profileSizes(),
    )

    fun videoCoverage(): Map<String, Int> {
        var ok = 0; var neg = 0; var total = 0
        for (lane in listOf("proven", "fresh")) for (c in store.candidates(lane)) {
            total++
            val r = resolver.resolve(c.artist, c.title, candVideoId(c), allowNetworkLookup = false)
            if (r.ok) ok++ else if (resolver.isNegativeCached(c.key())) neg++
        }
        return mapOf("resolved" to ok, "known_no_video" to neg, "total" to total)
    }
}
