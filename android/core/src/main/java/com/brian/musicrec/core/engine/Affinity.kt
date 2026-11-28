package com.brian.musicrec.core.engine

import kotlin.math.ln
import kotlin.math.tanh

/**
 * Personal affinity v2 (port-parity with `engine/affinity.py`). No AI/LLM.
 *
 *  - One active judgment per recording (latest love/like/meh/dislike/skip);
 *    utilities love 1, like 0.5, meh −0.25, dislike −1, skip none.
 *  - Faster shrinkage stats: κ tag 4, artist 2.5, label 10; channel features off.
 *  - Seed profile = sanitized non-holdout seed artists + positive active ratings
 *    (love +1.5, like +0.75), capped at 1.0 (SEED_CAP = 3.0).
 *  - Seed similarity = weighted Jaccard (candidate support) between candidate
 *    artist vector (self 1.0, related 0.85) and seed profile; IDF capped at 3.
 *  - Collaborative score = track-level CF (Last.fm track.getSimilar), ListenBrainz
 *    session CF, and multi-source agreement.
 *  - Adaptive weights shift smoothly from static seed prior toward learned tags,
 *    artists, and collaborative signals as ratings grow.
 *  - Direct Dislike artist penalty, optional discovery bias, session vibe momentum,
 *    and Seed Radio boost apply directly to selection.
 */
object Affinity {
    const val MODEL_VERSION = "affinity-2"
    val UTILITY: Map<String, Double?> = mapOf("love" to 1.0, "like" to 0.5, "meh" to -0.25, "dislike" to -1.0, "skip" to null)
    val KAPPA = mapOf("tag" to 4.0, "artist" to 2.5, "label" to 10.0)
    const val SEED_CAP = 3.0
    const val IDF_CAP = 3.0
    const val RELATED_WEIGHT = 0.85
    const val LEGACY_WEIGHT = 0.1
    const val DISLIKE_DIRECT_SCALE = 0.5
    const val MATCH_LABEL_MIN_RATINGS = 50

    val DISCOVERY_SOURCES = setOf(
        "deezer", "deezer_fresh", "listenbrainz", "lastfm", "lastfm_track_sim",
        "musicbrainz", "musicbrainz_fresh", "bandcamp", "soundcloud", "youtube_newpipe",
    )

    fun artistKey(a: String) = Learning.artistKey(a)
    private fun tagKey(t: String) = Py.collapseWs(Py.casefold(t).trim())

    /** Ordered feature keys of a candidate: artist, tags (+cluster), label. Channel: off. */
    fun features(artist: String, tags: List<String>, cluster: String, label: String?): List<String> {
        val out = ArrayList<String>()
        val a = artistKey(artist)
        if (a.isNotEmpty()) out += "artist:$a"
        val tagList = ArrayList(tags)
        if (cluster.isNotEmpty() && cluster != "other") tagList += cluster
        for (t in tagList) {
            val k = tagKey(t)
            if (k.isEmpty()) continue
            val f = "tag:$k"
            if (f !in out) out += f
        }
        val l = tagKey(label ?: "")
        if (l.isNotEmpty()) out += "label:$l"
        return out
    }

    fun features(c: Candidate): List<String> = features(c.artist, c.tags, c.cluster, c.externalIds["label"])

    fun typeOf(f: String) = f.substringBefore(':')

    class Stats(val n: Map<String, Double>, val s: Map<String, Double>, val judged: Int) {
        fun knownness(feats: List<String>): Double = feats.sumOf { n[it] ?: 0.0 }
        fun family(type: String, feats: List<String>, kappaOverride: Double? = null): Double {
            val k = kappaOverride ?: KAPPA[type] ?: return 0.0
            var num = 0.0
            var den = 0.0
            for (f in feats) {
                if (typeOf(f) != type) continue
                val nf = n[f] ?: 0.0
                if (nf == 0.0) continue
                val w = nf / (nf + k)
                val m = (s[f] ?: 0.0) / (nf + k)
                num += w * m
                den += w
            }
            return if (den > 0) num / den else 0.0
        }
    }

    data class Judgment(val key: String, val rating: String, val features: List<String>)

    /** Active judgment per key = the latest row (input must be oldest → newest). */
    fun activeJudgments(rowsOldestFirst: List<Judgment>, utility: Map<String, Double?> = UTILITY): List<Judgment> {
        val latest = LinkedHashMap<String, Judgment>()
        for (j in rowsOldestFirst) {
            if (j.rating !in utility) continue
            latest.remove(j.key)
            latest[j.key] = j
        }
        return latest.values.toList()
    }

    fun stats(active: List<Judgment>, utility: Map<String, Double?> = UTILITY): Stats {
        val n = HashMap<String, Double>()
        val s = HashMap<String, Double>()
        var judged = 0
        for (j in active) {
            val u = utility[j.rating] ?: continue
            judged++
            for (f in j.features) {
                if (typeOf(f) == "channel") continue
                n[f] = (n[f] ?: 0.0) + 1.0
                s[f] = (s[f] ?: 0.0) + u
            }
        }
        return Stats(n, s, judged)
    }

    // ---- seed similarity & collaborative score ----
    fun sanitizedSeedCounts(seedArtistCounts: Map<String, Int>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((a, c) in seedArtistCounts) {
            if (!Sanitize.isPlausibleArtist(a)) continue
            out[a] = (out[a] ?: 0) + c
        }
        return out
    }

    fun seedProfile(
        seedArtistCounts: Map<String, Int>,
        active: List<Judgment> = emptyList(),
    ): Map<String, Double> {
        val counts = HashMap<String, Double>()
        for ((a, c) in sanitizedSeedCounts(seedArtistCounts)) {
            val k = artistKey(a)
            if (k.isEmpty()) continue
            counts["artist:$k"] = (counts["artist:$k"] ?: 0.0) + c.toDouble()
        }
        for (j in active) {
            val bonus = when (j.rating) {
                "love" -> 1.5
                "like" -> 0.75
                else -> 0.0
            }
            if (bonus <= 0.0) continue
            val af = j.features.firstOrNull { typeOf(it) == "artist" } ?: continue
            counts[af] = (counts[af] ?: 0.0) + bonus
        }
        return counts.mapValues { minOf(1.0, it.value / SEED_CAP) }
    }

    fun knownArtistsFromSeeds(seedArtistCounts: Map<String, Int>): Set<String> {
        val out = HashSet<String>()
        for (a in sanitizedSeedCounts(seedArtistCounts).keys) {
            val k = artistKey(a)
            if (k.isNotEmpty()) out += k
        }
        return out
    }

    fun seedVector(c: Candidate): LinkedHashMap<String, Double> {
        val v = LinkedHashMap<String, Double>()
        val a = artistKey(c.artist)
        if (a.isNotEmpty()) v["artist:$a"] = 1.0
        for (r in c.relatedToArtists) {
            if (!Sanitize.isPlausibleArtist(r)) continue
            val k = artistKey(r)
            if (k.isEmpty()) continue
            v["artist:$k"] = maxOf(v["artist:$k"] ?: 0.0, RELATED_WEIGHT)
        }
        return v
    }

    /** df over the candidate vectors of the current pool → capped IDF. */
    fun idf(pool: List<Candidate>): Map<String, Double> {
        val df = HashMap<String, Int>()
        for (c in pool) for (f in seedVector(c).keys) df[f] = (df[f] ?: 0) + 1
        val nc = pool.size.toDouble()
        return df.mapValues { (_, d) -> minOf(IDF_CAP, ln((1.0 + nc) / (1.0 + d)) + 1.0) }
    }

    fun seedSimilarity(c: Candidate, profile: Map<String, Double>, idf: Map<String, Double>): Double {
        var num = 0.0
        var den = 0.0
        for ((f, cv) in seedVector(c)) {
            val w = idf[f] ?: IDF_CAP
            val pv = profile[f] ?: 0.0
            num += minOf(cv, pv) * w
            den += maxOf(cv, pv) * w
        }
        return if (den > 0) num / den else 0.0
    }

    fun collabScore(c: Candidate): Double {
        val sig = c.sourceSignals
        val trackSim = (sig["lastfm_track_sim"] ?: 0.0).coerceIn(0.0, 1.0)
        val lbSim = (sig["listenbrainz"] ?: 0.0).coerceIn(0.0, 1.0)
        val lfmSim = (sig["lastfm"] ?: 0.0).coerceIn(0.0, 1.0)
        val nDisc = sig.count { (k, v) -> k in DISCOVERY_SOURCES && v > 0.0 }
        val multi = minOf(1.0, maxOf(0, nDisc - 1) * 0.35)
        return minOf(1.0, 0.50 * trackSim + 0.30 * maxOf(lbSim, lfmSim * 0.8) + 0.20 * multi)
    }

    class Model(
        val stats: Stats,
        val profile: Map<String, Double>,
        val idf: Map<String, Double>,
        val ratingsCount: Int,
        val knownArtists: Set<String> = emptySet(),
        val artistDislikes: Map<String, Double> = emptyMap(),
        val discoveryBias: Double = 0.5,
        val bucketMode: Boolean = false,
        val tagKappa: Double? = null,
        val artistKappa: Double? = null,
    )

    data class Parts(
        val seed: Double,
        val tags: Double,
        val artist: Double,
        val label: Double,
        val collab: Double,
        val z: Double,
    )

    data class Weights(val seed: Double, val tags: Double, val artist: Double, val collab: Double, val label: Double)

    fun weightsFor(ratingsCount: Int): Weights {
        val rw = if (ratingsCount > 0) ratingsCount.toDouble() / (ratingsCount + 25.0) else 0.0
        return Weights(
            seed = 0.45 * (1.0 - 0.45 * rw),
            tags = 0.22 + 0.16 * rw,
            artist = 0.15 + 0.06 * rw,
            collab = 0.14,
            label = 0.04,
        )
    }

    fun parts(m: Model, c: Candidate): Parts {
        val f = features(c)
        val seed = seedSimilarity(c, m.profile, m.idf)
        val tg = m.stats.family("tag", f, m.tagKappa)
        val ar = m.stats.family("artist", f, m.artistKappa)
        val lb = m.stats.family("label", f)
        val rawCol = collabScore(c)
        if (m.bucketMode) {
            // In playlist mode, only credit collaborative signals if the candidate actually aligns
            // with this playlist's artists or tags; never let unrelated global CF signals override playlist taste.
            val col = if (seed > 0.0 || tg > 0.0 || ar > 0.0) rawCol else 0.0
            val z = 0.40 * seed + 0.34 * tg + 0.18 * ar + 0.06 * col + 0.02 * lb
            return Parts(seed, tg, ar, lb, col, z)
        }
        val w = weightsFor(m.ratingsCount)
        val z = w.seed * seed + w.tags * tg + w.artist * ar + w.collab * rawCol + w.label * lb
        return Parts(seed, tg, ar, lb, rawCol, z)
    }

    /** Sets c.affinity and c.selection (call after the legacy scorer filled c.score). */
    fun apply(
        m: Model,
        c: Candidate,
        sessionVibe: Double = 0.0,
        radioBoost: Double = 0.0,
    ): Parts {
        val p = parts(m, c)
        val ak = artistKey(c.artist)
        val novel = ak !in m.knownArtists
        val discDelta = (m.discoveryBias - 0.5) * (if (novel) 0.24 else -0.24)
        val aw = m.artistDislikes["artist:$ak"] ?: 0.0
        val dislikePen = if (aw < 0.0) DISLIKE_DIRECT_SCALE * aw else 0.0
        val legacyTerm = if (m.bucketMode) 0.0 else LEGACY_WEIGHT * tanh(c.score / 4.0)
        c.affinity = p.z
        c.selection = p.z + legacyTerm + discDelta + dislikePen + sessionVibe + radioBoost
        return p
    }

    /** Apply to a scored lane pool and sort by (selection, p_like) desc — stable, like Python. */
    fun rank(
        m: Model,
        pool: List<Candidate>,
        vibeFn: ((Candidate) -> Double)? = null,
        radioFn: ((Candidate) -> Double)? = null,
    ): List<Candidate> {
        for (c in pool) {
            apply(m, c, sessionVibe = vibeFn?.invoke(c) ?: 0.0, radioBoost = radioFn?.invoke(c) ?: 0.0)
        }
        return pool.sortedWith(compareByDescending<Candidate> { it.selection }.thenByDescending { it.confidence })
    }

    /** Card label instead of a % until there are enough ratings to trust p_like. */
    fun matchLabel(z: Double, ratingsCount: Int, pLike: Double, exploration: Boolean): String = when {
        exploration -> "Exploration pick"
        ratingsCount >= MATCH_LABEL_MIN_RATINGS -> "p(like) ${Math.round(pLike * 100)}%"
        z >= 0.30 -> "Strong match"
        z >= 0.15 -> "Good match"
        z >= 0.05 -> "Possible match"
        else -> "Stretch"
    }
}
