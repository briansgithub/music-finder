package com.brian.musicrec.core.engine

import com.brian.musicrec.core.Recommendation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

/**
 * Tests for v0.9 upgrades:
 *  - 30s preview fallback chain (Deezer expiry check, Deezer Search, iTunes preview preference, budget immunity)
 *  - Strict per-playlist alignment & Global isolation + scope-isolated session vibe
 *  - Playlist track removal completely purges training influence + Undo restores it
 *  - YouTube Liked Songs classifier (Harry Mack, non-song videos tagged "Music") & idempotent Loved import
 */
class V09FeaturesTest {

    @Test
    fun previewResolution_handlesExpiredDeezerToken_searchesDeezerAndItunes_andBypassesExhaustedRefillBudget() {
        val store = InMemoryEngineStore()
        var now = 1_800_000_000.0
        val net = NetFetcher { url, _ ->
            when {
                "api.deezer.com/track/123" in url ->
                    """{"id":123,"preview":"https://cdnt-preview.dzcdn.net/stale.mp3?hdnea=exp=1700000000~hmac=old"}"""
                "api.deezer.com/search/track" in url ->
                    """{"data":[{"id":777,"title":"Nightcall (Original Mix)","preview":"https://cdnt-preview.dzcdn.net/fresh.mp3?hdnea=exp=1900000000~hmac=ok","artist":{"id":10,"name":"Kavinsky"},"album":{"title":"OutRun","cover_big":"https://img.dzcdn.net/art.jpg"}}]}"""
                "itunes.apple.com/search" in url ->
                    """{"results":[{"artistName":"Kavinsky","trackName":"Nightcall (No Preview)","previewUrl":""},{"artistName":"Kavinsky","trackName":"Nightcall","previewUrl":"https://audio-ssl.itunes.apple.com/nightcall.m4a","artworkUrl100":"https://art/100x100bb.jpg","primaryGenreName":"Electronic"}]}"""
                else -> """{}"""
            }
        }
        val q = RequestQueue(store, net, { now }, dailyBudget = 1, sleeper = {})
        // Exhaust background daily budget completely!
        store.setMeta("rq_budget:${(now / 86400).toLong()}", "1")
        assertEquals(0, q.budgetLeft())

        // Clean title strips remaster / video noise
        assertEquals("Nightcall", MetadataEnricher.cleanSearchTitle("Nightcall (2011 Remastered) [Official Video]"))
        assertTrue(MetadataEnricher.isDeezerUrlExpired("https://cdnt-preview.dzcdn.net/a.mp3?hdnea=exp=1700000000~hmac=x", now))
        assertFalse(MetadataEnricher.isDeezerUrlExpired("https://cdnt-preview.dzcdn.net/a.mp3?hdnea=exp=1900000000~hmac=x", now))

        val enricher = MetadataEnricher(store, q)
        // Even with dailyBudget exhausted (0 left!), preview resolution MUST bypass budget and return both fresh Deezer + iTunes fallbacks!
        val urls = enricher.freshPreviewUrls(
            artist = "Kavinsky",
            title = "Nightcall (Remastered)",
            deezerTrackId = "123",
            existingUrl = "https://cdnt-preview.dzcdn.net/dead.mp3?hdnea=exp=1700000000~hmac=dead",
        )
        assertTrue("Expired URL must be rejected", urls.none { "exp=1700000000" in it })
        assertTrue("Expected fresh Deezer Search preview in $urls", urls.any { "fresh.mp3" in it })
        assertTrue("Expected iTunes fallback (skipping empty first result) in $urls", urls.any { "nightcall.m4a" in it })
    }

    @Test
    fun playlistScope_strictlyBiasesToPlaylistTrainingData_isolatesGlobalVibe_andRemovalPurgesTrainingEffect() {
        val store = InMemoryEngineStore()
        // Populate 10 metal candidates + 10 classical piano candidates
        for (i in 1..10) {
            store.putCandidate(
                "proven",
                Candidate(
                    artist = "MetalBand$i",
                    title = "Riff $i",
                    tags = listOf("melodic metal", "metal", "heavy metal"),
                    sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7),
                ),
            )
            store.putCandidate(
                "proven",
                Candidate(
                    artist = "PianoArtist$i",
                    title = "Nocturne $i",
                    tags = listOf("classical", "piano", "ambient"),
                    sourceSignals = linkedMapOf("deezer" to 0.95, "listenbrainz" to 0.95, "artist_overlap" to 0.95),
                    relatedToArtists = listOf("GlobalPianoHero"),
                ),
            )
        }
        // Heavy Global training toward classical/piano!
        store.putSeed(SeedRow("GlobalPianoHero", "Seed Piano", normalizeKey("GlobalPianoHero", "Seed Piano"), "yt_liked", "vid00000001"))
        var now = 1_800_000_000.0
        val e = LocalEngine(store, random = Random(7), clock = { now += 1.0; now }, today = { LocalDate.of(2026, 11, 27) })

        for (i in 1..5) {
            e.rate(
                "GlobalPianoHero", "Global Love $i", "love", "proven", "piano",
                shown = Recommendation(artist = "GlobalPianoHero", title = "Global Love $i", tags = listOf("classical", "piano"), cluster = "piano"),
            )
        }
        // Global session vibe is strongly classical/piano now
        assertTrue(e.session.vibeEvents.isNotEmpty())

        // Create a dedicated Metal playlist with 2 metal songs
        val metalPl = e.createPlaylist("Gym Metal", "🔥")
        val seedMetal1 = Recommendation(artist = "Iron Maiden", title = "The Trooper", tags = listOf("metal", "heavy metal"), cluster = "metal")
        val seedMetal2 = Recommendation(artist = "Metallica", title = "Master of Puppets", tags = listOf("metal", "melodic metal"), cluster = "metal")
        e.setTrackBucket(seedMetal1, metalPl.id, "love")
        e.setTrackBucket(seedMetal2, metalPl.id, "love")

        // Switch into Gym Metal playlist: session vibe must be isolated (not polluted by Global piano loves!)
        e.activeScope = LocalEngine.FeedScope.Bucket(metalPl.id)
        assertTrue("Switching into playlist must isolate Global session vibe", e.session.vibeEvents.isEmpty())

        // Serve 6 consecutive cards in Gym Metal (crossing the 5th-card exploration slot!): ALL must be Metal, NEVER Classical!
        val servedInMetal = (1..6).mapNotNull { e.next() }
        assertEquals(6, servedInMetal.size)
        assertTrue(
            "Every recommendation in Gym Metal should align with metal, got: ${servedInMetal.map { it.artist to it.tags }}",
            servedInMetal.all { it.artist.startsWith("MetalBand") },
        )

        // Now add a stray Piano track to a brand-new playlist, then REMOVE it, and verify its training effect is 100% purged!
        val chillPl = e.createPlaylist("Chill Mix", "🌙")
        val strayMetal = Recommendation(artist = "MetalBand1", title = "Stray Riff", tags = listOf("metal", "heavy metal"), cluster = "metal")
        val pianoAnchor = Recommendation(artist = "PianoArtist1", title = "Soft Keys", tags = listOf("piano", "ambient"), cluster = "piano")
        e.setTrackBucket(strayMetal, chillPl.id, "love")
        e.setTrackBucket(pianoAnchor, chillPl.id, "like")

        // Remove the stray metal song
        val prevRating = e.removeTrackFromBucket(strayMetal, chillPl.id)
        assertEquals("love", prevRating)
        assertEquals(1, e.bucketTracks(chillPl.id).size)

        // Switch to Chill Mix: recommendations must reflect ONLY pianoAnchor (no metal influence left!)
        e.activeScope = LocalEngine.FeedScope.Bucket(chillPl.id)
        val chillRec = e.next()!!
        assertTrue("After removing metal song, Chill Mix must suggest piano/ambient, got ${chillRec.artist}", chillRec.artist.startsWith("PianoArtist"))

        // Undo restore brings the track back cleanly with its exact prior rating ("love")
        e.restoreTrackToBucket(strayMetal, chillPl.id, prevRating!!)
        val restored = e.bucketTracks(chillPl.id).firstOrNull { it.rec.title == "Stray Riff" }
        assertEquals("love", restored?.rating)

        // Switching back to Global restores Global session vibe and serves holistically
        e.activeScope = LocalEngine.FeedScope.Global
        assertTrue(e.session.vibeEvents.isNotEmpty())
    }

    @Test
    fun youtubeLikedClassifier_filtersHarryMackAndNonSongMusicVideos_andImportsSongsAsLoved() {
        val videos = listOf(
            // Real songs -> ACCEPTED
            YouTubeLikedClassifier.LikedVideo("vid00000001", "Nightcall", "Kavinsky - Topic", categoryId = "10", durationSec = 258),
            YouTubeLikedClassifier.LikedVideo("vid00000002", "Daft Punk - Instant Crush (Official Video)", "DaftPunkVEVO", categoryId = "10", durationSec = 337),
            YouTubeLikedClassifier.LikedVideo("vid00000003", "C418 - Sweden (Minecraft Volume Alpha)", "C418", categoryId = "10", durationSec = 215),
            // Harry Mack -> FILTERED (skip list)
            YouTubeLikedClassifier.LikedVideo("vid00000004", "INSANE Freestyle Rap on Omegle | Harry Mack Omegle Bars 52", "Harry Mack", categoryId = "10", durationSec = 420),
            YouTubeLikedClassifier.LikedVideo("vid00000005", "Harry Mack Destroys This Beat", "Some Clips Channel", categoryId = "10", durationSec = 180),
            // Non-song videos uploaded under categoryId "10" (Music) -> FILTERED
            YouTubeLikedClassifier.LikedVideo("vid00000006", "Why This Chord Progression Works (Music Theory Explained)", "Adam Neely", categoryId = "10", durationSec = 510),
            YouTubeLikedClassifier.LikedVideo("vid00000007", "Vocal Coach Reacts to Bohemian Rhapsody", "The Charismatic Voice", categoryId = "10", durationSec = 490),
            YouTubeLikedClassifier.LikedVideo("vid00000008", "1 Hour Relaxing Piano Study Mix", "Chill Vibes", categoryId = "10", durationSec = 3600),
            YouTubeLikedClassifier.LikedVideo("vid00000009", "Cool Guitar Riff #shorts", "Guitarist", categoryId = "10", durationSec = 25),
            YouTubeLikedClassifier.LikedVideo("vid00000010", "How To Play Fur Elise - Easy Piano Tutorial", "Piano Lessons", categoryId = "10", durationSec = 310),
            // Non-music channel -> FILTERED
            YouTubeLikedClassifier.LikedVideo("vid00000011", "The Strangest Math Problem", "Veritasium", categoryId = "28", durationSec = 540),
        )

        val classified = YouTubeLikedClassifier.classifyAll(videos)
        val accepted = classified.filter { it.accepted }
        val rejected = classified.filter { !it.accepted }

        assertEquals(listOf("vid00000001", "vid00000002", "vid00000003"), accepted.map { it.video.videoId })
        assertEquals(8, rejected.size)
        assertEquals("Kavinsky" to "Nightcall", accepted[0].parsedArtist to accepted[0].parsedTitle)
        assertEquals("Daft Punk" to "Instant Crush", accepted[1].parsedArtist to accepted[1].parsedTitle)
        assertTrue(rejected.first { it.video.videoId == "vid00000004" }.reason.contains("Skip list", ignoreCase = true))

        // Import accepted songs as Loved into LocalEngine & verify idempotency + SyncSnapshot round-trip
        val store = InMemoryEngineStore()
        var now = 1_800_000_000.0
        val e = LocalEngine(store, clock = { now += 1.0; now })
        e.addToSkipList("Marc Rebillet")
        assertTrue(e.skipList().any { it.equals("Harry Mack", ignoreCase = true) })
        assertTrue(e.skipList().any { it.equals("Marc Rebillet", ignoreCase = true) })

        val sum1 = e.importLikedSongsAsLoved(accepted)
        assertEquals(3, sum1.imported)
        assertEquals(0, sum1.alreadyLoved)
        assertEquals(3, e.ratedHistory("love").size)

        // Second run is idempotent
        val sum2 = e.importLikedSongsAsLoved(accepted)
        assertEquals(0, sum2.imported)
        assertEquals(3, sum2.alreadyLoved)

        // SyncSnapshot carries yt_liked_import seeds, Loved ratings, AND skip_list to another device
        val snap = e.exportSyncSnapshot()
        val store2 = InMemoryEngineStore()
        val e2 = LocalEngine(store2, clock = { now += 1.0; now })
        val merged = e2.mergeSyncSnapshot(snap)
        assertEquals(3, merged.ratingsAdded)
        assertEquals(3, merged.seedsAdded)
        assertTrue(e2.skipList().any { it.equals("Marc Rebillet", ignoreCase = true) })
    }
}
