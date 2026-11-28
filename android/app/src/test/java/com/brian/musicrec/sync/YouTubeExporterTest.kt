package com.brian.musicrec.sync

import com.brian.musicrec.core.Recommendation
import com.brian.musicrec.core.engine.InMemoryEngineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeExporterTest {

    @Test
    fun buildTempPlaylistUrls_dedupesAndChunksAt50() {
        val ids = (1..60).map { i -> "vid%08d".format(i) } + listOf("vid00000001", "not-valid")
        val urls = YouTubeExporter.buildTempPlaylistUrls(ids, chunkSize = 50)
        assertEquals(2, urls.size)
        assertTrue(urls[0].startsWith("https://www.youtube.com/watch_videos?video_ids="))
        assertEquals(50, urls[0].substringAfter("video_ids=").split(",").size)
        assertEquals(10, urls[1].substringAfter("video_ids=").split(",").size)
    }

    @Test
    fun computePushPlan_deduplicatesAgainstLedgerAndSeparatesMissing() {
        val store = InMemoryEngineStore()
        store.setMeta(YouTubeExporter.ledgerKeyLiked("aaaaaaaaaaa"), "1700000000")
        store.setMeta(YouTubeExporter.ledgerKeyPlaylist("PL_1", "aaaaaaaaaaa"), "1700000000")

        val tracks = listOf(
            Recommendation(artist = "A", title = "Already Synced", videoId = "aaaaaaaaaaa"),
            Recommendation(artist = "B", title = "Ready To Push", videoId = "bbbbbbbbbbb"),
            Recommendation(artist = "B", title = "Dup Video", videoId = "bbbbbbbbbbb"),
            Recommendation(artist = "C", title = "Missing Video", videoId = ""),
        )
        val plan = YouTubeExporter.computePushPlan(store, tracks, pushToLiked = true, targetPlaylistId = "PL_1")
        assertEquals(1, plan.alreadyPushedCount)
        assertEquals(1, plan.readyToPush.size)
        assertEquals("bbbbbbbbbbb", plan.readyToPush.first().videoId)
        assertEquals(1, plan.missingVideoId.size)
    }

    @Test
    fun dailyWriteCap_reportsRemainingCleanly() {
        val store = InMemoryEngineStore()
        val now = 1_700_000_000.0
        assertEquals(YouTubeExporter.DAILY_WRITE_CAP, YouTubeExporter.writesRemainingToday(store, now))
        store.setMeta("yt_writes_day:${(now / 86400.0).toLong()}", "145")
        assertEquals(5, YouTubeExporter.writesRemainingToday(store, now))
    }
}
