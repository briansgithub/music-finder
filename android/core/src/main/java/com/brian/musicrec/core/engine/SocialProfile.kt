package com.brian.musicrec.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Future-proof Social Profile exchange format (`format = "musicfinder-profile-share"`, v1).
 *
 * Works today with zero cloud server (share via file / Nearby Share / Drive link) and maps
 * 1:1 onto the future cloud social transport (`social_peers` + `buckets(owner_id = peer_id)`).
 *
 * Privacy guarantee: exports ONLY positive (Love / Like) tracks and chosen playlists — never
 * dislikes, skips, private settings, or OAuth tokens.
 */
object SocialProfile {
    const val FORMAT = "musicfinder-profile-share"
    const val SCHEMA_VERSION = 1
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ImportSummary(
        val peerId: String,
        val displayName: String,
        val bucketsImported: Int,
        val tracksImported: Int,
        val candidatesAdded: Int,
    ) {
        override fun toString(): String =
            "Imported $displayName: $tracksImported tracks across $bucketsImported playlist(s)"
    }

    fun isSocialProfile(text: String): Boolean = runCatching {
        JsonCodec.str(json.parseToJsonElement(text).jsonObject, "format") == FORMAT
    }.getOrDefault(false)

    /** Stable local peer ID for this user (persisted in meta so re-shares update cleanly on friends' devices). */
    fun selfPeerId(store: EngineStore): String {
        store.meta("social_self_peer_id")?.takeIf { it.isNotBlank() }?.let { return it }
        val fresh = "peer_" + UUID.randomUUID().toString().replace("-", "").take(12)
        store.setMeta("social_self_peer_id", fresh)
        return fresh
    }

    /** Export a portable, privacy-safe share bundle of the user's Loved/Liked tracks and/or selected playlists. */
    fun export(
        store: EngineStore,
        displayName: String,
        bucketIds: List<String>? = null,
        includeGlobalLikes: Boolean = true,
        now: Double,
    ): String {
        val peerId = selfPeerId(store)
        val cleanName = displayName.trim().ifEmpty { "Music Finder Friend" }
        val resolves = store.allResolves(5000).associateBy { it.key }
        val corrections = store.allCorrections().associateBy { it.key }

        fun bestVideoId(key: String, fallback: String = ""): String =
            corrections[key]?.videoId?.takeIf { it.length == 11 }
                ?: fallback.takeIf { it.length == 11 }
                ?: resolves[key]?.videoId?.takeIf { it.length == 11 }
                ?: store.seedVideoId(key)?.takeIf { it.length == 11 }
                ?: ""

        fun tagsForKey(key: String, cand: Candidate?): List<String> =
            cand?.tags?.takeIf { it.isNotEmpty() }
                ?: store.meta("feat:$key")?.split('\u0001')
                    ?.filter { it.startsWith("tag:") }?.map { it.removePrefix("tag:") }
                ?: emptyList()

        val playlistsArr = buildJsonArray {
            if (includeGlobalLikes) {
                val seen = HashSet<String>()
                val positiveTracks = ArrayList<JsonObject>()
                for (r in store.ratings(10_000)) {
                    if (!seen.add(r.key)) continue
                    if (r.rating != "love" && r.rating != "like") continue
                    val cand = store.candidateByKey(r.key)
                    val tags = tagsForKey(r.key, cand)
                    positiveTracks += buildJsonObject {
                        put("key", r.key); put("artist", r.artist); put("title", r.title)
                        put("rating", r.rating); put("album", cand?.album ?: "")
                        put("release_date", cand?.releaseDate ?: "")
                        put("video_id", bestVideoId(r.key))
                        put("artwork_url", cand?.externalIds?.get("artwork_url") ?: "")
                        put("preview_url", cand?.previewUrl ?: "")
                        put("tags", JsonArray(tags.take(8).map { JsonPrimitive(it) }))
                    }
                    if (positiveTracks.size >= 500) break
                }
                if (positiveTracks.isNotEmpty()) {
                    add(buildJsonObject {
                        put("slug", "liked_music")
                        put("name", "$cleanName's Liked Music")
                        put("emoji", "🎧")
                        put("tracks", JsonArray(positiveTracks))
                    })
                }
            }

            val allBuckets = store.buckets(includeArchived = false).filter { it.ownerId == "self" }
            val chosen = if (bucketIds == null) allBuckets else allBuckets.filter { it.id in bucketIds }
            for (b in chosen) {
                val latest = LinkedHashMap<String, BucketEntryRow>()
                for (e in store.bucketEntries(b.id)) latest[e.key] = e
                val pos = latest.values.filter { it.rating == "love" || it.rating == "like" }
                if (pos.isEmpty()) continue
                add(buildJsonObject {
                    put("slug", b.id)
                    put("name", b.name)
                    put("emoji", b.emoji.ifEmpty { "🎵" })
                    put("tracks", buildJsonArray {
                        pos.forEach { e ->
                            val cand = store.candidateByKey(e.key)
                            val tags = parseTagsJson(e.tagsJson).ifEmpty { tagsForKey(e.key, cand) }
                            add(buildJsonObject {
                                put("key", e.key); put("artist", e.artist); put("title", e.title)
                                put("rating", e.rating)
                                put("album", e.album.ifEmpty { cand?.album ?: "" })
                                put("release_date", e.releaseDate.ifEmpty { cand?.releaseDate ?: "" })
                                put("video_id", bestVideoId(e.key, e.videoId))
                                put("artwork_url", e.artworkUrl.ifEmpty { cand?.externalIds?.get("artwork_url") ?: "" })
                                put("preview_url", e.previewUrl.ifEmpty { cand?.previewUrl ?: "" })
                                put("tags", JsonArray(tags.take(8).map { JsonPrimitive(it) }))
                            })
                        }
                    })
                })
            }
        }

        return buildJsonObject {
            put("format", FORMAT)
            put("schema_version", SCHEMA_VERSION)
            put("peer_id", peerId)
            put("display_name", cleanName)
            put("exported_at", now)
            put("playlists", playlistsArr)
        }.toString()
    }

    /** Import a friend's shared profile bundle into `social_peers`, read-only `social:*` buckets, and candidate pool. */
    fun import(store: EngineStore, text: String, now: Double): ImportSummary = store.tx {
        val root = json.parseToJsonElement(text).jsonObject
        require(JsonCodec.str(root, "format") == FORMAT) { "Not a $FORMAT file" }
        val peerId = JsonCodec.str(root, "peer_id").ifEmpty {
            "peer_" + UUID.randomUUID().toString().replace("-", "").take(10)
        }
        val name = JsonCodec.str(root, "display_name", "Friend")
        val existing = store.socialPeers().firstOrNull { it.peerId == peerId }
        store.putSocialPeer(
            SocialPeerRow(
                peerId = peerId,
                displayName = name,
                handle = JsonCodec.str(root, "handle"),
                source = "import",
                importedAt = existing?.importedAt ?: now,
                updatedAt = now,
            ),
        )

        var bucketsImported = 0
        var tracksImported = 0
        var candidatesAdded = 0
        val playlists = (root["playlists"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

        for ((idx, pl) in playlists.withIndex()) {
            val slug = JsonCodec.str(pl, "slug").ifEmpty { "pl_$idx" }
            val plName = JsonCodec.str(pl, "name", "$name's Playlist")
            val emoji = JsonCodec.str(pl, "emoji", "🤝")
            val bucketId = "social:$peerId:$slug"
            val prevBucket = store.getBucket(bucketId)
            store.putBucket(
                BucketRow(
                    id = bucketId,
                    name = plName,
                    kind = "social_friend",
                    ownerId = peerId,
                    ownerName = name,
                    emoji = emoji,
                    visibility = "friends",
                    createdAt = prevBucket?.createdAt ?: now,
                    updatedAt = now,
                    archived = false,
                ),
            )
            bucketsImported++

            val existingEntries = store.bucketEntries(bucketId).associateBy { it.key }
            val tracks = (pl["tracks"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
            for ((tIdx, t) in tracks.withIndex()) {
                val artist = JsonCodec.str(t, "artist").trim()
                val title = JsonCodec.str(t, "title").trim()
                if (artist.isEmpty() || title.isEmpty()) continue
                val key = JsonCodec.str(t, "key").ifEmpty { normalizeKey(artist, title) }
                val rating = JsonCodec.str(t, "rating", "like").takeIf { it == "love" || it == "like" } ?: "like"
                val vid = YouTubeIds.extract(JsonCodec.str(t, "video_id")) ?: ""
                val artUrl = JsonCodec.str(t, "artwork_url")
                val prevUrl = JsonCodec.str(t, "preview_url")
                val album = JsonCodec.str(t, "album")
                val rdate = JsonCodec.str(t, "release_date")
                val tags = (t["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                val tagsJson = JsonArray(tags.map { JsonPrimitive(it) }).toString()

                if (existingEntries[key]?.rating != rating) {
                    store.addBucketEntry(
                        BucketEntryRow(
                            bucketId = bucketId, key = key, artist = artist, title = title,
                            rating = rating, tagsJson = tagsJson, videoId = vid,
                            artworkUrl = artUrl, previewUrl = prevUrl, album = album,
                            releaseDate = rdate, createdAt = now + tIdx * 1e-4,
                        ),
                    )
                    tracksImported++
                }
                if (vid.length == 11 && store.resolveCacheOk(key) == null) {
                    store.putResolve(ResolveRow(key, artist, title, vid, 0.95, title, "ok", "social_share", null, now))
                }
                // Enrich local candidate pool with friend's tracks so Discover can surface & preview them!
                if (store.candidateByKey(key) == null) {
                    val ext = linkedMapOf<String, String>()
                    if (vid.length == 11) ext["youtube_id"] = vid
                    if (artUrl.isNotEmpty()) ext["artwork_url"] = artUrl
                    val cand = Candidate(
                        artist = artist, title = title, album = album, releaseDate = rdate,
                        sourceSignals = linkedMapOf("social_friend" to 0.95, "artist_overlap" to 0.7),
                        tags = tags, relatedToArtists = listOf(artist),
                        externalIds = ext, previewUrl = prevUrl,
                        cluster = Clusters.assign(tags, artist, title),
                    )
                    store.putCandidate("proven", cand)
                    candidatesAdded++
                }
            }
        }
        ImportSummary(peerId, name, bucketsImported, tracksImported, candidatesAdded)
    }

    internal fun parseTagsJson(raw: String): List<String> = runCatching {
        (json.parseToJsonElement(raw) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }.getOrNull() ?: emptyList()
}
