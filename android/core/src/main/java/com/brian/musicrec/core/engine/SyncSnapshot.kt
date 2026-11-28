package com.brian.musicrec.core.engine

import com.brian.musicrec.core.DialState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Full-profile, conflict-free two-way Sync Snapshot (`format = "musicfinder-sync"`, v1).
 *
 * Designed for Google Drive `appDataFolder` cross-device sync (and full local backup/restore):
 * merges ratings, feature caches, manual/shared seeds, Friends mode profiles (`feedback_events`),
 * video corrections, resolved video IDs, tag vocabulary, calibration, dials, and user settings
 * idempotently across any number of devices without data loss.
 */
object SyncSnapshot {
    const val FORMAT = "musicfinder-sync"
    const val SCHEMA_VERSION = 2
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class MergeSummary(
        val ratingsAdded: Int = 0,
        val seedsAdded: Int = 0,
        val feedbackAdded: Int = 0,
        val correctionsAdded: Int = 0,
        val resolvesAdded: Int = 0,
        val tagsMerged: Int = 0,
        val featuresAdded: Int = 0,
        val bucketsMerged: Int = 0,
        val bucketEntriesAdded: Int = 0,
        val socialPeersMerged: Int = 0,
        val ytLedgerMerged: Int = 0,
        val newRatings: List<RatingRow> = emptyList(),
        val remoteSettingsUpdatedAt: Double = 0.0,
        val remoteSettings: Map<String, String> = emptyMap(),
        val remoteLane: String? = null,
        val remoteEnabledGenres: List<String>? = null,
        val remoteEnabledGenresPresent: Boolean = false,
    ) {
        fun totalChanges(): Int =
            ratingsAdded + seedsAdded + feedbackAdded + correctionsAdded + resolvesAdded +
                tagsMerged + featuresAdded + bucketsMerged + bucketEntriesAdded + socialPeersMerged + ytLedgerMerged

        override fun toString(): String =
            "sync: +$ratingsAdded ratings, +$bucketsMerged playlists, +$bucketEntriesAdded bucket tracks, " +
                "+$seedsAdded seeds, +$feedbackAdded events, +$correctionsAdded video fixes"
    }

    fun export(
        store: EngineStore,
        dials: DialState,
        settings: Map<String, String> = emptyMap(),
        settingsUpdatedAt: Double = 0.0,
        now: Double,
    ): String = buildJsonObject {
        put("format", FORMAT)
        put("schema_version", SCHEMA_VERSION)
        put("engine_version", EngineConfig.VERSION)
        put("exported_at", now)
        put("settings_updated_at", settingsUpdatedAt)
        put("settings", buildJsonObject {
            settings.forEach { (k, v) -> put(k, v) }
        })
        put("dials", buildJsonObject {
            put("lane", dials.lane)
            put("preset", dials.preset)
            put("discovery_bias", dials.discoveryBias)
            put("enabled_genres", dials.enabledGenres?.let { JsonArray(it.map { g -> JsonPrimitive(g) }) } ?: JsonNull)
        })
        put("ratings", buildJsonArray {
            store.ratings(100_000).asReversed().forEach { r ->
                add(buildJsonObject {
                    put("artist", r.artist); put("title", r.title); put("key", r.key); put("rating", r.rating)
                    put("lane", r.lane); put("cluster", r.cluster); put("predicted_confidence", r.predictedConfidence)
                    put("created_at", r.createdAt)
                })
            }
        })
        // Persist user-added/shared/imported seeds (bundled seeds already live on every install).
        put("user_seeds", buildJsonArray {
            store.allSeeds(5000).filter {
                it.source == "yt_shared" || it.source == "manual" || it.source == "wildcard" || it.source == "yt_liked_import"
            }.forEach { s ->
                add(buildJsonObject {
                    put("artist", s.artist); put("title", s.title); put("key", s.key)
                    put("source", s.source); put("video_id", s.videoId)
                })
            }
        })
        put("skip_list", buildJsonArray {
            SeedImporter.skipList(store).forEach { add(JsonPrimitive(it)) }
        })
        // Friends mode profiles (`profile_judgment` for personal_friends_context & audience:group), not_now, less_like
        put("feedback_events", buildJsonArray {
            store.allFeedbackEvents(20_000).forEach { f ->
                add(buildJsonObject {
                    put("key", f.key); put("event", f.event); put("artist", f.artist); put("title", f.title)
                    put("detail", f.detail); put("lane", f.lane); put("created_at", f.createdAt)
                })
            }
        })
        // Feature & source signal snapshots so Affinity stats converge identically across devices
        put("features", buildJsonObject {
            store.metaWithPrefix("feat:").forEach { (k, v) -> put(k, v) }
            store.metaWithPrefix("sig:").forEach { (k, v) -> put(k, v) }
        })
        put("lfm_listeners", buildJsonObject {
            store.metaWithPrefix("lfm_listeners:").forEach { (k, v) -> put(k, v) }
        })
        put("yt_play_corrections", buildJsonArray {
            store.allCorrections().forEach { c ->
                add(buildJsonObject {
                    put("key", c.key); put("artist", c.artist); put("title", c.title)
                    put("video_id", c.videoId); put("note", c.note); put("updated_at", c.updatedAt)
                })
            }
        })
        put("yt_play_resolve", buildJsonArray {
            store.allResolves(3000).forEach { r ->
                add(buildJsonObject {
                    put("key", r.key); put("artist", r.artist); put("title", r.title)
                    put("video_id", r.videoId); put("source", r.source); put("updated_at", r.updatedAt)
                })
            }
        })
        put("tags", buildJsonArray {
            store.listTags(limit = 1000).forEach { t ->
                add(buildJsonObject {
                    put("tag", t.tag); put("kind", t.kind); put("count", t.count); put("as_dial", if (t.asDial) 1 else 0)
                    put("first_seen", t.firstSeen); put("last_seen", t.lastSeen)
                })
            }
        })
        store.latestCalibration()?.let { cal ->
            put("calibration", buildJsonObject {
                put("kind", cal.kind); put("a", cal.a); put("b", cal.b); put("n", cal.n)
            })
        }
        put("buckets", buildJsonArray {
            store.buckets(includeArchived = true).forEach { b ->
                add(buildJsonObject {
                    put("id", b.id); put("name", b.name); put("kind", b.kind)
                    put("owner_id", b.ownerId); put("owner_name", b.ownerName); put("emoji", b.emoji)
                    put("yt_playlist_id", b.ytPlaylistId); put("visibility", b.visibility)
                    put("created_at", b.createdAt); put("updated_at", b.updatedAt)
                    put("archived", if (b.archived) 1 else 0)
                })
            }
        })
        put("bucket_entries", buildJsonArray {
            store.allBucketEntries(50_000).forEach { e ->
                add(buildJsonObject {
                    put("bucket_id", e.bucketId); put("key", e.key); put("artist", e.artist)
                    put("title", e.title); put("rating", e.rating); put("tags_json", e.tagsJson)
                    put("video_id", e.videoId); put("artwork_url", e.artworkUrl); put("preview_url", e.previewUrl)
                    put("album", e.album); put("release_date", e.releaseDate); put("created_at", e.createdAt)
                })
            }
        })
        put("social_peers", buildJsonArray {
            store.socialPeers().forEach { p ->
                add(buildJsonObject {
                    put("peer_id", p.peerId); put("display_name", p.displayName); put("handle", p.handle)
                    put("source", p.source); put("imported_at", p.importedAt); put("updated_at", p.updatedAt)
                })
            }
        })
        put("yt_pushed", buildJsonObject {
            store.metaWithPrefix("yt_pushed:").forEach { (k, v) -> put(k, v) }
        })
    }.toString()

    fun isSyncSnapshot(text: String): Boolean = runCatching {
        JsonCodec.str(json.parseToJsonElement(text).jsonObject, "format") == FORMAT
    }.getOrDefault(false)

    private fun arr(o: JsonObject, k: String): List<JsonObject> =
        (o[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    fun merge(store: EngineStore, text: String, now: Double): MergeSummary = store.tx {
        val root = json.parseToJsonElement(text).jsonObject
        require(JsonCodec.str(root, "format") == FORMAT) { "Not a $FORMAT snapshot" }

        var featuresAdded = 0
        (root["features"] as? JsonObject)?.forEach { (k, v) ->
            val s = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
            if ((k.startsWith("feat:") || k.startsWith("sig:")) && store.meta(k) == null) {
                store.setMeta(k, s); featuresAdded++
            }
        }
        (root["lfm_listeners"] as? JsonObject)?.forEach { (k, v) ->
            val s = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
            if (k.startsWith("lfm_listeners:") && store.meta(k) == null) {
                store.setMeta(k, s)
            }
        }

        // Merge ratings (idempotent by key + created_at)
        val newRatings = ArrayList<RatingRow>()
        for (r in arr(root, "ratings").sortedBy { JsonCodec.dbl(it, "created_at") ?: 0.0 }) {
            val artist = JsonCodec.str(r, "artist")
            val title = JsonCodec.str(r, "title")
            val rating = JsonCodec.str(r, "rating")
            if (artist.isEmpty() || title.isEmpty() || rating !in setOf("love", "like", "meh", "skip", "dislike")) continue
            val key = JsonCodec.str(r, "key").ifEmpty { normalizeKey(artist, title) }
            val ts = JsonCodec.dbl(r, "created_at") ?: continue
            if (store.ratingExists(key, ts)) continue
            val row = RatingRow(artist, title, key, rating, JsonCodec.str(r, "lane"), JsonCodec.str(r, "cluster"), JsonCodec.dbl(r, "predicted_confidence"), ts)
            store.addRating(row)
            newRatings += row
        }

        // Merge user-added/shared seeds
        var seedsAdded = 0
        for (s in arr(root, "user_seeds")) {
            val artist = JsonCodec.str(s, "artist")
            val title = JsonCodec.str(s, "title")
            val key = JsonCodec.str(s, "key").ifEmpty { normalizeKey(artist, title) }
            if (artist.isEmpty() || title.isEmpty() || store.hasSeedKey(key)) continue
            val vid = JsonCodec.str(s, "video_id")
            store.putSeed(SeedRow(artist, title, key, JsonCodec.str(s, "source", "yt_shared"), vid, holdout = false))
            store.putBlockedKey(key)
            if (vid.length == 11) store.putBlockedVideoId(vid)
            seedsAdded++
        }

        // Merge user skip list (union)
        val remoteSkip = JsonCodec.strList(root["skip_list"])
        if (remoteSkip.isNotEmpty()) {
            val mergedSkip = (SeedImporter.skipList(store) + remoteSkip)
                .map { it.trim() }.filter { it.isNotEmpty() }
                .distinctBy { Py.casefold(it) }
            store.setMeta("skip_list", JsonArray(mergedSkip.map { JsonPrimitive(it) }).toString())
        }

        // Merge Friends mode profiles + feedback events
        var feedbackAdded = 0
        for (f in arr(root, "feedback_events").sortedBy { JsonCodec.dbl(it, "created_at") ?: 0.0 }) {
            val key = JsonCodec.str(f, "key")
            val event = JsonCodec.str(f, "event")
            val ts = JsonCodec.dbl(f, "created_at") ?: continue
            if (event.isEmpty() || store.feedbackExists(key, event, ts)) continue
            store.addFeedback(
                key, event, JsonCodec.str(f, "artist"), JsonCodec.str(f, "title"),
                JsonCodec.str(f, "detail"), JsonCodec.str(f, "lane"), ts,
            )
            feedbackAdded++
        }

        // Merge manual video corrections (newest updated_at wins)
        val existingCorr = store.allCorrections().associateBy { it.key }
        var correctionsAdded = 0
        for (c in arr(root, "yt_play_corrections")) {
            val key = JsonCodec.str(c, "key")
            val vid = JsonCodec.str(c, "video_id")
            if (key.isEmpty() || vid.length != 11) continue
            val ts = JsonCodec.dbl(c, "updated_at") ?: now
            val prev = existingCorr[key]
            if (prev == null || ts > prev.updatedAt) {
                store.putCorrection(key, JsonCodec.str(c, "artist"), JsonCodec.str(c, "title"), vid, JsonCodec.str(c, "note"), ts)
                correctionsAdded++
            }
        }

        // Merge resolved video IDs
        var resolvesAdded = 0
        for (r in arr(root, "yt_play_resolve")) {
            val key = JsonCodec.str(r, "key")
            val vid = JsonCodec.str(r, "video_id")
            if (key.isEmpty() || vid.length != 11 || store.resolveCacheOk(key) != null) continue
            store.putResolve(
                ResolveRow(
                    key, JsonCodec.str(r, "artist"), JsonCodec.str(r, "title"), vid,
                    0.95, JsonCodec.str(r, "title"), "ok", JsonCodec.str(r, "source", "sync"),
                    null, JsonCodec.dbl(r, "updated_at") ?: now,
                ),
            )
            resolvesAdded++
        }

        // Merge tag vocabulary (max count + union as_dial)
        var tagsMerged = 0
        for (t in arr(root, "tags")) {
            val tag = JsonCodec.str(t, "tag")
            val kind = JsonCodec.str(t, "kind", "tag")
            if (tag.isEmpty()) continue
            val count = (JsonCodec.dbl(t, "count") ?: 0.0).toInt()
            val asDial = (JsonCodec.dbl(t, "as_dial") ?: 0.0) != 0.0
            val prev = store.getTag(tag, kind)
            if (prev == null || prev.count < count || (asDial && !prev.asDial)) {
                store.putTag(
                    TagRow(
                        tag, kind, maxOf(count, prev?.count ?: 0), asDial || (prev?.asDial ?: false),
                        JsonCodec.dbl(t, "first_seen") ?: prev?.firstSeen ?: now,
                        maxOf(JsonCodec.dbl(t, "last_seen") ?: now, prev?.lastSeen ?: 0.0),
                    ),
                )
                tagsMerged++
            }
        }

        // Adopt calibration if remote has more samples
        (root["calibration"] as? JsonObject)?.let { c ->
            val rn = (JsonCodec.dbl(c, "n") ?: 0.0).toInt()
            val cur = store.latestCalibration()
            if (cur == null || rn > cur.n) {
                store.saveCalibration(
                    Calibration.Calib(JsonCodec.str(c, "kind", "prior"), JsonCodec.dbl(c, "a") ?: 0.0, JsonCodec.dbl(c, "b") ?: 0.0, rn),
                    now,
                )
            }
        }

        // Merge Taste Buckets (newest updated_at wins)
        var bucketsMerged = 0
        for (b in arr(root, "buckets")) {
            val id = JsonCodec.str(b, "id")
            val name = JsonCodec.str(b, "name")
            if (id.isEmpty() || name.isEmpty()) continue
            val ts = JsonCodec.dbl(b, "updated_at") ?: JsonCodec.dbl(b, "created_at") ?: now
            val prev = store.getBucket(id)
            if (prev == null || ts > prev.updatedAt) {
                store.putBucket(
                    BucketRow(
                        id = id,
                        name = name,
                        kind = JsonCodec.str(b, "kind", "playlist"),
                        ownerId = JsonCodec.str(b, "owner_id", "self"),
                        ownerName = JsonCodec.str(b, "owner_name"),
                        emoji = JsonCodec.str(b, "emoji"),
                        ytPlaylistId = JsonCodec.str(b, "yt_playlist_id").ifEmpty { prev?.ytPlaylistId ?: "" },
                        visibility = JsonCodec.str(b, "visibility", "private"),
                        createdAt = JsonCodec.dbl(b, "created_at") ?: prev?.createdAt ?: now,
                        updatedAt = ts,
                        archived = (JsonCodec.dbl(b, "archived") ?: 0.0) != 0.0,
                    ),
                )
                bucketsMerged++
            }
        }

        // Merge Bucket Entries (idempotent by bucket_id + key + created_at)
        var bucketEntriesAdded = 0
        for (e in arr(root, "bucket_entries").sortedBy { JsonCodec.dbl(it, "created_at") ?: 0.0 }) {
            val bid = JsonCodec.str(e, "bucket_id")
            val key = JsonCodec.str(e, "key")
            val rating = JsonCodec.str(e, "rating")
            val ts = JsonCodec.dbl(e, "created_at") ?: continue
            if (bid.isEmpty() || key.isEmpty() || rating.isEmpty()) continue
            if (store.bucketEntryExists(bid, key, ts)) continue
            store.addBucketEntry(
                BucketEntryRow(
                    bucketId = bid,
                    key = key,
                    artist = JsonCodec.str(e, "artist"),
                    title = JsonCodec.str(e, "title"),
                    rating = rating,
                    tagsJson = JsonCodec.str(e, "tags_json", "[]"),
                    videoId = JsonCodec.str(e, "video_id"),
                    artworkUrl = JsonCodec.str(e, "artwork_url"),
                    previewUrl = JsonCodec.str(e, "preview_url"),
                    album = JsonCodec.str(e, "album"),
                    releaseDate = JsonCodec.str(e, "release_date"),
                    createdAt = ts,
                ),
            )
            bucketEntriesAdded++
        }

        // Merge Social Peers (newest updated_at wins)
        val existingPeers = store.socialPeers().associateBy { it.peerId }
        var socialPeersMerged = 0
        for (p in arr(root, "social_peers")) {
            val pid = JsonCodec.str(p, "peer_id")
            val name = JsonCodec.str(p, "display_name")
            if (pid.isEmpty() || name.isEmpty()) continue
            val ts = JsonCodec.dbl(p, "updated_at") ?: JsonCodec.dbl(p, "imported_at") ?: now
            val prev = existingPeers[pid]
            if (prev == null || ts > prev.updatedAt) {
                store.putSocialPeer(
                    SocialPeerRow(
                        peerId = pid,
                        displayName = name,
                        handle = JsonCodec.str(p, "handle"),
                        source = JsonCodec.str(p, "source", "import"),
                        importedAt = JsonCodec.dbl(p, "imported_at") ?: prev?.importedAt ?: now,
                        updatedAt = ts,
                    ),
                )
                socialPeersMerged++
            }
        }

        // Merge YouTube export ledger (union)
        var ytLedgerMerged = 0
        (root["yt_pushed"] as? JsonObject)?.forEach { (k, v) ->
            val s = (v as? JsonPrimitive)?.contentOrNull ?: return@forEach
            if (k.startsWith("yt_pushed:") && store.meta(k) == null) {
                store.setMeta(k, s)
                ytLedgerMerged++
            }
        }

        val remoteSettings = LinkedHashMap<String, String>()
        (root["settings"] as? JsonObject)?.forEach { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.let { remoteSettings[k] = it }
        }
        val dialsObj = root["dials"] as? JsonObject
        val egPresent = dialsObj != null && dialsObj.containsKey("enabled_genres")
        val eg = dialsObj?.get("enabled_genres")
        val enabledGenres = if (eg is JsonArray) JsonCodec.strList(eg) else null

        MergeSummary(
            ratingsAdded = newRatings.size,
            seedsAdded = seedsAdded,
            feedbackAdded = feedbackAdded,
            correctionsAdded = correctionsAdded,
            resolvesAdded = resolvesAdded,
            tagsMerged = tagsMerged,
            featuresAdded = featuresAdded,
            bucketsMerged = bucketsMerged,
            bucketEntriesAdded = bucketEntriesAdded,
            socialPeersMerged = socialPeersMerged,
            ytLedgerMerged = ytLedgerMerged,
            newRatings = newRatings,
            remoteSettingsUpdatedAt = JsonCodec.dbl(root, "settings_updated_at") ?: 0.0,
            remoteSettings = remoteSettings,
            remoteLane = dialsObj?.let { JsonCodec.str(it, "lane").ifEmpty { null } },
            remoteEnabledGenres = enabledGenres,
            remoteEnabledGenresPresent = egPresent,
        )
    }
}
