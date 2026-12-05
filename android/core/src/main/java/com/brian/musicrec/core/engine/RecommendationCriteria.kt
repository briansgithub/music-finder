package com.brian.musicrec.core.engine

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

enum class CriterionStrength(val label: String, val bonus: Double) {
    PREFER("Prefer", 0.10),
    STRONGLY_PREFER("Strongly prefer", 0.20),
    MUST_MATCH("Must match", 0.0),
}

enum class ArtistFamiliarity(val label: String) {
    ANY("Any artist"),
    EXPLORED("Artists I’ve explored"),
    NEW("Artists I haven’t explored"),
}

enum class MusicalFit(val label: String) {
    ANY("Any sound"),
    CLOSE("Close to my taste"),
    BRIDGE("Keep something familiar"),
    DIFFERENT("Explore different sounds"),
}

enum class ReleaseWindow(val label: String, val days: Long?) {
    ANY("Any time", null),
    DAYS_30("Past 30 days", 30),
    DAYS_90("Past 90 days", 90),
    YEAR("Past year", 365);

    fun widerWindows(): List<ReleaseWindow> = when (this) {
        DAYS_30 -> listOf(DAYS_90, YEAR)
        DAYS_90 -> listOf(YEAR)
        else -> emptyList()
    }
}

data class RecommendationCriteria(
    val genres: Set<String>? = null,
    val genreStrength: CriterionStrength = CriterionStrength.MUST_MATCH,
    val releaseWindow: ReleaseWindow = ReleaseWindow.ANY,
    val releaseStrength: CriterionStrength = CriterionStrength.MUST_MATCH,
    val provenOnly: Boolean = false,
    val artistFamiliarity: ArtistFamiliarity = ArtistFamiliarity.ANY,
    val artistStrength: CriterionStrength = CriterionStrength.PREFER,
    val musicalFit: MusicalFit = MusicalFit.ANY,
    val fitStrength: CriterionStrength = CriterionStrength.PREFER,
) {
    val hasRules: Boolean get() = genres != null || releaseWindow != ReleaseWindow.ANY ||
        artistFamiliarity != ArtistFamiliarity.ANY || musicalFit != MusicalFit.ANY

    val requiredGenres: Set<String>?
        get() = genres?.takeIf { genreStrength == CriterionStrength.MUST_MATCH }

    fun evaluator(today: LocalDate, evidence: DiscoveryEvidence = DiscoveryEvidence()) = CriteriaEvaluator(this, today, evidence)

    internal fun toJson() = buildJsonObject {
        put("version", 2)
        genres?.let { put("genres", JsonArray(it.sorted().map(::JsonPrimitive))) }
        put("genre_strength", genreStrength.name)
        put("release_window", releaseWindow.name)
        put("release_strength", releaseStrength.name)
        put("proven_only", provenOnly)
        put("artist_familiarity", artistFamiliarity.name)
        put("artist_strength", artistStrength.name)
        put("musical_fit", musicalFit.name)
        put("fit_strength", fitStrength.name)
    }.toString()

    companion object {
        internal fun fromJson(raw: String?, legacy: RecommendationCriteria = RecommendationCriteria()): RecommendationCriteria? = raw?.let {
            runCatching {
                val obj = Json.parseToJsonElement(it).jsonObject
                val version = JsonCodec.dbl(obj, "version")
                require(version == 1.0 || version == 2.0)
                RecommendationCriteria(
                    genres = (obj["genres"] as? JsonArray)?.map { item -> (item as JsonPrimitive).content }?.toSet(),
                    genreStrength = CriterionStrength.valueOf(JsonCodec.str(obj, "genre_strength")),
                    releaseWindow = ReleaseWindow.valueOf(JsonCodec.str(obj, "release_window")),
                    releaseStrength = CriterionStrength.valueOf(JsonCodec.str(obj, "release_strength")),
                    provenOnly = JsonCodec.str(obj, "proven_only").toBoolean(),
                    artistFamiliarity = if (version == 1.0) legacy.artistFamiliarity else ArtistFamiliarity.valueOf(JsonCodec.str(obj, "artist_familiarity")),
                    artistStrength = if (version == 1.0) legacy.artistStrength else CriterionStrength.valueOf(JsonCodec.str(obj, "artist_strength")),
                    musicalFit = if (version == 1.0) MusicalFit.ANY else MusicalFit.valueOf(JsonCodec.str(obj, "musical_fit")),
                    fitStrength = if (version == 1.0) CriterionStrength.PREFER else CriterionStrength.valueOf(JsonCodec.str(obj, "fit_strength")),
                )
            }.getOrNull()
        }

        fun fromLegacy(genres: Set<String>?, lane: String, expand90: Boolean, discoveryBias: Float = 0.5f) = RecommendationCriteria(
            genres = genres,
            releaseWindow = when {
                lane != "fresh" -> ReleaseWindow.ANY
                expand90 -> ReleaseWindow.DAYS_90
                else -> ReleaseWindow.DAYS_30
            },
            provenOnly = lane == "proven",
            artistFamiliarity = when {
                discoveryBias > 0.5f -> ArtistFamiliarity.NEW
                discoveryBias < 0.5f -> ArtistFamiliarity.EXPLORED
                else -> ArtistFamiliarity.ANY
            },
            artistStrength = if (kotlin.math.abs(discoveryBias - 0.5f) >= 0.2f) {
                CriterionStrength.STRONGLY_PREFER
            } else CriterionStrength.PREFER,
        )
    }
}

data class CriteriaResult(
    val eligible: Boolean,
    val bonus: Double,
    val matchedGenre: String?,
    val releaseDate: LocalDate?,
)

class CriteriaEvaluator internal constructor(
    private val criteria: RecommendationCriteria,
    private val today: LocalDate,
    private val evidence: DiscoveryEvidence,
) {
    private val genreMatches = criteria.genres?.associateWith { GenreTaxonomy.expandedMatchSet(listOf(it)) }
    private val cutoff = criteria.releaseWindow.days?.let(today::minusDays)

    fun isExplored(artist: String): Boolean = Affinity.artistKey(artist) in evidence.exploredArtists

    fun artistEligible(artist: String): Boolean = Affinity.artistKey(artist) !in evidence.skippedArtists &&
        (criteria.artistStrength != CriterionStrength.MUST_MATCH || artistMatches(artist))

    private fun artistMatches(artist: String): Boolean = when (criteria.artistFamiliarity) {
        ArtistFamiliarity.ANY -> true
        ArtistFamiliarity.EXPLORED -> isExplored(artist)
        ArtistFamiliarity.NEW -> !isExplored(artist)
    }

    private fun fitEvidence(track: Candidate, legacyWildcard: Boolean): MusicalFitEvidence? =
        if (criteria.musicalFit == MusicalFit.ANY) null
        else evidence.taste.compare(if (legacyWildcard) emptySet() else normalizedTags(track.tags + track.cluster))

    private fun normalizedTags(tags: List<String>): Set<String> =
        tags.mapTo(mutableSetOf()) { Py.casefold(it).trim() }

    private fun isLegacyWildcard(track: Candidate): Boolean =
        "wildcard" in track.sourceSignals && track.externalIds["wildcard_metadata"] == null

    fun evaluate(track: Candidate): CriteriaResult {
        // Previous wildcard imports saved the search term as a genre tag. Those candidates
        // have no reliable way to distinguish the query from the source metadata.
        val legacyWildcard = isLegacyWildcard(track)
        val tags = if (genreMatches == null || legacyWildcard) emptySet() else normalizedTags(track.tags + track.cluster)
        val genre = genreMatches?.values?.asSequence()?.mapNotNull { accepted ->
            tags.firstOrNull { it in accepted }
        }?.firstOrNull()
        val date = if (cutoff != null) releaseDate(track) else null
        val recent = date != null && cutoff != null && !date.isBefore(cutoff)
        val genrePass = genreMatches == null || genre != null || criteria.genreStrength != CriterionStrength.MUST_MATCH
        val datePass = cutoff == null || recent || criteria.releaseStrength != CriterionStrength.MUST_MATCH
        val fit = fitEvidence(track, legacyWildcard)
        val fitPass = criteria.fitStrength != CriterionStrength.MUST_MATCH || fit?.matches(criteria.musicalFit) != false
        val artistBonus = if (criteria.artistFamiliarity != ArtistFamiliarity.ANY && artistMatches(track.artist)) {
            criteria.artistStrength.bonus
        } else 0.0
        val bonus = (if (genre != null) criteria.genreStrength.bonus else 0.0) +
            (if (recent) criteria.releaseStrength.bonus else 0.0) + artistBonus +
            (fit?.affinity(criteria.musicalFit) ?: 0.0) * criteria.fitStrength.bonus
        return CriteriaResult(genrePass && datePass && artistEligible(track.artist) && fitPass, bonus, genre, date)
    }

    fun styleWeight(style: String): Double =
        if (genreMatches?.values?.any { style in it } == true) 1.0 + criteria.genreStrength.bonus * 5.0 else 1.0

    private fun releaseDate(track: Candidate): LocalDate? {
        val original = track.externalIds["original_date"].orEmpty()
        val date = when {
            original.isNotBlank() -> Reissues.parseYmd(original)
            Reissues.titleLooksLikeReissue(track.title, track.album) -> null
            else -> Reissues.parseYmd(track.releaseDate)
        }
        return date?.takeUnless { it.isAfter(today) }
    }

    fun explanation(track: Candidate): List<String> {
        val result = evaluate(track)
        return buildList {
            if (criteria.artistFamiliarity != ArtistFamiliarity.ANY) {
                add(if (isExplored(track.artist)) "Artist you’ve explored" else "Artist you haven’t explored")
            }
            fitEvidence(track, isLegacyWildcard(track))?.let { add(it.explanation()) }
            if (criteria.genres != null) {
                val match = result.matchedGenre?.replaceFirstChar { it.uppercase() }
                add(if (match == null) "Outside your preferred genres" else "$match · ${criteria.genreStrength.label.lowercase()}")
            }
            if (cutoff != null) {
                val date = result.releaseDate
                add(when {
                    date == null -> "Release date unavailable"
                    date.isBefore(cutoff) -> "Released $date · outside your preferred window"
                    else -> "Released $date · ${criteria.releaseStrength.label.lowercase()}"
                })
            }
        }
    }
}

data class CriteriaPreviewTrack(val artist: String, val title: String, val details: List<String>)
data class CriteriaPreview(val tracks: List<CriteriaPreviewTrack>, val count: Int)
