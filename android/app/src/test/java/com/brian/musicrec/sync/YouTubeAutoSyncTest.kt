package com.brian.musicrec.sync

import com.brian.musicrec.core.engine.InMemoryEngineStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAutoSyncTest {

    /** In-memory fake of the user's YouTube account. */
    private class FakeYouTube(
        val liked: MutableSet<String> = HashSet(),
        val playlists: MutableMap<String, MutableMap<String, String>> = HashMap(),
        var failWith: Int? = null,
    ) : YouTubeAutoSync.Api {
        var writes = 0
        private var seq = 0
        override fun getRatings(videoIds: List<String>) = videoIds.associateWith { if (it in liked) "like" else "none" }
        override fun rate(videoId: String, rating: String): Int {
            failWith?.let { return it }
            writes++
            if (rating == "like") liked += videoId else liked -= videoId
            return 204
        }
        override fun listPlaylistItems(playlistId: String) = playlists[playlistId]?.toMap()
        override fun insertPlaylistItem(playlistId: String, videoId: String): Int {
            failWith?.let { return it }
            writes++
            playlists.getValue(playlistId)[videoId] = "item${seq++}"
            return 200
        }
        override fun deletePlaylistItem(playlistItemId: String): Int {
            writes++
            playlists.values.forEach { m -> m.entries.removeIf { it.value == playlistItemId } }
            return 204
        }
        override fun createPlaylist(title: String): String {
            writes++
            val id = "PL${seq++}"
            playlists[id] = LinkedHashMap()
            return id
        }
    }

    private val now = 1_800_000_000.0
    private fun vid(c: Char) = c.toString().repeat(11)

    @Test
    fun likes_addedOnce_andPreexistingLikesAreNeverRemoved() {
        val store = InMemoryEngineStore()
        val yt = FakeYouTube(liked = mutableSetOf(vid('p')))
        val r1 = YouTubeAutoSync.run(yt, store, setOf(vid('a'), vid('p')), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(1, r1.likedAdded)
        assertEquals(setOf(vid('a'), vid('p')), yt.liked)
        assertEquals(YouTubeAutoSync.MARK_PREEXISTING, store.meta(YouTubeExporter.ledgerKeyLiked(vid('p'))))

        // Second pass: nothing to do, no writes.
        val writes = yt.writes
        val r2 = YouTubeAutoSync.run(yt, store, setOf(vid('a'), vid('p')), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(0, r2.changed)
        assertEquals(writes, yt.writes)

        // User demotes both in the app: only the one Music Finder liked is un-liked.
        val r3 = YouTubeAutoSync.run(yt, store, emptySet(), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(1, r3.likedRemoved)
        assertEquals(setOf(vid('p')), yt.liked)

        // Re-loved later: liked again.
        val r4 = YouTubeAutoSync.run(yt, store, setOf(vid('a')), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(1, r4.likedAdded)
        assertTrue(vid('a') in yt.liked)
    }

    @Test
    fun unlikedOnYouTube_isNotReAdded() {
        val store = InMemoryEngineStore()
        val yt = FakeYouTube()
        YouTubeAutoSync.run(yt, store, setOf(vid('a')), emptyList(), { _, _ -> }, nowSec = now)
        yt.liked.clear() // user un-likes it in YouTube Music
        val r = YouTubeAutoSync.run(yt, store, setOf(vid('a')), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(0, r.likedAdded)
        assertFalse(vid('a') in yt.liked)
    }

    @Test
    fun playlist_createdLinkedFilledAndRemovalsMirrored() {
        val store = InMemoryEngineStore()
        val yt = FakeYouTube()
        val links = HashMap<String, String>()
        val pl = YouTubeAutoSync.LocalPlaylist("friends", "Friends · Music Finder", "", setOf(vid('a'), vid('b')), setOf(vid('a'), vid('b')))
        val r1 = YouTubeAutoSync.run(yt, store, emptySet(), listOf(pl), { b, y -> links[b] = y }, nowSec = now)
        assertEquals(1, r1.playlistsCreated)
        assertEquals(2, r1.playlistAdded)
        val ytId = links.getValue("friends")
        assertEquals(setOf(vid('a'), vid('b')), yt.playlists.getValue(ytId).keys)

        // Song the user added on YouTube themselves stays; 'b' removed in app goes.
        yt.playlists.getValue(ytId)[vid('z')] = "manual"
        val pl2 = pl.copy(ytPlaylistId = ytId, videoIds = setOf(vid('a')))
        val r2 = YouTubeAutoSync.run(yt, store, emptySet(), listOf(pl2), { _, _ -> }, nowSec = now)
        assertEquals(1, r2.playlistRemoved)
        assertEquals(setOf(vid('a'), vid('z')), yt.playlists.getValue(ytId).keys)
    }

    @Test
    fun emptyUnlinkedPlaylist_isNotCreated() {
        val yt = FakeYouTube()
        val r = YouTubeAutoSync.run(yt, InMemoryEngineStore(), emptySet(),
            listOf(YouTubeAutoSync.LocalPlaylist("pl_1", "Empty", "", emptySet(), emptySet())), { _, _ -> }, nowSec = now)
        assertEquals(0, r.playlistsCreated)
        assertTrue(yt.playlists.isEmpty())
    }

    @Test
    fun legacyManualExportStamps_onForeignSongs_areProtected() {
        val store = InMemoryEngineStore()
        // Old manual export stamped a song that was already in the linked YT playlist.
        store.setMeta(YouTubeExporter.ledgerKeyPlaylist("PLX", vid('f')), "1700000000")
        val yt = FakeYouTube(playlists = mutableMapOf("PLX" to mutableMapOf(vid('f') to "i1")))
        val pl = YouTubeAutoSync.LocalPlaylist("pl_1", "Mine", "PLX", setOf(vid('a')), setOf(vid('a')))
        val r = YouTubeAutoSync.run(yt, store, emptySet(), listOf(pl), { _, _ -> }, nowSec = now)
        assertEquals(0, r.playlistRemoved)
        assertTrue(vid('f') in yt.playlists.getValue("PLX"))
    }

    @Test
    fun quotaAndDailyCap_stopCleanly() {
        val store = InMemoryEngineStore()
        store.setMeta("yt_writes_day:${(now / 86400.0).toLong()}", (YouTubeExporter.DAILY_WRITE_CAP - 1).toString())
        val yt = FakeYouTube()
        val r = YouTubeAutoSync.run(yt, store, setOf(vid('a'), vid('b')), emptyList(), { _, _ -> }, nowSec = now)
        assertEquals(1, r.likedAdded)
        assertTrue(r.quotaStopped)

        val store2 = InMemoryEngineStore()
        val r2 = YouTubeAutoSync.run(FakeYouTube(failWith = 403), store2, setOf(vid('a')), emptyList(), { _, _ -> }, nowSec = now)
        assertTrue(r2.quotaStopped)
        // Not marked, so it is retried next time.
        assertFalse(YouTubeAutoSync.isAdded(store2.meta(YouTubeExporter.ledgerKeyLiked(vid('a')))))
    }

    @Test
    fun expiredToken_reportsAuthFailure() {
        val r = YouTubeAutoSync.run(FakeYouTube(failWith = 401), InMemoryEngineStore(), setOf(vid('a')), emptyList(), { _, _ -> }, nowSec = now)
        assertTrue(r.authFailed)
    }
}
