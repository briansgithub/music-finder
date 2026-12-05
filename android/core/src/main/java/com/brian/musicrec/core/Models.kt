package com.brian.musicrec.core

/** Recommendation payload from local engine (metadata-first). */
data class Recommendation(
    val artist: String = "",
    val title: String = "",
    val lane: String = "",
    val confidence: Double = 0.0,
    val score: Double = 0.0,
    val why: String = "",
    val ytmUrl: String = "",
    val ytmSearchUrl: String = "",
    val ytmIntent: String = "",
    val ytmHandoff: String = "",
    val videoId: String = "",
    val tags: List<String> = emptyList(),
    val playback: String = "handoff_youtube_music",
    val cluster: String = "",
    /** Where the video ID came from (seeds, cache, odesli, musicbrainz_url, user_correction…). */
    val resolveSource: String = "",
    /** Personal affinity Z, ranking score, and p(like) (= confidence). */
    val affinity: Double = 0.0,
    val selection: Double = 0.0,
    /** Shown instead of a % until ≥ 50 ratings ("Strong match", "Exploration pick", …). */
    val matchLabel: String = "",
    /** "mmr" | "exploration" | "radio" | "" */
    val slot: String = "",
    /** e.g. "fresh (90-day)" when the expanded fresh window served this card. */
    val laneLabel: String = "",
    /** Friends mode: broad appeal B (0..1), or -1 when not computed. */
    val broadAppeal: Double = -1.0,
    /** Display & legal 30s preview metadata (never YouTube audio). */
    val album: String = "",
    val releaseDate: String = "",
    val artworkUrl: String = "",
    val previewUrl: String = "",
    val deezerTrackId: String = "",
    val isKnownArtist: Boolean = false,
    val relatedToArtists: List<String> = emptyList(),
    val criteriaDetails: List<String> = emptyList(),
)

data class DialState(
    val lane: String = "auto",
    val preset: String = "",
    val availableTagDials: List<String> = emptyList(),
    val presets: List<String> = emptyList(),
    val availableGenres: List<String> = emptyList(),
    /**
     * Allow-list of chips currently ON.
     * `null` = all chips on (unconstrained, same as a full set).
     * Empty list = every chip off.
     */
    val enabledGenres: List<String>? = null,
    /** 0.0 = familiar, 0.5 = balanced, 1.0 = deep discovery. */
    val discoveryBias: Double = 0.5,
    /** Non-empty when Seed Radio mode is active (e.g. "LukHash – The Kingdom"). */
    val radioSeedLabel: String = "",
) {
    fun chipOn(genre: String): Boolean =
        enabledGenres == null || genre in enabledGenres
}

/** Engine has no remaining candidate after filters. */
class NoRecommendationException(message: String) : RuntimeException(message)
