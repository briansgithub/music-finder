## 0.8.1 — 2026-12-01 (versionCode 9, engine 2.0.0, model affinity-2)
### Added
- **Automatic YouTube Music sync** (Settings → YouTube → *Auto-sync with YouTube Music*), official YouTube Data API v3 only:
  - Loves (and optionally Likes) → YouTube Liked Music; Friends and each custom playlist → a linked private YouTube playlist, created on first sync if not linked.
  - Runs in the background ~10 s after any rating / playlist change (debounced), when the network returns, and every 6 h (`YouTubeSyncWorker`); works from the notification quick-rate too. *Sync now* runs a pass in the foreground.
  - Mirrors removals (un-rating, Undo, removing from a playlist) only for songs Music Finder itself added; songs already on YouTube, or added there by hand, are never touched. Songs removed on the YouTube side are not re-added.
  - Duplicate-safe across devices via the synced `yt_pushed:*` ledger, checked against YouTube with cheap `videos.getRating` / `playlistItems.list` reads; writes stay under the 150/day cap and a big first sync continues the next day.
### Changed
- Replaces the Love-only "Auto-push new Loves" switch (its setting carries over).
- Manual playlist export now marks songs already in a linked YouTube playlist as pre-existing, so auto-sync never removes them.

## 0.8.0 — 2026-11-27 (versionCode 8, engine 2.0.0, model affinity-2)
### Added
- **Unified Taste Buckets (Custom Vibe Playlists, Per-Playlist Algorithms & Friends):**
  - Additive SQLite v2 schema (`buckets`, `bucket_entries`, `social_peers`) synced conflict-free via `SyncSnapshot` v2 across devices.
  - Top Discover feed switcher lets you switch between **Global (All)**, **Friends**, any custom vibe playlist (e.g. *Late Night Drive*, *Workout*), or imported social friends & 50/50 **Blends**, each running its own dedicated `Affinity-2` algorithm and targeted background refill.
  - 1-tap **Like+Fr** / **Love+Fr** pills and **+ Playlist** multi-select quick-bucket sheet directly below the 5-button Discover dock (preview audio keeps playing), with atomic single-tap Undo and asymmetric playlist rating (positive teaches playlist + Global; negative rejects only for that playlist's vibe).
  - Explicit Friends Loves/Likes always surface at the top of Friends Mode regardless of algorithmic broad-appeal cutoff.
- **Instant `Random` & `Radio` Preloading + Bluetooth `Next → Skip`:**
  - Preloads 3 distinct unexplored Random wildcards and 2 Radio tracks for the currently displayed card (enriched metadata, artwork, video ID, and cached 30s audio in a 48-file LRU `PreviewCache`).
  - Remapped Bluetooth AVRCP & notification-shade `Next` from `meh` to `skip`, and neutralized `skip` in legacy Beta source weights & Platt calibration (Kotlin + Python parity) so skipping stays taste-neutral while still hiding the track and nudging short-term session vibe (`-0.15`).
- **68+ Categorized Genres & Moods in Feed Tuning:**
  - Searchable 9-family genre taxonomy (`GenreTaxonomy`) with live local track counts, parent→subgenre & alias matching (`rock` → `post-rock`, `hip hop` ↔ `rap`), and automatic on-demand Deezer/iTunes refill when picking sparse niche genres.
- **Future-Proof Social Circle:**
  - Share/import privacy-safe `.mfprofile.json` bundles (only positive likes & playlists), listen to friends' likes, and launch **Friend's Taste** or **Blend: Me + Friend** feeds in Discover.
- **Perpetual Posterity Exports & Official YouTube Data API v3 Sync:**
  - Local Save (`CreateDocument`) & Share for RFC-4180 CSVs, M3U8 playlists, and complete dated **Posterity `.zip` archives** (CSVs, M3U8s, lossless sync JSON, learned Beta & Affinity weights, raw SQLite DB, README).
  - Rolling monthly checkpoints in Google Drive `appDataFolder` plus optional visible `My Drive/Music Finder/` posterity backups (`drive.file`).
  - Official **YouTube Data API v3** exporter (`videos.rate` for YouTube Music Liked Music + `playlists`/`playlistItems` sync for Loved, Liked, Friends, and custom playlists) with cross-device deduplication ledger, quota guard, optional auto-push on Love, and zero-OAuth temporary YouTube queue fallback.

## 0.7.0 — 2026-11-26 (versionCode 7, engine 2.0.0, model affinity-2)
### Added
- **Scrubbable 30-second previews:** Interactive in-card `Slider` with `0:00 / 0:30` timestamps and `MediaSession.ACTION_SEEK_TO` support so the notification shade media player progress bar is also scrubbable.
- **Zero-delay 2-track preview preloading & Bluetooth AVRCP controls:** Local LRU disk cache (`PreviewCache`) + standby pre-prepared `MediaPlayer` for the next 2 tracks, full `MediaSession` + `Notification.MediaStyle` player with album artwork (`Play/Pause`, `Next → Meh`, `Previous → Undo`).
- **Redesigned Discover card ergonomics:** Prominent `54dp` filled primary Play/Pause preview button + compact secondary row featuring the real **YouTube Music app icon**, **Radio**, and **Random**.
- **Random Seed / Wildcard musical-space explorer (`RandomExplorer`):** Samples from ~48 diverse genres weighted inversely by rated tags, fetches a unique track via Deezer/iTunes with artwork + tags + 30s preview + Odesli video ID (with offline distant-candidate fallback) to expand your taste graph into unexplored musical territory.
- **Cross-device Google Profile Sync:** Full two-way `SyncSnapshot` merge engine (`ratings`, `feat:`/`sig:`, manual/shared seeds, Friends mode profiles, video fixes, resolved IDs, tags, calibration, dials, settings), **Google Drive `appDataFolder`** sync (`GoogleDriveSync`, `SyncWorker`), and Android Auto Backup rules (`backup_rules.xml`, `data_extraction_rules.xml`).

## 0.6.0 — 2026-11-26 (versionCode 6, engine 2.0.0, model affinity-2)
### Added
- **Multi-source on-device collaborative discovery & metadata enrichment** (`Supply.kt`, `RefillWorker.kt`):
  - Rotating seed + Love refill across **Deezer** (related artists, top tracks, album genres/labels/dates, recent releases for Fresh, artwork, legal 30s previews), **ListenBrainz Labs** (session-based collaborative similar artists), **MusicBrainz** (artist tags + 90-day first-release recordings), **Last.fm** (optional key: `track.getSimilar`, `artist.getTopTracks`, crowd tags, listeners), and **iTunes Search** (artwork, legal 30s preview, genre, release date backfill) — all behind one rate-limited `RequestQueue`.
  - Automatic periodic background refill via WorkManager (`RefillWorker`) plus low-water background refill/enrichment.
- **Affinity v2 & session steering** (`Affinity.kt` / `affinity.py`, `Diversity.kt` / `diversity.py`, `Ranking.kt`):
  - Sanitized, rating-augmented `seedProfile` (drops junk seed anchors like `"V.A."` / `"Dog Music"` and folds `Love` / `Like` discoveries back into your anchor graph).
  - Discovery-balanced `seedVector` (`RELATED_WEIGHT = 0.85`), dedicated collaborative track-similarity term (`collab`), faster adaptive shrinkage (`κ`: tag 4, artist 2.5, label 10), direct `Dislike` artist penalty, **Discovery ↔ Familiar** bias slider, and a 35% cap on already-known seed artists in `auto`.
  - Short-term **session vibe momentum** (decaying 8-event window, exactly reversible under Undo) and Grooveshark-style **Seed Radio** mode (`startRadio` / `clearRadio` + targeted refill).
- **Zero-friction auditioning & exact video-ID resolution**:
  - **Odesli / Songlink** public metadata bridge (`VideoResolve.kt`) resolves Deezer/iTunes tracks directly to exact YouTube Music `watch?v=...` IDs with zero YouTube scraping.
  - **Legal 30-second in-card preview player** (`PreviewPlayer.kt`) strictly restricted to official Deezer/iTunes previews (hard-blocks all YouTube/googlevideo URLs; toggleable in Settings).
  - **Persistent YTM Quick-Rate Notification** (`HandoffNotifier.kt`, `QuickRateReceiver.kt`) with inline `Love / Like / Dislike / Skip → Next` controls.
  - **Android Share-from-YouTube-Music ingest** (`ACTION_SEND`, `ShareParser.kt`) to add shared songs as seeds + start Seed Radio or apply as a video fix.
- **Music-first modular Compose UI**:
  - Bottom-nav app (`Discover`, `Daily` NetEase-style 25-track batch, `Library` rated history, `Friends`) with Coil album artwork, tactile 5-button rating dock, collapsible Filters & Tuning sheet, and Friends mode catalog fallback so it works out of the box without a Last.fm key.
### Fixed
- `LocalEngine.featuresFor()` now trains each track's actual `sourceSignals` instead of hardcoded Deezer/ListenBrainz defaults.
- `LocalEngine.exportJson()` exports all ratings instead of silently truncating at 500.
- Fresh lane rejects historical classical catalog recordings (e.g. Debussy) and low-overlap `deezer_chart` spam.
- Python `lanes.select_fresh` now passes `today=date.today()` to `is_reissue_or_old` for exact date parity with Kotlin.

## 0.5.1

- Build-time default Last.fm API key from ignored local secrets; Settings overrides remain supported. Shared secret is not packaged.
- New adaptive music-discovery launcher icon and themed monochrome variant.

# Changelog — Music Finder

Versions are app versions (`android/app/build.gradle.kts`). The engine version (Python `config.VERSION`, Kotlin `EngineConfig.VERSION`) is listed alongside.

## 0.5.0 — 2026-11-06 (versionCode 4, engine 1.3.0, model affinity-1)
Not built: no APK was produced. A build needs the user's approval.
### Added
- **Supply**
  - **Auditable candidate funnel** for each lane: candidates, then rejected as blocked, by quality, or by the recency filter, then lane-level rejects (filter / reissue / too old / weak overlap / low confidence), then scored, then eligible. Shown in Debug and in the PC `GET /funnel`.
  - **On-device refill** (Settings → *Refill candidates now*):
    - Last.fm `track.getSimilar` and `artist.getTopTracks`, plus listener counts;
    - MusicBrainz new recordings by liked artists, filtered on the recording `firstreleasedate` over the last 90 days;
    - all requests go through **one persistent rate-limited queue** with per-host spacing, an HTTP cache, a daily budget of 500, exponential back-off up to 6 h, and a MusicBrainz User-Agent;
    - the phone's MusicBrainz video lookups use the same queue.
  - **Last.fm API key** setting. With no key, Last.fm is skipped and the refill notes why. The Google account is never used for discovery.
  - **Fresh mode reports exhaustion** instead of silently serving proven. You can turn on an optional **90-day window**; those cards are labeled "fresh (90-day)".
  - PC engine: `MusicBrainzSource.artist_recent_recordings` (recording `firstreleasedate`) for the top 8 seed artists.
- **Affinity model** (`Affinity.kt` / `engine/affinity.py`)
  - Shrinkage feature stats, N and S per feature. κ: tag 8, artist 5, label 20; channel features off.
  - Utilities: love 1, like 0.5, meh −0.25, dislike −1, skip none.
  - One active judgment per recording, re-derived from the ratings table on every pool build, so Undo stays exact.
  - Weighted-average family aggregation: Z = 0.55·seed + 0.25·tags + 0.15·artist + 0.05·label.
  - Seed similarity is a weighted Jaccard with IDF capped at 3.
- **Separate scores:**
  - `affinity` (Z);
  - `selection` = Z + 0.1·tanh(legacy score / 4), used for ranking;
  - `p_like` (calibrated confidence).
  - The card shows a **match label** (Strong / Good / Possible / Stretch / Exploration pick) until there are ≥ 50 ratings, then "p(like) N%".
- **Friends mode** (on-device screen; PC `/friends/*`)
  - Playback queue of my Loved/Liked tracks (plus YouTube likes at A = 0.5) with broad appeal B ≥ 0.70, ranked by A·B.
  - B = 0.5·ECDF(track listeners) + 0.3·ECDF(artist listeners) + 0.2·tag mainstreamness, with 0.5 for any missing part.
  - Audition queue.
  - Separate profiles: personal, personal_friends_context and audience:group. Nothing transfers automatically; a person has to use "Also teach my recs".
  - Group reactions: Liked / Didn't work / Mixed. All of these can be undone.
- **MMR diversity**
  - λ 0.1 over a 10-card window.
  - At most 1 card per artist per 5 cards; artist spacing is relaxed first when nothing qualifies.
  - Exploration slot every 5th card (least-known candidate in the top 30).
  - In auto, fresh is a **25 % cap, not a quota**, and a fresh card is only offered within 0.15 affinity of the best proven.
- **Next-card prefetch** (on-device)
  - While a card is showing, the next card is computed in the background: pool rebuild, MMR pick, and a video-ID lookup (up to 2.5 s).
  - On a rating or Not-now tap, the ready card is shown at once. In the background the app then saves the rating and learning update, serves and logs the shown card (logged when shown, never at prefetch), and starts the next prefetch.
  - If the card is no longer valid, a new pick is swapped in without blocking. That covers:
    - Meh/Dislike/Skip suppressing its work, or a just-disliked artist;
    - already rated, blocked, or genre chips;
    - artist spacing, or another card served meanwhile;
    - lane/chip/dials changes, undo, imports, fresh settings, video corrections, and friends-mode actions.
  - Undo stays exact: the displaced card is un-served.
  - The Debug log shows `tap→card N ms` plus the prefetch compute time and any swap reason.
  - The PC engine is unchanged; there is no rating-conditional branch pair.
- **Logging:** session ID, model version, slot, lane choice, affinity, selection, p_like, MMR penalty and Z components are stored with every served card (`recommendations_log.metrics_snapshot._log`).
### Changed
- Pools are ranked by selection, not the legacy score. Per-pool artist capping was replaced by MMR spacing.
- Every rating triggers a pool rebuild, so the next card reflects it.
- The per-card random "exploration" (15 %) was replaced by the deterministic exploration slot.
### Not done / divergences
- The batch-2 advice attachment was **not found on the box**, so this was implemented from the written spec.
- The seed bundle was not re-exported with a 90-day fresh window, and the pre-resolve was not re-run. The on-device refill supplies 90-day MusicBrainz candidates instead.
- Refill, the request queue and the Last.fm key exist only on the device. The PC engine keeps its own sources and has no Last.fm.
- Candidate snapshots and calibration fitting are skipped, as specified.

## 0.4.0 — 2026-11-06 (versionCode 3, engine 1.2.0)
### Added
- **Undo last rating** (up to 10 levels; hidden when empty). Exact reversal of the rating/feedback row, learned weights, artist tag row and session suppression; the displaced card goes back into the pool. On-device engine plus PC `POST /undo`; `/rate` and `/not_now` return `undo_depth`.
- **Dislike** rating next to Love / Like / Meh: a strong negative (mirror of love, 1.25× feature strength) plus a soft per-artist down-weight (−0.3 per Dislike, floor −0.6, score penalty ×2, recovered by Like/Love; never a ban). Undoable, exported/imported, accepted by PC `/rate`.
- **Pre-resolved video IDs** in the seed bundle (`recommender/scripts/preresolve_seed_pool.py` → `export_android_seed.py --resolve-db`) plus the definitive no-video list. A newer bundled seed is merged into an existing install on app start, keeping ratings, weights, corrections and history.
- Settings → **Fresh lane minimum confidence** (default 0.70).
- Seed bundle video-ID coverage: **281 of 330 candidates (85%)** open as exact videos offline (proven 264/302, fresh 17/28), 48 known no-video, 1 transient error; before: 0 of 320 bundled (the phone resolved ~1 in 14 online).
### Changed
- **Fresh lane** serves only tracks with confidence ≥ 0.70 (PC: `MUSICREC_FRESH_MIN_CONF`). Below that it falls back to proven.
- **not_now** never changes the lane; the lane returns to `auto` (app and PC session dials).
- **Phone video lookup:**
  - it runs on a background thread, and `next()` waits at most 800 ms;
  - a late result upgrades the card on screen;
  - the next 3 cards are prefetched;
  - no-match results are cached for 60 days;
  - MusicBrainz pacing and back-off are clamped against clock jumps.
- **PC resolver:** skips lookups for `no_match`/`low_confidence` results younger than 60 days (`use_negative_cache`).
- PC API version now follows `config.VERSION`.

## 0.3.0-standalone — 2026-11-06 (versionCode 2, engine 1.1.1)
- Fully on-device Kotlin engine (port of the Python engine, parity-tested), bundled seed, optional remote PC engine, Debug screen with log sharing.
