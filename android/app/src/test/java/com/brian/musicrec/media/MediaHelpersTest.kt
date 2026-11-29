package com.brian.musicrec.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MediaHelpersTest {
    @Test fun previewPlayer_blocksAllYoutubeUrls_allowsLegalPreviews() {
        assertTrue(PreviewPlayer.isAllowedPreviewUrl("https://cdnt-preview.dzcdn.net/api/1/1/abc.mp3"))
        assertTrue(PreviewPlayer.isAllowedPreviewUrl("https://audio-ssl.itunes.apple.com/itunes-assets/abc.m4a"))
        assertFalse(PreviewPlayer.isAllowedPreviewUrl("https://www.youtube.com/watch?v=AbCdEfGhIjK"))
        assertFalse(PreviewPlayer.isAllowedPreviewUrl("https://music.youtube.com/watch?v=AbCdEfGhIjK"))
        assertFalse(PreviewPlayer.isAllowedPreviewUrl("https://youtu.be/AbCdEfGhIjK"))
        assertFalse(PreviewPlayer.isAllowedPreviewUrl("https://rr1---sn-abc.googlevideo.com/videoplayback"))
        assertFalse(PreviewPlayer.isAllowedPreviewUrl(""))
    }

    @Test fun previewPlayer_seekAndTimeFormatting() {
        assertEquals(0, PreviewPlayer.clampSeekMs(-0.2f, 30_000))
        assertEquals(15_000, PreviewPlayer.clampSeekMs(0.5f, 30_000))
        assertEquals(30_000, PreviewPlayer.clampSeekMs(1.5f, 30_000))
        assertEquals("0:00", PreviewPlayer.formatTimeMs(0))
        assertEquals("0:12", PreviewPlayer.formatTimeMs(12_100))
        assertEquals("0:30", PreviewPlayer.formatTimeMs(29_900))
        assertEquals("1:05", PreviewPlayer.formatTimeMs(65_000))
    }

    @Test fun previewCache_downloadsOnce_blocksYoutube_andEvictsLru() {
        val dir = Files.createTempDirectory("mf-preview-cache").toFile()
        try {
            var calls = 0
            val payload = ByteArray(2048) { (it % 127).toByte() }
            val cache = PreviewCache(dir, maxFiles = 2) { calls++; payload }

            // Blocks YouTube URLs completely without calling fetcher
            assertNull(cache.getOrFetch("yt::song", "https://www.youtube.com/watch?v=AbCdEfGhIjK"))
            assertEquals(0, calls)

            // Downloads and caches legal preview once
            val f1 = cache.getOrFetch("k1", "https://cdnt-preview.dzcdn.net/1.mp3")
            assertNotNull(f1)
            assertEquals(1, calls)
            assertNotNull(cache.getOrFetch("k1", "https://cdnt-preview.dzcdn.net/1.mp3"))
            assertEquals(1, calls)

            Thread.sleep(15)
            assertNotNull(cache.getOrFetch("k2", "https://cdnt-preview.dzcdn.net/2.mp3"))
            Thread.sleep(15)
            // Touch k1 so k2 is oldest, then insert k3 -> k2 evicted
            assertNotNull(cache.get("k1"))
            Thread.sleep(15)
            assertNotNull(cache.getOrFetch("k3", "https://cdnt-preview.dzcdn.net/3.mp3"))
            assertNotNull(cache.get("k1"))
            assertNotNull(cache.get("k3"))
            assertNull(cache.get("k2"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun shareParser_extractsVideoIdAndArtistTitle() {
        val p1 = ShareParser.parseSync("Perturbator - Future Club https://music.youtube.com/watch?v=AbCdEfGhIjK&si=xyz", fetchOembed = false)
        assertNotNull(p1); p1!!
        assertEquals("AbCdEfGhIjK", p1.videoId)
        assertEquals("Perturbator", p1.artist)
        assertEquals("Future Club", p1.title)

        val p2 = ShareParser.parseSync("Check out \"The Kingdom\" by LukHash https://youtu.be/1234567890A", fetchOembed = false)
        assertNotNull(p2); p2!!
        assertEquals("1234567890A", p2.videoId)
        assertEquals("LukHash", p2.artist)
        assertEquals("The Kingdom", p2.title)
    }
}
