package com.brian.musicrec.core.engine

import com.brian.musicrec.core.Recommendation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.random.Random

class V08FeaturesTest {

    private fun testEngine(store: InMemoryEngineStore = InMemoryEngineStore()): LocalEngine {
        // Seed a small multi-genre candidate pool
        val cands = listOf(
            Candidate("SynthPilot", "Neon Highway", tags = listOf("synthwave", "electronic"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7), relatedToArtists = listOf("Kavinsky"), externalIds = linkedMapOf("youtube_id" to "dQw4w9WgXcQ")),
            Candidate("SynthPilot", "Midnight Drive", tags = listOf("synthwave", "electronic"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7), relatedToArtists = listOf("Kavinsky")),
            Candidate("IronRiff", "Thunder Forge", tags = listOf("melodic metal", "metal"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7), relatedToArtists = listOf("Iron Maiden")),
            Candidate("PostEcho", "Horizon Line", tags = listOf("post-rock"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7)),
            Candidate("BossaNovaClub", "Rio Breeze", tags = listOf("bossa nova", "jazz"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7)),
            Candidate("LoFiBeats", "Rainy Study", tags = listOf("lo-fi", "chill"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7)),
            Candidate("NicheChiptune", "8-Bit Boss", tags = listOf("chiptune", "game"), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7), popularity = 500.0),
        )
        cands.forEach { store.putCandidate("proven", it) }
        store.putSeed(SeedRow("Kavinsky", "Nightcall", normalizeKey("Kavinsky", "Nightcall"), "yt_liked", "MV_3Dpw-BRY"))
        var t = 1_700_000_000.0
        return LocalEngine(
            store = store,
            random = Random(42),
            clock = { t += 1.0; t },
            today = { LocalDate.of(2026, 11, 27) },
        )
    }

    @Test
    fun skip_isTasteNeutralInAffinityAndBetaWeights_butHidesTrackAndNudgesVibe() {
        val store = InMemoryEngineStore()
        val e = testEngine(store)
        val first = e.next()!!
        val weightsBefore = store.allWeightRows()
        e.rate(first.artist, first.title, "skip", first.lane, first.cluster, first.confidence, shown = first)
        assertEquals(weightsBefore, store.allWeightRows())
        assertTrue(normalizeKey(first.artist, first.title) in store.blockedKeys())
        assertTrue(e.session.vibeEvents.last().delta < 0.0)
        assertNull(Affinity.UTILITY["skip"])
    }

    @Test
    fun genreTaxonomy_has65PlusGenres_andMatchesParentsAndAliases() {
        assertTrue("Expected >= 65 genres, got ${GenreTaxonomy.ALL_GENRES.size}", GenreTaxonomy.ALL_GENRES.size >= 65)
        // Parent → subgenre rollup
        assertTrue(GenreTaxonomy.matchesTagSet(setOf("post-rock"), listOf("rock")))
        assertTrue(GenreTaxonomy.matchesTagSet(setOf("bossa nova"), listOf("jazz")))
        assertTrue(GenreTaxonomy.matchesTagSet(setOf("synthwave"), listOf("electronic")))
        // Alias matching
        assertTrue(GenreTaxonomy.matchesTagSet(setOf("lofi"), listOf("lo-fi")))
        assertTrue(GenreTaxonomy.matchesTagSet(setOf("hip-hop"), listOf("hip hop")))
        assertFalse(GenreTaxonomy.matchesTagSet(setOf("bossa nova"), listOf("metal")))
    }

    @Test
    fun tasteBucket_dualRate_asymmetricScopeRule_andAtomicSingleUndo() {
        val store = InMemoryEngineStore()
        val e = testEngine(store)
        val workout = e.createPlaylist("Workout", "⚡")
        val niche = e.next()!!

        // 1. Dual rate Me + Friends & Workout atomically, verify single Undo reverts BOTH
        val ratingsBefore = store.ratings(1000).size
        e.rateAndBucket(niche, personalRating = "love", bucketRatings = mapOf(LocalEngine.FRIENDS_BUCKET_ID to "love", workout.id to "love"))
        assertEquals(ratingsBefore + 1, store.ratings(1000).size)
        assertEquals(1, e.bucketTracks(LocalEngine.FRIENDS_BUCKET_ID).size)
        assertEquals(1, e.bucketTracks(workout.id).size)

        // Explicit Friends Love MUST appear in friendsQueue even if broadAppeal < 0.70!
        val fq = e.friendsQueue(limit = 20, minB = 0.70, useCatalogFallback = false)
        assertTrue(fq.any { it.rec.title == niche.title && it.rec.matchLabel == "Friends Love" })

        // Single Undo reverses personal rating AND both bucket entries!
        e.undo()
        assertEquals(ratingsBefore, store.ratings(1000).size)
        assertEquals(0, e.bucketTracks(LocalEngine.FRIENDS_BUCKET_ID).size)
        assertEquals(0, e.bucketTracks(workout.id).size)

        // 2. Asymmetric rule inside a playlist: negative inside playlist does NOT write global rating!
        e.activeScope = LocalEngine.FeedScope.Bucket(workout.id)
        val card = e.next()!!
        e.rateInActiveScope(card, "dislike")
        assertEquals(ratingsBefore, store.ratings(1000).size) // Global untouched!
        assertTrue(store.bucketEntries(workout.id).any { it.key == normalizeKey(card.artist, card.title) && it.rating == "dislike" })

        // Positive inside playlist writes BOTH playlist and Global!
        val card2 = e.next()!!
        e.rateInActiveScope(card2, "like")
        assertEquals(ratingsBefore + 1, store.ratings(1000).size)
        assertEquals(1, e.bucketTracks(workout.id).size)
    }

    @Test
    fun preloadPrimitives_prepareWildcardAndPeekRadio_areSideEffectFree() {
        val store = InMemoryEngineStore()
        val e = testEngine(store)
        val logsBefore = store.logCount()

        val w1 = e.prepareWildcard()!!
        val w2 = e.prepareWildcard(excludeKeys = setOf(w1.key))!!
        assertTrue(w1.key != w2.key)
        assertEquals(logsBefore, store.logCount()) // Not served yet!

        val radioPeek = e.peekRadioFor("Kavinsky", "Nightcall", tags = listOf("synthwave"), count = 2)
        assertTrue(radioPeek.isNotEmpty())
        assertEquals(logsBefore, store.logCount()) // Still zero side effects!

        val served = e.servePreparedWildcard(w1)!!
        assertEquals(w1.rec.title, served.title)
        assertEquals(logsBefore + 1, store.logCount())
    }

    @Test
    fun socialProfile_exportOmitsDislikes_importEnablesFriendAndBlendFeeds() {
        val storeA = InMemoryEngineStore()
        val a = testEngine(storeA)
        val loved = a.next()!!
        val disliked = a.next()!!
        a.rate(loved.artist, loved.title, "love", shown = loved)
        a.rate(disliked.artist, disliked.title, "dislike", shown = disliked)

        val sharedJson = a.exportShareableProfile("Alex")
        assertTrue(SocialProfile.isSocialProfile(sharedJson))
        assertTrue(sharedJson.contains(loved.title))
        assertFalse("Disliked track must never leak in shared profile", sharedJson.contains(disliked.title))

        val storeB = InMemoryEngineStore()
        val b = testEngine(storeB)
        val summary = b.importSocialProfile(sharedJson)
        assertEquals("Alex", summary.displayName)
        assertTrue(summary.tracksImported >= 1)
        assertEquals(1, b.socialPeers().size)

        b.activeScope = LocalEngine.FeedScope.SocialFriend(summary.peerId, blendWithSelf = true)
        val blendedRec = b.next()
        assertTrue(blendedRec != null)
    }

    @Test
    fun archiveExporter_andSyncSnapshotV2_roundTripAllData() {
        val store = InMemoryEngineStore()
        val e = testEngine(store)
        val pl = e.createPlaylist("Late, \"Night\" Drive", "🌙")
        val c = Candidate("Artist, Jr.", "Track \"One\"", album = "Neon", releaseDate = "2024-05-01", tags = listOf("synthwave"), externalIds = linkedMapOf("youtube_id" to "dQw4w9WgXcQ"))
        store.putCandidate("proven", c)
        val rec = Recommendation(artist = c.artist, title = c.title, album = c.album, releaseDate = c.releaseDate, tags = c.tags, videoId = "dQw4w9WgXcQ")
        e.rateAndBucket(rec, personalRating = "love", bucketRatings = mapOf(pl.id to "love", LocalEngine.FRIENDS_BUCKET_ID to "like"))
        store.setMeta("yt_pushed:liked:dQw4w9WgXcQ", "1700000100")

        // CSV escaping & content
        val csv = ArchiveExporter.exportCsv(store, "liked_and_loved")
        assertTrue(csv.contains("\"Artist, Jr.\""))
        assertTrue(csv.contains("\"Track \"\"One\"\"\""))
        assertTrue(csv.contains("dQw4w9WgXcQ"))

        // M3U8
        val m3u = ArchiveExporter.exportM3u8(store, "liked_and_loved")
        assertTrue(m3u.startsWith("#EXTM3U"))
        assertTrue(m3u.contains("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))

        // Full Posterity ZIP + lossless SyncSnapshot v2 round-trip
        val zipBytes = ArchiveExporter.buildPosterityZip(store, e.dials(), now = 1_700_000_500.0)
        val entryNames = ArrayList<String>()
        var snapJson = ""
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                entryNames += ze.name
                if (ze.name == "profile_sync_snapshot.json") {
                    snapJson = zis.readBytes().toString(Charsets.UTF_8)
                }
                ze = zis.nextEntry
            }
        }
        assertTrue("liked_and_loved.csv" in entryNames)
        assertTrue("learned_model_weights.json" in entryNames)
        assertTrue("profile_sync_snapshot.json" in entryNames)
        assertTrue("README.txt" in entryNames)

        val store2 = InMemoryEngineStore()
        val e2 = testEngine(store2)
        val ms = e2.mergeSyncSnapshot(snapJson)
        assertTrue(ms.ratingsAdded >= 1)
        assertTrue(ms.bucketsMerged >= 1)
        assertTrue(ms.bucketEntriesAdded >= 2)
        assertEquals(1, ms.ytLedgerMerged)
        assertEquals("1700000100", store2.meta("yt_pushed:liked:dQw4w9WgXcQ"))
    }
}
