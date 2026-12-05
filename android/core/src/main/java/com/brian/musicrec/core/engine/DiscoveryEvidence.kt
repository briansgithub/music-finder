package com.brian.musicrec.core.engine

internal const val ARTIST_SKIP_LIMIT = 3
internal const val ARTIST_SKIP_RESET = "artist_skip_reset"

data class DiscoveryEvidence(
    val exploredArtists: Set<String> = emptySet(),
    val skippedArtists: Map<String, String> = emptyMap(),
    val taste: MusicalTaste = MusicalTaste(),
) {
    internal companion object {
        fun fromHistory(
            latestRatings: Collection<RatingRow>,
            savedArtists: Collection<String>,
            resetTimes: Map<String, Double>,
        ): DiscoveryEvidence {
            val explored = savedArtists.mapTo(mutableSetOf(), Affinity::artistKey)
            val skipped = mutableMapOf<String, String>()
            for ((artist, ratings) in latestRatings.groupBy { Affinity.artistKey(it.artist) }) {
                val skips = ratings.filter { it.rating == "skip" }
                if (skips.size >= ARTIST_SKIP_LIMIT || ratings.any { it.rating != "skip" }) explored += artist
                val lastReset = resetTimes[artist] ?: Double.NEGATIVE_INFINITY
                if (skips.count { it.createdAt > lastReset } >= ARTIST_SKIP_LIMIT) {
                    skipped[artist] = skips.first().artist
                }
            }
            return DiscoveryEvidence(explored, skipped)
        }
    }
}

data class MusicalTaste(
    val moods: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
) {
    private val matchingGenres = GenreTaxonomy.expandedMatchSet(genres)

    internal fun compare(tags: Set<String>): MusicalFitEvidence {
        val trackMoods = tags.intersect(MOOD_TAGS)
        val trackGenres = tags.intersect(GENRE_TAGS)
        val moodCompared = moods.isNotEmpty() && trackMoods.isNotEmpty()
        val genreCompared = genres.isNotEmpty() && trackGenres.isNotEmpty()
        return MusicalFitEvidence(
            moodCompared, genreCompared,
            trackMoods.firstOrNull { it in moods },
            trackGenres.firstOrNull { it in matchingGenres },
        )
    }

    internal companion object {
        private val MOOD_TAGS = GenreTaxonomy.GROUPS.single { it.name == "Moods" }.genres.toSet()
        private val GENRE_TAGS = GenreTaxonomy.expandedMatchSet(GenreTaxonomy.ALL_GENRES_SET - MOOD_TAGS)

        fun fromLikedTags(tracks: List<List<String>>): MusicalTaste {
            val counts = tracks.flatMap { tags -> tags.map { Py.casefold(it).trim() }.distinct() }.groupingBy { it }.eachCount()
            fun top(tags: Set<String>, limit: Int) =
                counts.entries.filter { it.key in tags }.sortedByDescending { it.value }.take(limit).map { it.key }.toSet()
            return MusicalTaste(top(MOOD_TAGS, 5), top(GENRE_TAGS, 8))
        }
    }
}

internal data class MusicalFitEvidence(
    val moodCompared: Boolean,
    val genreCompared: Boolean,
    val matchingMood: String?,
    val matchingGenre: String?,
) {
    private val comparable = moodCompared && genreCompared
    private val oneMatch = (matchingMood != null) != (matchingGenre != null)
    private val similarity = (if (matchingMood != null) 0.60 else 0.0) + (if (matchingGenre != null) 0.40 else 0.0)

    fun matches(fit: MusicalFit): Boolean = when (fit) {
        MusicalFit.ANY -> true
        MusicalFit.CLOSE -> similarity >= 0.60 || (!comparable && similarity > 0.0)
        MusicalFit.BRIDGE -> comparable && oneMatch
        MusicalFit.DIFFERENT -> comparable && similarity == 0.0
    }

    fun affinity(fit: MusicalFit): Double = when (fit) {
        MusicalFit.CLOSE -> similarity
        MusicalFit.BRIDGE -> if (!matches(fit)) 0.0 else if (matchingMood != null) 1.0 else 0.85
        MusicalFit.DIFFERENT -> if (matches(fit)) 1.0 else 0.0
        MusicalFit.ANY -> 0.0
    }

    fun explanation(): String = when {
        matchingMood != null && matchingGenre != null -> "Familiar mood ($matchingMood) and genre ($matchingGenre)"
        matchingMood != null && genreCompared -> "Familiar mood ($matchingMood) in a different genre"
        matchingMood != null -> "Familiar mood ($matchingMood)"
        matchingGenre != null && moodCompared -> "Familiar genre ($matchingGenre) with a different mood"
        matchingGenre != null -> "Familiar genre ($matchingGenre)"
        comparable -> "Mood and genre differ from your saved taste"
        else -> "Not enough mood and genre information to compare"
    }
}
