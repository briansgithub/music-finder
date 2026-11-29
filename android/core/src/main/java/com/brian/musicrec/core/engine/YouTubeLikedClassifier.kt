package com.brian.musicrec.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Classifies YouTube Liked Videos into genuine songs vs non-song videos
 * (even when uploaded under YouTube Category 10 "Music") and parses clean
 * (artist, title) pairs for import as Loved tracks.
 *
 * Ports and strengthens `recommender/musicrec/seeds/ll_classify.py`,
 * `config/artist_skip_list.json`, and `config/non_music_channels.json`.
 */
object YouTubeLikedClassifier {
    const val MIN_SONG_DURATION_SEC = 45
    const val MAX_SONG_DURATION_SEC = 600   // 10 min default ceiling
    const val MAX_LONG_SONG_SEC = 900       // 15 min ceiling for classical/prog/symphonic

    data class LikedVideo(
        val videoId: String,
        val title: String,
        val channelTitle: String,
        val categoryId: String = "",        // "10" = Music in YouTube Data API v3
        val categoryName: String = "",      // optional text category (e.g. from Takeout/LL json)
        val durationSec: Int? = null,
        val tags: List<String> = emptyList(),
        val topicCategories: List<String> = emptyList(),
        val thumbnailUrl: String = "",
    )

    data class ClassifiedVideo(
        val video: LikedVideo,
        val accepted: Boolean,
        val reason: String,
        val parsedArtist: String,
        val parsedTitle: String,
    )

    val DEFAULT_SKIP_ARTISTS: Set<String> = setOf(
        "harry mack",
    )

    /** Curated non-music channels (ported from `recommender/config/non_music_channels.json`). */
    val NON_MUSIC_CHANNELS: Set<String> = setOf(
        "3blue1brown", "5-minute crafts", "a&e", "adam savage's tested", "adam savage’s tested",
        "ahoy", "alex o'connor", "asapscience", "autoapps", "bbc earth", "bbc news", "big think",
        "cgp grey", "cnn", "change their stories", "chase hughes", "cinemasins", "coldfusion",
        "collegehumor", "computerphile", "contrapoints", "craig ferguson", "crashcourse",
        "daily stoic", "dantdm", "dave's garage", "digi-key electronics", "digikey", "donut media",
        "dream", "dropout", "electroboom", "film theory", "food theory", "game grumps shorts",
        "game theory", "gamegrumps", "geography now", "good mythical more", "good mythical morning",
        "gunther222", "gus johnson", "half as interesting", "hbomberguy", "history",
        "howstuffworks", "howtobasic", "ign", "institute of human anatomy", "internet historian",
        "it's okay to be smart", "jacksepticeye", "jimmy kimmel live", "johnny harris",
        "joão dias (joaomgcd)", "keeper1st", "kurzgesagt", "kurzgesagt – in a nutshell",
        "little bit better", "last week tonight with john oliver",
        "late late show w/ craig ferguson archive", "lemmino", "linus tech tips", "matlab",
        "mark manson", "mark rober", "markiplier", "mathologer", "matthias random stuff",
        "minuteearth", "more alex o'connor", "mrbeast", "mustard", "national geographic",
        "nilered", "numberphile", "numberphile2", "outside xbox", "outside xtra", "oversimplified",
        "pbs eons", "pbs space time", "pewdiepie", "philosophy tube", "physics girl", "polygon",
        "practical engineering", "real engineering", "reallifelore", "sabin civil engineering",
        "saturday night live", "school of life", "scishow", "scishow psych", "scishow space",
        "sixty symbols", "smartereveryday", "smosh", "smosh pit", "solved podcast clips",
        "stand-up maths", "steve mould", "summoning salt", "ted", "ted-ed", "tedx talks",
        "team coco", "tech ingredients", "technoblade", "technology connections", "the ellen show",
        "the grumps", "the late show with stephen colbert", "the onion", "the slow mo guys",
        "the tonight show starring jimmy fallon", "the try guys", "tom scott", "two minute papers",
        "veritasium", "veritasium2", "vice", "vox", "vsauce", "vsauce2", "vsauce3",
        "wendover productions", "wisecrack", "engineerguy", "meyavuz", "minutephysics",
        "rejectedjokes", "vlogbrothers",
    )

    /**
     * Channels that frequently upload music-theory essays, gear reviews, lessons,
     * album reviews, or reaction videos under YouTube categoryId "10" (Music) — NOT songs.
     */
    val MUSIC_TALK_OR_ESSAY_CHANNELS: Set<String> = setOf(
        "adam neely", "rick beato", "david bennett piano", "david bennett music theory",
        "12tone", "sideways", "charles cornell", "twosetviolin", "two set violin",
        "ling ling 40 hours", "theneedledrop", "fantano", "anthony fantano",
        "polyphonic", "middle 8", "mic the snare", "paul davids", "marty music",
        "justinguitar", "patrick cc", "brad taste in music", "cdtvproductions",
        "nahre sol", "charismatic voice", "the charismatic voice", "wings of pegasus",
        "professor of rock", "todd in the shadows", "alfo media", "arttv",
        "ben eller", "ola englund", "jhs pedals", "andertons music co", "reverb",
        "sweetwater", "piano with jonny", "pianote", "drumeo", "guitareo",
        "harry mack", "harry mack clips", "harry mack highlights",
    )

    // Non-music YouTube category IDs (YouTube Data API v3 standard IDs)
    // 10 = Music; 1 = Film & Animation, 2 = Autos, 15 = Pets, 17 = Sports, 19 = Travel,
    // 20 = Gaming, 22 = People & Blogs, 23 = Comedy, 24 = Entertainment, 25 = News,
    // 26 = Howto & Style, 27 = Education, 28 = Science & Tech, 29 = Nonprofits
    private val NON_MUSIC_CATEGORY_IDS = setOf("2", "15", "17", "19", "20", "22", "23", "25", "26", "27", "28", "29")
    private val NON_MUSIC_CATEGORY_NAMES = setOf(
        "education", "science & technology", "science and technology", "howto & style",
        "how to & style", "news & politics", "pets & animals", "autos & vehicles",
        "travel & events", "nonprofits & activism", "comedy", "sports", "gaming", "people & blogs",
    )

    private val TOPIC_SUFFIX_RE = Regex("\\s*-\\s*Topic\\s*$", RegexOption.IGNORE_CASE)
    private val VEVO_SUFFIX_RE = Regex("VEVO\\s*$", RegexOption.IGNORE_CASE)
    private val OFFICIAL_CH_RE = Regex("\\s*(?:Official|VEVO|Topic|Music)\\s*$", RegexOption.IGNORE_CASE)
    private val ARTIST_DASH_RE = Regex("^\\s*(.+?)\\s*(?:\\s[-–—]\\s|\\s*:\\s*)(.+?)\\s*$")

    private val NON_SONG_MUSIC_TITLE_RE = Regex(
        "\\b(" +
            "reaction|reacts?|first\\s+time\\s+hearing|vocal\\s+coach|" +
            "breakdown|explained|explanation|music\\s+theory|harmonic\\s+analysis|analyzed|" +
            "tutorial|lesson|how\\s+to\\s+play|guitar\\s+lesson|piano\\s+lesson|piano\\s+tutorial|" +
            "gear\\s+review|pedal\\s+demo|amp\\s+demo|unboxing|tier\\s+list|top\\s+\\d+|ranking\\s+every|" +
            "interview|podcast|behind\\s+the\\s+scenes|documentary|making\\s+of|mini\\s*doc|" +
            "freestyle|omegle\\s+bars|guerilla\\s+bars|cypher|improv\\s+rap|rapping\\s+about|" +
            "comedy|parody|meme|memes|tik\\s*tok|shorts?|vine\\s+compilation|" +
            "1\\s*hour|10\\s*hours?|\\d+\\s*hours?|" +
            "full\\s+album|album\\s+full|full\\s+ost|full\\s+soundtrack|compilation|playlist|medley|megamix|" +
            "live\\s+stream|livestream|full\\s+concert|tiny\\s+desk|kexp|boiler\\s+room|dj\\s+set|" +
            "sleep\\s+music|study\\s+beats|white\\s+noise|rain\\s+sounds?|nature\\s+sounds?|baby\\s+music|" +
            "lecture|course|vlog|playthrough|let'?s\\s+play|ted\\s*talk|stand-?up|" +
            "slowed\\s*[+&]\\s*reverb|8d\\s+audio|nightcore" +
            ")\\b",
        RegexOption.IGNORE_CASE,
    )

    private val NOISE_PARENS_RE = Regex(
        "\\s*[(\\[](?:official\\s*(?:music\\s*)?(?:video|audio|lyric\\s*video|visualizer|hd|4k)|" +
            "lyric\\s*video|lyrics?|audio|visualizer|hd|4k|hq|mv|m/v|music\\s*video|explicit|clean|" +
            "remaster(?:ed)?(?:\\s+\\d{4})?|\\d{4}\\s+remaster(?:ed)?|topic)[)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_PIPE_NOISE_RE = Regex(
        "\\s*\\|\\s*(?:official\\s*.*|lyrics?.*|audio.*|hd|4k|mv).*$",
        RegexOption.IGNORE_CASE,
    )
    private val MUSIC_TITLE_HINT_RE = Regex(
        "official\\s*(?:music\\s*)?(?:video|audio)|\\bost\\b|\\bsoundtrack\\b|lyric\\s*video|visualizer|\\bmv\\b",
        RegexOption.IGNORE_CASE,
    )
    private val LONG_GENRE_HINT_RE = Regex(
        "symphon|concert|sonata|suite|overture|requiem|prelude|nocturne|movement|op\\.\\s*\\d|prog|post-rock",
        RegexOption.IGNORE_CASE,
    )

    private val ISO_DURATION_RE = Regex("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?$", RegexOption.IGNORE_CASE)

    /** Parse YouTube Data API v3 ISO-8601 duration (e.g. `PT3M42S`, `PT1H2M10S`) to total seconds. */
    fun parseIsoDurationSec(iso: String?): Int? {
        if (iso.isNullOrBlank()) return null
        val m = ISO_DURATION_RE.matchEntire(iso.trim()) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        val total = h * 3600 + min * 60 + s
        return if (total > 0) total else null
    }

    fun normalizeChannel(channel: String): String =
        Py.collapseWs(
            Py.casefold(channel.trim())
                .replace(TOPIC_SUFFIX_RE, "")
                .replace(VEVO_SUFFIX_RE, "")
                .replace(Regex("\\s+official\\s*$", RegexOption.IGNORE_CASE), "")
                .trim(),
        )

    fun cleanTrackTitle(raw: String): String {
        var s = raw.trim()
        s = NOISE_PARENS_RE.replace(s, "")
        s = TRAILING_PIPE_NOISE_RE.replace(s, "")
        return Py.collapseWs(s).trim(' ', '-', '–', '—', '|')
    }

    fun parseArtistTitle(rawTitle: String, rawChannel: String): Pair<String, String> {
        val channel = rawChannel.trim()
        val title = cleanTrackTitle(rawTitle)
        if (channel.isNotEmpty() && TOPIC_SUFFIX_RE.containsMatchIn(channel)) {
            val artist = channel.replace(TOPIC_SUFFIX_RE, "").trim()
            return artist to title
        }
        val m = ARTIST_DASH_RE.matchEntire(title)
        if (m != null) {
            val left = m.groupValues[1].trim()
            val right = m.groupValues[2].trim()
            val isEpisodePrefix = Regex("^(?:part|ep\\.?|episode|chapter|section|vol\\.?|volume|\\d+)\\b", RegexOption.IGNORE_CASE)
                .containsMatchIn(left)
            if (!isEpisodePrefix && left.length >= 2 && right.length >= 2) {
                return left to right
            }
        }
        val cleanChannel = channel
            .replace(TOPIC_SUFFIX_RE, "")
            .replace(VEVO_SUFFIX_RE, "")
            .replace(Regex("\\s+official\\s*$", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleanChannel.ifEmpty { "Unknown" } to title
    }

    fun classify(
        video: LikedVideo,
        extraSkipArtists: Collection<String> = emptyList(),
    ): ClassifiedVideo {
        val rawTitle = video.title.trim()
        val channel = video.channelTitle.trim()
        val chCf = Py.casefold(channel).trim()
        val chNorm = normalizeChannel(channel)
        val (artist, title) = parseArtistTitle(rawTitle, channel)
        val skipSet = DEFAULT_SKIP_ARTISTS + extraSkipArtists.map { Py.casefold(it).trim() }.filter { it.isNotEmpty() }

        fun drop(reason: String) = ClassifiedVideo(video, accepted = false, reason = reason, parsedArtist = artist, parsedTitle = title)
        fun accept(reason: String) = ClassifiedVideo(video, accepted = true, reason = reason, parsedArtist = artist, parsedTitle = title)

        if (rawTitle.isEmpty() || rawTitle.equals("Deleted video", ignoreCase = true) || rawTitle.equals("Private video", ignoreCase = true)) {
            return drop("Unavailable/deleted video")
        }

        // 1. Hard skip list (Harry Mack, user-excluded artists/channels) — checks channel, parsed artist, AND title
        if (TitleFilters.artistSkipped(channel, skipSet) ||
            TitleFilters.artistSkipped(chNorm, skipSet) ||
            TitleFilters.artistSkipped(artist, skipSet) ||
            skipSet.any { it.length >= 4 && Py.casefold(rawTitle).contains(it) }
        ) {
            val who = skipSet.firstOrNull {
                Py.casefold(channel).contains(it) || Py.casefold(artist).contains(it) || Py.casefold(rawTitle).contains(it)
            } ?: artist
            return drop("Skip list ($who)")
        }

        // 2. Curated non-music channels & music-essay/gear/reaction channels
        if (chCf in NON_MUSIC_CHANNELS || chNorm in NON_MUSIC_CHANNELS) {
            return drop("Non-music channel")
        }
        if (chCf in MUSIC_TALK_OR_ESSAY_CHANNELS || chNorm in MUSIC_TALK_OR_ESSAY_CHANNELS) {
            return drop("Music talk/essay/reaction channel")
        }

        // 3. Title-level non-song filter (catches reactions, tutorials, freestyles, full albums, mixes tagged as "Music")
        val titleDrop = TitleFilters.classify(rawTitle, artist)
        if (titleDrop.action == "drop") {
            return drop("Non-song title (${titleDrop.reasons.firstOrNull() ?: "filtered"})")
        }
        val nonSongMatch = NON_SONG_MUSIC_TITLE_RE.find(rawTitle)
        if (nonSongMatch != null) {
            return drop("Non-song video (${nonSongMatch.value.lowercase()})")
        }

        // 4. Duration gate (Shorts/memes < 45s; mixes/podcasts/full albums > 10m)
        val dur = video.durationSec
        if (dur != null) {
            if (dur < MIN_SONG_DURATION_SEC) return drop("Too short (${dur}s — likely Short/clip)")
            val longAllowed = LONG_GENRE_HINT_RE.containsMatchIn("$rawTitle $channel ${video.tags.joinToString(" ")}")
            val ceiling = if (longAllowed) MAX_LONG_SONG_SEC else MAX_SONG_DURATION_SEC
            if (dur > ceiling) return drop("Too long (${dur / 60}m — likely mix/set/album)")
        }

        // 5. High-confidence official music channels always pass (after skip/non-song/duration guards above)
        val isTopicOrVevo = channel.isNotEmpty() && (TOPIC_SUFFIX_RE.containsMatchIn(channel) || VEVO_SUFFIX_RE.containsMatchIn(channel))
        if (isTopicOrVevo) {
            return accept(if (TOPIC_SUFFIX_RE.containsMatchIn(channel)) "YouTube Topic track" else "VEVO track")
        }

        // 6. Category & Wikipedia topic gate
        val catId = video.categoryId.trim()
        val catName = Py.casefold(video.categoryName).trim()
        val hasMusicTopic = video.topicCategories.any {
            val lc = it.lowercase()
            lc.endsWith("/music") || "/music_" in lc || lc.endsWith("_music") ||
                "rock_music" in lc || "pop_music" in lc || "hip_hop_music" in lc ||
                "electronic_music" in lc || "classical_music" in lc || "jazz" in lc ||
                "independent_music" in lc || "rhythm_and_blues" in lc || "soul_music" in lc
        }
        val hasNonMusicOnlyTopic = video.topicCategories.isNotEmpty() && !hasMusicTopic && video.topicCategories.any {
            val lc = it.lowercase()
            "comedy" in lc || "video_game" in lc || "technology" in lc || "knowledge" in lc ||
                "society" in lc || "politics" in lc || "sport" in lc || "lifestyle" in lc || "hobby" in lc
        }

        if (catId in NON_MUSIC_CATEGORY_IDS || catName in NON_MUSIC_CATEGORY_NAMES) {
            return drop("Non-music YouTube category")
        }
        if (hasNonMusicOnlyTopic && catId != "10" && catName != "music") {
            return drop("Non-music topic")
        }

        // 7. Category 10 (Music) or strong music signals
        val isMusicCategory = catId == "10" || catName == "music"
        if (isMusicCategory || hasMusicTopic) {
            if (artist.isBlank() || artist == "Unknown" || !Sanitize.isPlausibleArtist(artist)) {
                return drop("Unparseable artist")
            }
            if (title.isBlank()) return drop("Empty title")
            return accept(if (isMusicCategory) "YouTube Music category" else "Music topic match")
        }

        // 8. Ambiguous categories (e.g. Entertainment / Film & Animation) only pass if strong music title pattern + clean artist
        if (MUSIC_TITLE_HINT_RE.containsMatchIn(rawTitle) && Sanitize.isPlausibleArtist(artist) && title.isNotBlank()) {
            return accept("Music title pattern")
        }

        return drop("Not classified as a song")
    }

    fun classifyAll(
        videos: List<LikedVideo>,
        extraSkipArtists: Collection<String> = emptyList(),
    ): List<ClassifiedVideo> = videos.map { classify(it, extraSkipArtists) }

    /**
     * Parse a local exported YouTube Liked JSON (`liked_LL.json` / browser exporter / Takeout JSON)
     * into [LikedVideo] rows for the same on-device classifier & review sheet.
     */
    fun parseExportedJson(rawText: String): List<LikedVideo> {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val root = json.parseToJsonElement(rawText)
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["videos"] as? JsonArray) ?: (root["items"] as? JsonArray) ?: return emptyList()
            else -> return emptyList()
        }
        val out = ArrayList<LikedVideo>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val vid = (o["video_id"] as? JsonPrimitive)?.contentOrNull
                ?: (o["videoId"] as? JsonPrimitive)?.contentOrNull
                ?: (o["id"] as? JsonPrimitive)?.contentOrNull
                ?: YouTubeIds.extract((o["url"] as? JsonPrimitive)?.contentOrNull)
                ?: ""
            val title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: ""
            val channel = (o["channel"] as? JsonPrimitive)?.contentOrNull
                ?: (o["channelTitle"] as? JsonPrimitive)?.contentOrNull
                ?: (o["uploader"] as? JsonPrimitive)?.contentOrNull
                ?: ""
            val catId = (o["category_id"] as? JsonPrimitive)?.contentOrNull
                ?: (o["categoryId"] as? JsonPrimitive)?.contentOrNull
                ?: ""
            val catName = (o["category"] as? JsonPrimitive)?.contentOrNull
                ?: (o["yt_category"] as? JsonPrimitive)?.contentOrNull
                ?: ""
            val dur = (o["duration_seconds"] as? JsonPrimitive)?.doubleOrNull?.toInt()
                ?: (o["duration"] as? JsonPrimitive)?.doubleOrNull?.toInt()
                ?: parseIsoDurationSec((o["duration_iso"] as? JsonPrimitive)?.contentOrNull)
            if (title.isBlank() && vid.isBlank()) continue
            out += LikedVideo(
                videoId = vid.trim(),
                title = title.trim(),
                channelTitle = channel.trim(),
                categoryId = catId.trim(),
                categoryName = catName.trim(),
                durationSec = dur,
            )
        }
        return out
    }
}
