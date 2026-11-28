package com.brian.musicrec.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.zip.GZIPInputStream
import kotlin.random.Random

/** Tests for v0.7.0: two-way SyncSnapshot multi-device convergence and Random Wildcard musical-space explorer. */
class SyncAndWildcardTest {
    private val bundle = GZIPInputStream(File("src/main/assets/seed/musicfinder_seed.json.gz").inputStream()).bufferedReader().readText()

    private fun makeEngine(store: InMemoryEngineStore = InMemoryEngineStore(), net: NetFetcher? = null, seedOffset: Double = 0.0): LocalEngine {
        var now = 1_800_000_000.0 + seedOffset
        return LocalEngine(
            store, net = net, allowNetworkResolve = { net != null }, random = Random(17),
            clock = { now += 1.0; now }, today = { LocalDate.of(2026, 11, 26) },
        ).also { it.importText(bundle) }
    }

    @Test fun syncSnapshot_twoDevicesConvergeWithoutDataLoss_andIsIdempotent() {
        val storeA = InMemoryEngineStore()
        val storeB = InMemoryEngineStore()
        val devA = makeEngine(storeA, seedOffset = 100.0)
        val devB = makeEngine(storeB, seedOffset = 500.0)

        // Device A rates a track, adds a shared seed, records a Friends group reaction, and fixes a video
        val cardA = devA.next()!!
        devA.rate(cardA.artist, cardA.title, "love", cardA.lane, cardA.cluster, cardA.confidence, shown = cardA)
        devA.addManualSeed("Nujabes", "Aruarian Dance", "https://music.youtube.com/watch?v=AAAAAAAAAAA", alsoLove = true)
        devA.groupReact(cardA, "liked")
        devA.correctVideo(cardA.artist, cardA.title, "BBBBBBBBBBB")

        // Device B independently rates a different track, records a friends-context rating, and adds a seed
        val cardB1 = devB.next()!!
        val cardB2 = devB.next()!!
        devB.rate(cardB2.artist, cardB2.title, "dislike", cardB2.lane, cardB2.cluster, cardB2.confidence, shown = cardB2)
        devB.friendsContextRate(cardB1, "love")
        devB.addManualSeed("C418", "Sweden", "https://music.youtube.com/watch?v=CCCCCCCCCCC", alsoLove = true)

        // Sync A → B, then merged B → A
        val snapA = devA.exportSyncSnapshot(settings = mapOf("discovery_bias" to "0.75"), settingsUpdatedAt = 1000.0)
        val mB = devB.mergeSyncSnapshot(snapA)
        assertTrue("B should import A's ratings", mB.ratingsAdded >= 2)
        assertTrue("B should import A's seed", mB.seedsAdded >= 1)
        assertTrue("B should import A's Friends reaction", mB.feedbackAdded >= 1)
        assertTrue("B should import A's video correction", mB.correctionsAdded >= 1)
        assertEquals("0.75", mB.remoteSettings["discovery_bias"])

        val snapB = devB.exportSyncSnapshot(settings = mapOf("discovery_bias" to "0.75"), settingsUpdatedAt = 1000.0)
        val mA = devA.mergeSyncSnapshot(snapB)
        assertTrue("A should import B's ratings", mA.ratingsAdded >= 2)
        assertTrue("A should import B's seed", mA.seedsAdded >= 1)
        assertTrue("A should import B's friends-context judgment", mA.feedbackAdded >= 1)

        // Both devices now have identical personal, friends-context, and group profile counts + seeds + corrections
        assertEquals(devA.profileSizes(), devB.profileSizes())
        assertTrue(storeB.hasSeedKey(normalizeKey("Nujabes", "Aruarian Dance")))
        assertTrue(storeA.hasSeedKey(normalizeKey("C418", "Sweden")))
        assertEquals("BBBBBBBBBBB", storeB.correction(normalizeKey(cardA.artist, cardA.title)))

        // Re-merging is strictly idempotent (zero duplicate ratings/seeds/feedback)
        val again = devA.mergeSyncSnapshot(snapB)
        assertEquals(0, again.ratingsAdded)
        assertEquals(0, again.seedsAdded)
        assertEquals(0, again.feedbackAdded)
    }

    @Test fun randomWildcard_fetchesUnexploredStyleOnline_andFallsBackOffline() {
        val net = NetFetcher { url, _ ->
            when {
                "api.deezer.com/search/track" in url -> """{"data":[{"id":77701,"title":"Afro Groove 77","rank":120000,"preview":"https://cdnt-preview.dzcdn.net/afro.mp3","artist":{"id":901,"name":"Fela Tribute Band"},"album":{"id":401,"title":"Lagos Nights","cover_big":"https://img.dzcdn.net/afro.jpg"}}]}"""
                "api.deezer.com/track/77701" in url -> """{"id":77701,"title":"Afro Groove 77","release_date":"2022-05-01","preview":"https://cdnt-preview.dzcdn.net/afro.mp3","album":{"id":401,"title":"Lagos Nights","cover_big":"https://img.dzcdn.net/afro.jpg"}}"""
                "api.deezer.com/album/401" in url -> """{"id":401,"title":"Lagos Nights","label":"Lagos Sound","release_date":"2022-05-01","genres":{"data":[{"name":"Afrobeat"}]}}"""
                "api.song.link" in url -> """{"linksByPlatform":{"youtubeMusic":{"url":"https://music.youtube.com/watch?v=ZzYyXx12345"}}}"""
                else -> """{"data":[]}"""
            }
        }
        val online = makeEngine(net = net)
        val w = online.tossRandomWildcard()
        assertNotNull(w); w!!
        assertEquals("wildcard", w.slot)
        assertEquals("random", w.laneLabel)
        assertTrue(w.matchLabel.startsWith("Random · "))
        assertEquals("Afro Groove 77", w.title)
        assertEquals("https://img.dzcdn.net/afro.jpg", w.artworkUrl)
        assertEquals("https://cdnt-preview.dzcdn.net/afro.mp3", w.previewUrl)
        assertEquals("ZzYyXx12345", w.videoId)

        // Offline fallback picks a distant local candidate cleanly
        val offline = makeEngine(net = null)
        val ow = offline.tossRandomWildcard()
        assertNotNull(ow); ow!!
        assertEquals("wildcard", ow.slot)
        assertEquals("random", ow.laneLabel)
    }
}
