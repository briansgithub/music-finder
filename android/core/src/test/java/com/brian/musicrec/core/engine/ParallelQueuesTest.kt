package com.brian.musicrec.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.random.Random

/** Tests for dual parallel queues, per-host RequestQueue locking, direct album enrichment, and unconstrained fast wildcards. */
class ParallelQueuesTest {
    private val bundle = GZIPInputStream(File("src/main/assets/seed/musicfinder_seed.json.gz").inputStream()).bufferedReader().readText()

    private fun makeEngine(
        store: InMemoryEngineStore = InMemoryEngineStore(),
        net: NetFetcher? = null,
        today: LocalDate = LocalDate.of(2026, 12, 16),
    ): LocalEngine {
        var now = 1_800_000_000.0
        return LocalEngine(
            store,
            net = net,
            allowNetworkResolve = { net != null },
            random = Random(23),
            clock = { now += 1.0; now },
            today = { today },
        ).also { it.importText(bundle) }
    }

    @Test
    fun requestQueue_perHostLocks_slowOdesliDoesNotBlockDeezer() {
        val store = InMemoryEngineStore()
        val odesliEntered = CountDownLatch(1)
        val releaseOdesli = CountDownLatch(1)
        val deezerDone = CountDownLatch(1)
        val deezerBody = AtomicReference<String?>(null)

        val net = NetFetcher { url, _ ->
            when {
                "api.song.link" in url -> {
                    odesliEntered.countDown()
                    assertTrue("Odesli thread should be released after Deezer finishes", releaseOdesli.await(5, TimeUnit.SECONDS))
                    """{"linksByPlatform":{}}"""
                }
                "api.deezer.com" in url -> """{"data":[{"id":1}]}"""
                else -> "{}"
            }
        }
        val rq = RequestQueue(store, net, clock = { 1_800_000_000.0 }, sleeper = {})

        val tOdesli = Thread {
            rq.get("https://api.song.link/v1-alpha.1/links?url=https://www.deezer.com/track/1")
        }.apply { start() }
        assertTrue("Odesli request should have started", odesliEntered.await(3, TimeUnit.SECONDS))

        val tDeezer = Thread {
            deezerBody.set(rq.get("https://api.deezer.com/search/track?q=jazz&limit=5"))
            deezerDone.countDown()
        }.apply { start() }

        assertTrue(
            "Deezer request must complete without waiting on blocked api.song.link host",
            deezerDone.await(3, TimeUnit.SECONDS),
        )
        assertNotNull(deezerBody.get())
        releaseOdesli.countDown()
        tOdesli.join(3_000)
        tDeezer.join(3_000)
    }

    @Test
    fun metadataEnricher_skipsTrackEndpoint_whenAlbumIdArtworkAndFreshPreviewExist() {
        val store = InMemoryEngineStore()
        val calls = CopyOnWriteArrayList<String>()
        val net = NetFetcher { url, _ ->
            calls += url
            when {
                "api.deezer.com/album/555" in url ->
                    """{"id":555,"release_date":"2024-03-15","label":"Blue Horizon","cover_big":"https://img.dzcdn.net/555.jpg","genres":{"data":[{"name":"Bossa Nova"}]}}"""
                else -> "{}"
            }
        }
        val rq = RequestQueue(store, net, clock = { 1_800_000_000.0 }, sleeper = {})
        val enricher = MetadataEnricher(store, rq)
        val cand = Candidate(
            artist = "Nova Trio",
            title = "Rio Breeze",
            album = "Coastal",
            previewUrl = "https://cdnt-preview.dzcdn.net/rio.mp3?hdnea=exp=2900000000~hmac=ok",
            externalIds = linkedMapOf(
                "deezer_track" to "999",
                "deezer_album" to "555",
                "artwork_url" to "https://img.dzcdn.net/rio.jpg",
            ),
        )
        val changed = enricher.enrichCandidate(cand)
        assertTrue(changed)
        assertTrue("Should enrich tags from album", "bossa nova" in cand.tags)
        assertEquals("2024-03-15", cand.releaseDate)
        assertEquals("Blue Horizon", cand.externalIds["label"])
        assertTrue("Must call /album/555", calls.any { "api.deezer.com/album/555" in it })
        assertFalse("Must NOT call redundant /track/999", calls.any { "api.deezer.com/track/999" in it })
    }

    @Test
    fun unconstrainedFastWildcard_ignoresFeedCriteria_skipsSyncVideoResolve_andKeepsPersonalPrefetchValid() {
        val calls = CopyOnWriteArrayList<String>()
        val net = NetFetcher { url, _ ->
            calls += url
            when {
                "api.deezer.com/search/track" in url ->
                    """{"data":[{"id":8801,"title":"Sahara Pulse","rank":200000,"preview":"https://cdnt-preview.dzcdn.net/sahara.mp3?hdnea=exp=2900000000~hmac=ok","artist":{"id":901,"name":"Desert Caravan"},"album":{"id":601,"title":"Dunes","cover_big":"https://img.dzcdn.net/dunes.jpg"}}]}"""
                "api.deezer.com/album/601" in url ->
                    """{"id":601,"release_date":"2019-06-01","label":"Nomad","genres":{"data":[{"name":"Afrobeat"}]}}"""
                "api.song.link" in url ->
                    """{"linksByPlatform":{"youtubeMusic":{"url":"https://music.youtube.com/watch?v=ShouldNotBeCalled"}}}"""
                else -> """{"data":[]}"""
            }
        }
        val engine = makeEngine(net = net)
        // Tune the active feed to something strict that Sahara Pulse (2019 Afrobeat) does NOT match.
        val strictCriteria = RecommendationCriteria(
            genres = setOf("classical"),
            genreStrength = CriterionStrength.MUST_MATCH,
            releaseWindow = ReleaseWindow.DAYS_30,
            releaseStrength = CriterionStrength.MUST_MATCH,
        )
        assertTrue(engine.saveRecommendationCriteria(engine.activeScope, strictCriteria))

        // Prepare unconstrained fast wildcard (no synchronous Odesli/MB video lookup)
        val wild = engine.prepareWildcard(resolveVideoOnline = false, unconstrained = true)
        assertNotNull("Unconstrained wildcard must ignore strict feed criteria", wild)
        wild!!
        assertTrue(wild.unconstrained)
        assertEquals("Sahara Pulse", wild.rec.title)
        assertEquals("Video resolve should be deferred", "", wild.rec.videoId)
        assertFalse("Must not hit Odesli synchronously", calls.any { "api.song.link" in it })
        assertFalse("Must not hit MusicBrainz synchronously", calls.any { "musicbrainz.org" in it })
        assertFalse("Must not hit redundant /track/8801", calls.any { "api.deezer.com/track/8801" in it })

        // Reset criteria so Personal queue can prefetch a card, then serve unconstrained wildcard
        assertTrue(engine.saveRecommendationCriteria(engine.activeScope, RecommendationCriteria()))
        engine.next()
        val personalPrefetched = engine.prefetchQueued(count = 1, videoWaitMs = 0L).single()
        assertNull(engine.prefetchInvalidReason(personalPrefetched))

        // Serving the unconstrained wildcard must succeed across criteria change AND NOT invalidate personal queue
        val servedWild = engine.servePreparedWildcard(wild)
        assertNotNull(servedWild)
        assertEquals("Sahara Pulse", servedWild!!.title)
        assertNull(
            "Unconstrained wildcard must NOT invalidate personal prefetched queue",
            engine.prefetchInvalidReason(personalPrefetched),
        )

        // Auto-skipped artists must still be rejected by unconstrained wildcards
        val wild2 = engine.prepareWildcard(resolveVideoOnline = false, unconstrained = true)
        if (wild2 != null) {
            repeat(3) { i -> engine.rate(wild2.rec.artist, "Skipped Track $i", "skip") }
            assertNull("Auto-skipped artist must still be blocked", engine.servePreparedWildcard(wild2))
        }
    }

    @Test
    fun prefetchQueued_returnsThreeDistinctSpacedCards_andSucceedsSequentiallyInGlobalAndBucketScope() {
        val store = InMemoryEngineStore()
        val engine = makeEngine(store)
        val first = engine.next()!!
        val logsBefore = store.logCount()

        val queued = engine.prefetchQueued(count = 3, videoWaitMs = 0L)
        assertEquals(3, queued.size)
        assertEquals("prefetchQueued must have zero side effects", logsBefore, store.logCount())
        assertEquals(3, queued.map { it.key }.distinct().size)
        assertEquals(3, queued.map { Affinity.artistKey(it.rec.artist) }.distinct().size)

        // Advance sequentially through all 3 pre-queued cards in Global scope without misses
        var cur = first
        for (p in queued) {
            engine.rateInActiveScope(cur, "skip")
            val shown = engine.showPrefetched(p)
            assertTrue("Expected queued prefetch hit, got miss: ${shown.reason}", shown.usedPrefetch)
            assertEquals(p.key, normalizeKey(shown.rec!!.artist, shown.rec!!.title))
            cur = shown.rec!!
        }

        // Now switch to a custom playlist Bucket scope and verify rateInActiveScope + showPrefetched hits!
        val playlist = engine.createPlaylist("Focus")
        engine.activeScope = LocalEngine.FeedScope.Bucket(playlist.id)
        val bucketFirst = engine.next()!!
        val bucketQueue = engine.prefetchQueued(count = 3, videoWaitMs = 0L)
        assertEquals(3, bucketQueue.size)

        var bCur = bucketFirst
        for (p in bucketQueue) {
            engine.rateInActiveScope(bCur, "like")
            val shown = engine.showPrefetched(p)
            assertTrue("Expected playlist bucket prefetch hit, got miss: ${shown.reason}", shown.usedPrefetch)
            assertEquals(p.key, normalizeKey(shown.rec!!.artist, shown.rec!!.title))
            bCur = shown.rec!!
        }
    }
}
