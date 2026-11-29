package com.brian.musicrec.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlin.random.Random

/** v0.6.0 / engine 2.0.0 tests: affinity-2, session vibe, Seed Radio, multi-source refill, Odesli, Daily Picks, Library, Share ingest. */
class V2EngineTest {
    private val bundle = GZIPInputStream(File("src/main/assets/seed/musicfinder_seed.json.gz").inputStream()).bufferedReader().readText()
    private var now = 1_800_000_000.0

    private fun engine(store: InMemoryEngineStore = InMemoryEngineStore(), net: NetFetcher? = null, online: Boolean = false): LocalEngine {
        val e = LocalEngine(
            store, net = net, allowNetworkResolve = { online }, random = Random(9),
            clock = { now += 1.0; now }, today = { LocalDate.of(2026, 11, 6) },
        )
        e.importText(bundle)
        return e
    }

    @Test fun seedProfile_sanitizesJunkArtists_andFoldsPositiveRatings() {
        val raw = mapOf("V.A." to 34, "Dog Music" to 30, "fantasy keys" to 11, "LukHash" to 6)
        val clean = Affinity.sanitizedSeedCounts(raw)
        assertEquals(setOf("LukHash"), clean.keys)
        val active = listOf(
            Affinity.Judgment("new_art::track", "love", listOf("artist:new art", "tag:synthwave")),
            Affinity.Judgment("bad_art::track", "dislike", listOf("artist:bad art")),
        )
        val profile = Affinity.seedProfile(raw, active)
        assertTrue("artist:lukhash" in profile)
        assertTrue("artist:new art" in profile)
        assertEquals(0.5, profile["artist:new art"]!!, 1e-9)
        assertFalse("artist:bad art" in profile)
        assertFalse("artist:dog music" in profile)
    }

    @Test fun freshLane_filtersClassicalComposers_andLowOverlapChartSpam() {
        assertTrue(Reissues.isClassicalComposer("Claude Debussy"))
        assertTrue(Reissues.isReissueOrOld("Clair de Lune", "", "2026-11-01", null, 30, LocalDate.of(2026, 11, 6), "Claude Debussy"))
        val store = InMemoryEngineStore()
        val chartSpam = Candidate("Morgan Wallen", "Chart Hit", releaseDate = "2026-11-05",
            sourceSignals = linkedMapOf("deezer_chart" to 0.5, "freshness" to 1.0, "artist_overlap" to 0.15))
        val genuineFresh = Candidate("LukHash", "Brand New Track", releaseDate = "2026-11-05",
            sourceSignals = linkedMapOf("deezer_fresh" to 1.0, "freshness" to 1.0, "artist_overlap" to 0.9))
        val (kept, stats) = Lanes.selectFresh(
            store, listOf(chartSpam, genuineFresh), mapOf("deezer_fresh" to 0.5, "freshness" to 0.5, "artist_overlap" to 0.5),
            today = LocalDate.of(2026, 11, 6), minConfidence = 0.0,
        )
        assertEquals(listOf("Brand New Track"), kept.map { it.title })
        assertEquals(1, stats["weak_overlap_rejects"])
    }

    @Test fun sessionVibe_steersTowardRecentLikes_andUndoRestores() {
        val e = engine()
        val synth = Candidate("Novel Synth", "Neon Drift", tags = listOf("synthwave", "electronic"), cluster = "electronic")
        val metal = Candidate("Novel Metal", "Iron Storm", tags = listOf("metal"), cluster = "metal")
        assertEquals(0.0, e.session.vibeScore(synth), 1e-9)
        val shown = e.next()!!
        e.rate(shown.artist, shown.title, "love", shown.lane, "electronic", shown = shown.copy(tags = listOf("synthwave", "electronic"), cluster = "electronic"))
        assertTrue(e.session.vibeScore(synth) > e.session.vibeScore(metal))
        assertTrue(e.session.vibeScore(synth) > 0.0)
        e.undo()
        assertEquals(0.0, e.session.vibeScore(synth), 1e-9)
    }

    @Test fun seedRadio_boostsRelatedTracks_andClearRestores() {
        val e = engine()
        val c1 = Candidate("Perturbator", "Future Club", tags = listOf("synthwave"), relatedToArtists = listOf("LukHash"))
        val c2 = Candidate("Unrelated Folk", "Green Valley", tags = listOf("folk"))
        assertEquals(0.0, e.radioBoost(c1), 1e-9)
        e.startRadio("LukHash", "The Kingdom", listOf("synthwave", "chiptune"))
        assertEquals("LukHash – The Kingdom", e.dials().radioSeedLabel)
        assertTrue(e.radioBoost(c1) > 0.3)
        assertEquals(0.0, e.radioBoost(c2), 1e-9)
        e.clearRadio()
        assertEquals("", e.dials().radioSeedLabel)
        assertEquals(0.0, e.radioBoost(c1), 1e-9)
    }

    @Test fun featuresFor_usesActualCandidateSignals() {
        val store = InMemoryEngineStore()
        val e = engine(store)
        val c = Candidate("Custom Act", "Custom Track",
            sourceSignals = linkedMapOf("lastfm_track_sim" to 0.92, "listenbrainz" to 0.85, "artist_overlap" to 0.6))
        store.putCandidate("proven", c)
        val f = e.featuresFor(c.key(), "proven")
        assertEquals(0.92, f["lastfm_track_sim"]!!, 1e-9)
        assertEquals(0.85, f["listenbrainz"]!!, 1e-9)
        assertFalse("deezer" in f)
    }

    @Test fun odesli_resolvesYoutubeIdFromDeezerTrack_withoutYoutubeScraping() {
        val urls = ArrayList<String>()
        val net = NetFetcher { url, _ ->
            urls += url
            when {
                "api.song.link" in url -> """{"linksByPlatform":{"youtubeMusic":{"url":"https://music.youtube.com/watch?v=XyZ12345678"}}}"""
                else -> error("unexpected $url")
            }
        }
        val e = engine(net = net, online = true)
        val res = e.resolver.resolve("New Artist", "New Song", deezerTrackId = "987654321")
        assertTrue(res.ok)
        assertEquals("XyZ12345678", res.videoId)
        assertEquals("odesli", res.source)
        assertEquals(1, urls.size)
        // Cached on second call
        val res2 = e.resolver.resolve("New Artist", "New Song", deezerTrackId = "987654321")
        assertEquals("XyZ12345678", res2.videoId)
        assertEquals(1, urls.size)
    }

    @Test fun extendedRefill_pullsDeezerRelated_ListenBrainzCF_andEnrichesMetadata() {
        val net = NetFetcher { url, _ ->
            when {
                "api.deezer.com/search/artist" in url -> """{"data":[{"id":101,"name":"LukHash"}]}"""
                "api.deezer.com/artist/101/related" in url -> """{"data":[{"id":202,"name":"Mega Drive"}]}"""
                "api.deezer.com/artist/202/top" in url -> """{"data":[{"id":555,"title":"Acid Spit","rank":420000,"preview":"https://cdnt-preview.dzcdn.net/p.mp3","artist":{"id":202,"name":"Mega Drive"},"album":{"id":888,"title":"198XAD","cover_big":"https://img.dzcdn.net/cover.jpg"}}]}"""
                "api.deezer.com/album/888" in url -> """{"id":888,"title":"198XAD","label":"FiXT Neon","release_date":"2014-09-12","genres":{"data":[{"name":"Electronic"}]},"cover_big":"https://img.dzcdn.net/cover.jpg"}"""
                "api.deezer.com/artist/101/albums" in url -> """{"data":[{"id":999,"title":"New EP","release_date":"2026-10-28","record_type":"ep","cover_big":"https://img.dzcdn.net/new.jpg"}]}"""
                "api.deezer.com/album/999/tracks" in url -> """{"data":[{"id":556,"title":"Neon Pulse 2026","rank":300000,"preview":"https://cdnt-preview.dzcdn.net/new.mp3"}]}"""
                "api.deezer.com/album/999" in url -> """{"id":999,"title":"New EP","label":"Indie","release_date":"2026-10-28","genres":{"data":[{"name":"Synthwave"}]}}"""
                "musicbrainz.org/ws/2/artist?" in url -> """{"artists":[{"id":"mb-luk","name":"LukHash"}]}"""
                "musicbrainz.org/ws/2/recording?" in url -> """{"recordings":[]}"""
                "musicbrainz.org/ws/2/artist/" in url -> """{"tags":[{"name":"chiptune"}]}"""
                "labs.api.listenbrainz.org" in url -> """[{"artist_mbid":"mb-sim","name":"Carpenter Brut","score":99}]"""
                else -> """{"data":[]}"""
            }
        }
        val e = engine(net = net, online = true)
        val rep = e.refill(maxNew = 50, enableExtendedSources = true)
        assertTrue("expected deezer_related added: ${rep.funnel}", (rep.funnel["deezer_related"]?.get("added") ?: 0) >= 1)
        val added = e.store.candidates("proven").first { it.title == "Acid Spit" }
        assertEquals("https://img.dzcdn.net/cover.jpg", added.externalIds["artwork_url"])
        assertEquals("https://cdnt-preview.dzcdn.net/p.mp3", added.previewUrl)
        assertEquals("FiXT Neon", added.externalIds["label"])
        assertTrue("electronic" in added.tags)
        assertTrue(e.store.candidates("fresh").any { it.title == "Neon Pulse 2026" })
    }

    @Test fun dailyPicks_libraryHistory_shareSeed_andFullExport() {
        val store = InMemoryEngineStore()
        val e = engine(store)
        val logsBefore = store.logCount()
        val daily = e.dailyPicks(10)
        assertEquals(10, daily.size)
        assertEquals("dailyPicks must have no side effects", logsBefore, store.logCount())
        assertEquals(10, daily.map { normalizeKey(it.artist, it.title) }.toSet().size)

        // peekUpcoming returns the next 2 distinct tracks without side effects (for 30s preview preloading)
        val up = e.peekUpcoming(2)
        assertEquals(2, up.size)
        assertEquals(2, up.map { normalizeKey(it.artist, it.title) }.toSet().size)
        assertEquals(logsBefore, store.logCount())

        // Share-from-YTM seed ingest
        val shared = e.addManualSeed("Perturbator", "Humans Are Such Easy Prey", "https://music.youtube.com/watch?v=AbCdEfGhIjK", alsoLove = true)
        assertEquals("AbCdEfGhIjK", shared.videoId)
        assertTrue(store.hasSeedKey(normalizeKey("Perturbator", "Humans Are Such Easy Prey")))
        val hist = e.ratedHistory(filter = "love")
        assertTrue(hist.any { it.rec.title == "Humans Are Such Easy Prey" && it.rec.videoId == "AbCdEfGhIjK" })

        // Export must NOT truncate at 500 ratings
        repeat(515) { i ->
            store.addRating(RatingRow("Art$i", "Song$i", "art$i::song$i", "like", "proven", "electronic", 0.7, now + i))
        }
        val exported = Json.parseToJsonElement(e.exportJson()).jsonObject["ratings"]!!.jsonArray
        assertTrue("expected >515 exported ratings, got ${exported.size}", exported.size > 515)

        // Friends catalog fallback works without Last.fm listener counts
        val fq = e.friendsQueue(limit = 10, useCatalogFallback = true)
        assertNotNull(fq)
    }
}
