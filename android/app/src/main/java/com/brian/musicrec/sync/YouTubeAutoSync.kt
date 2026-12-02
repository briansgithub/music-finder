package com.brian.musicrec.sync

import com.brian.musicrec.core.engine.EngineStore

/**
 * Automatic one-way mirror of Music Finder → YouTube / YouTube Music, built only on official
 * YouTube Data API v3 calls.
 *
 *  - Loves (and optionally Likes) → YouTube "Liked videos" / YouTube Music "Liked Music".
 *  - Friends + each custom vibe playlist → its own linked YouTube playlist (created private on
 *    first sync if the playlist isn't linked yet).
 *  - Un-rating / removing a song in Music Finder removes it on YouTube, but ONLY when Music Finder
 *    itself put it there. Anything that was already on YouTube is never touched.
 *  - Songs removed on the YouTube side are not re-added (YouTube-side edits win).
 *
 * The planning here is pure (an [Api] and an [EngineStore] for the ledger) so it can be unit tested.
 *
 * Ledger values (synced across devices through the `yt_pushed:*` meta rows):
 *  - digits   → added by Music Finder (may be removed again by Music Finder)
 *  - `yt`     → was already on YouTube before Music Finder looked (never removed)
 *  - `x`      → YouTube refused this video (deleted/private); not retried
 *  - `-`      → Music Finder removed it again (or it vanished); eligible to be added again
 */
object YouTubeAutoSync {

    const val MARK_PREEXISTING = "yt"
    const val MARK_FAILED = "x"
    const val MARK_REMOVED = "-"

    interface Api {
        /** videos.getRating for up to 50 ids → videoId → "like" | "dislike" | "none". */
        fun getRatings(videoIds: List<String>): Map<String, String>
        /** videos.rate; returns HTTP status code. rating = "like" | "none". */
        fun rate(videoId: String, rating: String): Int
        /** playlistItems.list → videoId → playlistItemId, or null if the playlist no longer exists. */
        fun listPlaylistItems(playlistId: String): Map<String, String>?
        fun insertPlaylistItem(playlistId: String, videoId: String): Int
        fun deletePlaylistItem(playlistItemId: String): Int
        /** playlists.insert (private); returns the new playlist id. */
        fun createPlaylist(title: String): String
    }

    data class LocalPlaylist(
        val bucketId: String,
        val title: String,
        val ytPlaylistId: String,
        /** Video ids currently in this Music Finder playlist (positive entries). */
        val videoIds: Set<String>,
        /** Every video id that has ever had an entry in this Music Finder playlist. */
        val historyVideoIds: Set<String>,
    )

    data class Report(
        val likedAdded: Int = 0,
        val likedRemoved: Int = 0,
        val playlistAdded: Int = 0,
        val playlistRemoved: Int = 0,
        val playlistsCreated: Int = 0,
        val unresolved: Int = 0,
        val quotaStopped: Boolean = false,
        val authFailed: Boolean = false,
        val errors: List<String> = emptyList(),
    ) {
        val changed: Int get() = likedAdded + likedRemoved + playlistAdded + playlistRemoved + playlistsCreated

        override fun toString(): String = buildString {
            val parts = ArrayList<String>()
            if (likedAdded > 0) parts += "+$likedAdded Liked Music"
            if (likedRemoved > 0) parts += "−$likedRemoved Liked Music"
            if (playlistsCreated > 0) parts += "$playlistsCreated new YT playlist(s)"
            if (playlistAdded > 0) parts += "+$playlistAdded to playlists"
            if (playlistRemoved > 0) parts += "−$playlistRemoved from playlists"
            if (unresolved > 0) parts += "$unresolved waiting for a YouTube match"
            if (quotaStopped) parts += "daily YouTube limit reached, continues tomorrow"
            if (authFailed) parts += "YouTube sign-in expired, reconnect in Settings"
            parts += errors
            append(if (parts.isEmpty()) "Up to date with YouTube" else parts.joinToString(" · "))
        }
    }

    fun isAdded(v: String?): Boolean = !v.isNullOrEmpty() && v != MARK_REMOVED
    fun isRemovableByUs(v: String?): Boolean = !v.isNullOrEmpty() && v.all { it.isDigit() }

    /** Thrown by [Api] implementations for an unexpected HTTP status. */
    class HttpError(val code: Int, message: String) : Exception(message)

    private class Stop(val quota: Boolean, val auth: Boolean) : Exception()

    private fun check(code: Int) {
        if (code == 401) throw Stop(quota = false, auth = true)
        if (code == 403 || code == 429) throw Stop(quota = true, auth = false)
    }

    /**
     * Run one sync pass. [desiredLiked]: video ids that should be in Liked Music.
     * [playlists]: local playlists to mirror (empty if playlist sync is off).
     * [linkPlaylist] is called when a YouTube playlist gets created for a bucket.
     */
    fun run(
        api: Api,
        store: EngineStore,
        desiredLiked: Set<String>,
        playlists: List<LocalPlaylist>,
        linkPlaylist: (bucketId: String, ytPlaylistId: String) -> Unit,
        unresolved: Int = 0,
        nowSec: Double = System.currentTimeMillis() / 1000.0,
    ): Report {
        val stamp = nowSec.toLong().toString()
        var likedAdded = 0
        var likedRemoved = 0
        var plAdded = 0
        var plRemoved = 0
        var plCreated = 0
        val errors = ArrayList<String>()

        fun canWrite() = YouTubeExporter.writesRemainingToday(store, nowSec) > 0
        fun wrote() = YouTubeExporter.recordWrite(store, nowSec)

        try {
            // ---------- Liked Music ----------
            val likedLedger = store.metaWithPrefix("yt_pushed:liked:")
                .mapKeys { it.key.removePrefix("yt_pushed:liked:") }
            val toAdd = desiredLiked.filter { !isAdded(likedLedger[it]) }
            val toRemove = likedLedger.filter { (vid, v) -> isRemovableByUs(v) && vid !in desiredLiked }.keys.toList()
            val remote = HashMap<String, String>()
            (toAdd + toRemove).distinct().chunked(50).forEach { remote.putAll(api.getRatings(it)) }

            for (vid in toAdd) {
                val key = YouTubeExporter.ledgerKeyLiked(vid)
                if (remote[vid] == "like") { store.setMeta(key, MARK_PREEXISTING); continue }
                if (!canWrite()) throw Stop(quota = true, auth = false)
                val code = api.rate(vid, "like")
                check(code)
                wrote()
                if (code in 200..299) { store.setMeta(key, stamp); likedAdded++ }
                else store.setMeta(key, MARK_FAILED)
            }
            for (vid in toRemove) {
                val key = YouTubeExporter.ledgerKeyLiked(vid)
                if (remote[vid] != "like") { store.setMeta(key, MARK_REMOVED); continue }
                if (!canWrite()) throw Stop(quota = true, auth = false)
                val code = api.rate(vid, "none")
                check(code)
                wrote()
                if (code in 200..299) likedRemoved++
                store.setMeta(key, MARK_REMOVED)
            }

            // ---------- Playlists ----------
            for (pl in playlists) {
                var ytId = pl.ytPlaylistId
                if (ytId.isBlank()) {
                    if (pl.videoIds.isEmpty()) continue
                    if (!canWrite()) throw Stop(quota = true, auth = false)
                    ytId = api.createPlaylist(pl.title)
                    wrote()
                    linkPlaylist(pl.bucketId, ytId)
                    plCreated++
                }
                val prefix = "yt_pushed:pl:$ytId:"

                // One-time safety migration: older manual exports stamped songs that were already in a
                // linked YouTube playlist as if Music Finder had added them. Relabel anything this
                // Music Finder playlist never contained so auto-sync can never delete it.
                val migKey = "yt_autosync_migrated:$ytId"
                if (store.meta(migKey) == null) {
                    for ((k, v) in store.metaWithPrefix(prefix)) {
                        if (isRemovableByUs(v) && k.removePrefix(prefix) !in pl.historyVideoIds) {
                            store.setMeta(k, MARK_PREEXISTING)
                        }
                    }
                    store.setMeta(migKey, stamp)
                }

                val ledger = store.metaWithPrefix(prefix).mapKeys { it.key.removePrefix(prefix) }
                val adds = pl.videoIds.filter { !isAdded(ledger[it]) }
                val removes = ledger.filter { (vid, v) -> isRemovableByUs(v) && vid !in pl.videoIds }.keys
                if (adds.isEmpty() && removes.isEmpty()) continue

                val items = api.listPlaylistItems(ytId)
                if (items == null) {
                    errors += "YouTube playlist for “${pl.title}” was deleted on YouTube; relink it in Settings"
                    continue
                }
                for (vid in adds) {
                    val key = prefix + vid
                    if (vid in items) { store.setMeta(key, MARK_PREEXISTING); continue }
                    if (!canWrite()) throw Stop(quota = true, auth = false)
                    val code = api.insertPlaylistItem(ytId, vid)
                    check(code)
                    wrote()
                    when {
                        code in 200..299 -> { store.setMeta(key, stamp); plAdded++ }
                        code == 409 -> store.setMeta(key, MARK_PREEXISTING)
                        else -> store.setMeta(key, MARK_FAILED)
                    }
                }
                for (vid in removes) {
                    val key = prefix + vid
                    val itemId = items[vid]
                    if (itemId == null) { store.setMeta(key, MARK_REMOVED); continue }
                    if (!canWrite()) throw Stop(quota = true, auth = false)
                    val code = api.deletePlaylistItem(itemId)
                    check(code)
                    wrote()
                    if (code in 200..299) plRemoved++
                    store.setMeta(key, MARK_REMOVED)
                }
            }
        } catch (s: Stop) {
            return Report(likedAdded, likedRemoved, plAdded, plRemoved, plCreated, unresolved,
                quotaStopped = s.quota, authFailed = s.auth, errors = errors)
        } catch (e: HttpError) {
            val quota = e.code == 403 || e.code == 429
            val auth = e.code == 401
            if (!quota && !auth) errors += "YouTube error ${e.code}"
            return Report(likedAdded, likedRemoved, plAdded, plRemoved, plCreated, unresolved,
                quotaStopped = quota, authFailed = auth, errors = errors)
        }
        return Report(likedAdded, likedRemoved, plAdded, plRemoved, plCreated, unresolved, errors = errors)
    }
}
