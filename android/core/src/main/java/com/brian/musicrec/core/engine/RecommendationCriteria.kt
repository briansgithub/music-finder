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
) {
    val hasRules: Boolean get() = genres != null || releaseWindow != ReleaseWindow.ANY

    val requiredGenres: Set<String>?
        get() = genres?.takeIf { genreStrength == CriterionStrength.MUST_MATCH }

    fun evaluator(today: LocalDate) = CriteriaEvaluator(this, today)

    internal fun toJson() = buildJsonObject {
        put("version", 1)
        genres?.let { put("genres", JsonArray(it.sorted().map(::JsonPrimitive))) }
        put("genre_strength", genreStrength.name)
        put("release_window", releaseWindow.name)
        put("release_strength", releaseStrength.name)
        put("proven_only", provenOnly)
    }.toString()

    companion object {
        internal fun fromJson(raw: String?): RecommendationCriteria? = raw?.let {
            runCatching {
                val obj = Json.parseToJsonElement(it).jsonObject
                require(JsonCodec.dbl(obj, "version") == 1.0)
                RecommendationCriteria(
                    genres = (obj["genres"] as? JsonArray)?.map { item -> (item as JsonPrimitive).content }?.toSet(),
                    genreStrength = CriterionStrength.valueOf(JsonCodec.str(obj, "genre_strength")),
                    releaseWindow = ReleaseWindow.valueOf(JsonCodec.str(obj, "release_window")),
                    releaseStrength = CriterionStrength.valueOf(JsonCodec.str(obj, "release_strength")),
                    provenOnly = JsonCodec.str(obj, "proven_only").toBoolean(),
                )
            }.getOrNull()
        }

        fun fromLegacy(genres: Set<String>?, lane: String, expand90: Boolean) = RecommendationCriteria(
            genres = genres,
            releaseWindow = when {
                lane != "fresh" -> ReleaseWindow.ANY
                expand90 -> ReleaseWindow.DAYS_90
                else -> ReleaseWindow.DAYS_30
            },
            provenOnly = lane == "proven",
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
) {
    private val genreMatches = criteria.genres?.associateWith { GenreTaxonomy.expandedMatchSet(listOf(it)) }
    private val cutoff = criteria.releaseWindow.days?.let(today::minusDays)

    fun evaluate(track: Candidate): CriteriaResult {
        // Previous wildcard imports saved the search term as a genre tag. Those candidates
        // have no reliable way to distinguish the query from the source metadata.
        val legacyWildcard = "wildcard" in track.sourceSignals && track.externalIds["wildcard_metadata"] == null
        val tags = if (genreMatches == null || legacyWildcard) emptySet()
            else (track.tags + track.cluster).map { Py.casefold(it).trim() }.toSet()
        val genre = genreMatches?.values?.asSequence()?.mapNotNull { accepted ->
            tags.firstOrNull { it in accepted }
        }?.firstOrNull()
        val date = if (cutoff != null) releaseDate(track) else null
        val recent = date != null && cutoff != null && !date.isBefore(cutoff)
        val genrePass = genreMatches == null || genre != null || criteria.genreStrength != CriterionStrength.MUST_MATCH
        val datePass = cutoff == null || recent || criteria.releaseStrength != CriterionStrength.MUST_MATCH
        val bonus = (if (genre != null) criteria.genreStrength.bonus else 0.0) +
            (if (recent) criteria.releaseStrength.bonus else 0.0)
        return CriteriaResult(genrePass && datePass, bonus, genre, date)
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
