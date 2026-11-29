package com.brian.musicrec.core.engine

/**
 * Curated, categorized genre & mood taxonomy for Feed Tuning, parent/synonym matching,
 * on-demand genre refill, and Random musical-space exploration.
 *
 * Keeps [EngineConfig.DEFAULT_CLUSTERS] untouched for Python parity while unlocking 68+
 * browsable genres & moods organized into 9 clean families.
 */
object GenreTaxonomy {
    data class Group(val name: String, val genres: List<String>)

    val GROUPS: List<Group> = listOf(
        Group(
            "Electronic & Dance",
            listOf(
                "electronic", "synthwave", "trance", "house", "techno", "drum and bass",
                "ambient", "ambient techno", "downtempo", "trip-hop", "dubstep", "breakbeat",
                "electro swing", "synthpop", "chiptune", "vaporwave", "glitch hop", "idm", "lo-fi",
            ),
        ),
        Group(
            "Rock & Metal",
            listOf(
                "rock", "indie rock", "alternative", "classic rock", "progressive rock",
                "post-rock", "psychedelic rock", "math rock", "shoegaze", "post-punk", "punk",
                "metal", "melodic metal", "progressive metal", "symphonic metal", "hard rock", "grunge",
            ),
        ),
        Group(
            "Classical & Instrumental",
            listOf(
                "classical", "baroque", "romantic", "neo-classical", "minimalism",
                "piano", "orchestra", "instrumental", "acoustic", "ragtime", "chamber pop",
            ),
        ),
        Group(
            "Jazz, Soul & Funk",
            listOf(
                "jazz", "jazz fusion", "lo-fi jazz", "gypsy jazz", "soul jazz",
                "bossa nova", "funk", "soul", "neo-soul", "r&b", "blues", "disco", "city pop",
            ),
        ),
        Group(
            "Pop & Indie",
            listOf("pop", "indie", "indie pop", "dream pop", "darkwave", "k-pop", "j-pop", "vocal"),
        ),
        Group(
            "Hip-Hop, Reggae & Groove",
            listOf("hip hop", "rap", "instrumental hip-hop", "reggae", "dub", "ska", "afrobeat"),
        ),
        Group(
            "Folk, Country & World",
            listOf(
                "folk", "indie folk", "celtic folk", "nordic folk", "bluegrass",
                "country", "flamenco", "tango", "samba", "klezmer", "world fusion",
            ),
        ),
        Group(
            "Soundtrack & Game",
            listOf("soundtrack", "game", "score", "ost", "anime"),
        ),
        Group(
            "Moods",
            listOf(
                "energetic", "chill", "dark", "melancholic", "upbeat",
                "focus", "party", "calm", "epic", "dreamy",
            ),
        ),
    )

    val ALL_GENRES: List<String> = GROUPS.flatMap { it.genres }.distinct()
    val ALL_GENRES_SET: Set<String> = ALL_GENRES.map { Py.casefold(it) }.toSet()

    /** Parent genre → subgenres that automatically satisfy the parent filter when parent is ON. */
    val PARENT_SUBGENRES: Map<String, Set<String>> = mapOf(
        "electronic" to setOf(
            "synthwave", "trance", "house", "techno", "drum and bass", "ambient", "ambient techno",
            "downtempo", "trip-hop", "dubstep", "breakbeat", "electro swing", "synthpop", "chiptune",
            "vaporwave", "glitch hop", "idm", "lo-fi", "edm", "dance", "synth", "darkwave",
        ),
        "rock" to setOf(
            "indie rock", "alternative", "classic rock", "progressive rock", "post-rock",
            "psychedelic rock", "math rock", "shoegaze", "post-punk", "punk", "hard rock", "grunge", "prog",
        ),
        "metal" to setOf("melodic metal", "progressive metal", "symphonic metal", "heavy metal", "power metal", "prog"),
        "classical" to setOf("baroque", "romantic", "neo-classical", "minimalism", "orchestra", "piano"),
        "jazz" to setOf("jazz fusion", "lo-fi jazz", "gypsy jazz", "soul jazz", "bossa nova", "ragtime"),
        "pop" to setOf("indie pop", "dream pop", "chamber pop", "synthpop", "city pop", "k-pop", "j-pop"),
        "indie" to setOf("indie rock", "indie pop", "indie folk", "dream pop", "shoegaze", "chamber pop"),
        "hip hop" to setOf("rap", "hip-hop", "instrumental hip-hop", "boom bap", "trap"),
        "folk" to setOf("indie folk", "celtic folk", "nordic folk", "bluegrass", "acoustic"),
        "soundtrack" to setOf("score", "ost", "game", "video game", "anime"),
        "game" to setOf("video game", "chiptune", "vgm", "8-bit"),
        "soul" to setOf("neo-soul", "r&b", "soul jazz", "funk"),
        "reggae" to setOf("dub", "ska"),
    )

    /** Bidirectional spelling aliases (e.g. hip hop ↔ hip-hop, lo-fi ↔ lofi). */
    val ALIASES: Map<String, Set<String>> = mapOf(
        "hip hop" to setOf("hip-hop", "hiphop", "rap"),
        "rap" to setOf("hip hop", "hip-hop"),
        "r&b" to setOf("rnb", "rhythm and blues"),
        "lo-fi" to setOf("lofi", "lo fi"),
        "lo-fi jazz" to setOf("lofi jazz"),
        "trip-hop" to setOf("trip hop"),
        "post-rock" to setOf("post rock"),
        "post-punk" to setOf("post punk"),
        "neo-classical" to setOf("neoclassical", "modern classical"),
        "neo-soul" to setOf("neo soul"),
        "drum and bass" to setOf("dnb", "d&b", "drum & bass"),
        "soundtrack" to setOf("ost", "score", "film score"),
        "game" to setOf("video game", "vgm"),
        "synthwave" to setOf("retrowave", "outrun"),
        "progressive rock" to setOf("prog rock", "prog"),
        "progressive metal" to setOf("prog metal"),
        "k-pop" to setOf("kpop"),
        "j-pop" to setOf("jpop"),
    )

    /** Expand an allow-list of enabled genre chips with aliases & parent subgenres (casefolded). */
    fun expandedMatchSet(enabled: Collection<String>): Set<String> {
        val out = HashSet<String>()
        for (raw in enabled) {
            val g = Py.casefold(raw).trim()
            if (g.isEmpty()) continue
            out += g
            ALIASES[g]?.let { out.addAll(it) }
            PARENT_SUBGENRES[g]?.let { subs ->
                out.addAll(subs)
                subs.forEach { s -> ALIASES[s]?.let { out.addAll(it) } }
            }
        }
        return out
    }

    /** True when any tag/cluster in [candidateTags] matches [enabled] (exact, alias, or subgenre of enabled parent). */
    fun matchesTagSet(candidateTags: Set<String>, enabled: Collection<String>): Boolean {
        if (candidateTags.isEmpty()) return false
        val expanded = expandedMatchSet(enabled)
        if (expanded.isEmpty()) return false
        return candidateTags.any { it in expanded }
    }
}
