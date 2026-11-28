"""Personal affinity v2 (port-parity with Android ``Affinity.kt``). No AI/LLM.

* One active judgment per recording (latest love/like/meh/dislike/skip);
  utilities love 1, like 0.5, meh -0.25, dislike -1, skip none.
* Shrinkage feature stats: N (judged recordings with the feature) and S (sum of
  utilities); shrunk mean S/(N+kappa), confidence N/(N+kappa); kappa tag 4,
  artist 2.5, label 10; channel features off.
* Family score = confidence-weighted average of shrunk means.
* Seed profile = sanitized non-holdout seed artists + positive ratings
  (love +1.5, like +0.75), capped at 1.0 (SEED_CAP = 3.0).
* Seed similarity = weighted Jaccard (candidate support) of the candidate artist
  vector (self 1.0, related 0.85) vs. the seed profile; IDF capped at 3.
* Collaborative score = track-level CF (Last.fm track.getSimilar), ListenBrainz
  session CF, and multi-source agreement.
* Adaptive weights smoothly shift from static seed prior toward learned tags,
  artists, and collaborative signals as ratings grow.
* Direct Dislike artist penalty, optional discovery bias, session vibe momentum,
  and Seed Radio boost apply directly to selection.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Iterable, Optional

from ..models import Candidate
from ..tags.sanitize import is_plausible_artist

MODEL_VERSION = "affinity-2"
UTILITY: dict[str, Optional[float]] = {"love": 1.0, "like": 0.5, "meh": -0.25, "dislike": -1.0, "skip": None}
KAPPA = {"tag": 4.0, "artist": 2.5, "label": 10.0}
SEED_CAP = 3.0
IDF_CAP = 3.0
RELATED_WEIGHT = 0.85
LEGACY_WEIGHT = 0.1
DISLIKE_DIRECT_SCALE = 0.5
MATCH_LABEL_MIN_RATINGS = 50
FEATURE_CACHE_PREFIX = "feat:"

DISCOVERY_SOURCES = frozenset({
    "deezer", "deezer_fresh", "listenbrainz", "lastfm", "lastfm_track_sim",
    "musicbrainz", "musicbrainz_fresh", "bandcamp", "soundcloud", "youtube_newpipe",
})


def _k(s: str) -> str:
    return " ".join((s or "").casefold().split())


def artist_key(a: str) -> str:
    return _k(a)


def features(artist: str, tags: Iterable[str], cluster: str, label: Optional[str]) -> list[str]:
    out: list[str] = []
    a = artist_key(artist)
    if a:
        out.append("artist:" + a)
    tag_list = list(tags or [])
    if cluster and cluster != "other":
        tag_list.append(cluster)
    for t in tag_list:
        k = _k(t)
        if not k:
            continue
        f = "tag:" + k
        if f not in out:
            out.append(f)
    lb = _k(label or "")
    if lb:
        out.append("label:" + lb)
    return out


def cand_features(c: Candidate) -> list[str]:
    return features(c.artist, c.tags, c.cluster, (c.external_ids or {}).get("label"))


def type_of(f: str) -> str:
    return f.split(":", 1)[0]


@dataclass
class Stats:
    n: dict[str, float]
    s: dict[str, float]
    judged: int

    def knownness(self, feats: Iterable[str]) -> float:
        return sum(self.n.get(f, 0.0) for f in feats)

    def family(self, typ: str, feats: Iterable[str]) -> float:
        k = KAPPA.get(typ)
        if k is None:
            return 0.0
        num = den = 0.0
        for f in feats:
            if type_of(f) != typ:
                continue
            nf = self.n.get(f, 0.0)
            if nf == 0.0:
                continue
            w = nf / (nf + k)
            m = self.s.get(f, 0.0) / (nf + k)
            num += w * m
            den += w
        return num / den if den > 0 else 0.0


@dataclass
class Judgment:
    key: str
    rating: str
    features: list[str]


def active_judgments(rows_oldest_first: Iterable[Judgment], utility: dict = UTILITY) -> list[Judgment]:
    latest: dict[str, Judgment] = {}
    for j in rows_oldest_first:
        if j.rating not in utility:
            continue
        latest.pop(j.key, None)
        latest[j.key] = j
    return list(latest.values())


def stats(active: Iterable[Judgment], utility: dict = UTILITY) -> Stats:
    n: dict[str, float] = {}
    s: dict[str, float] = {}
    judged = 0
    for j in active:
        u = utility.get(j.rating)
        if u is None:
            continue
        judged += 1
        for f in j.features:
            if type_of(f) == "channel":
                continue
            n[f] = n.get(f, 0.0) + 1.0
            s[f] = s.get(f, 0.0) + u
    return Stats(n, s, judged)


def sanitized_seed_counts(seed_artist_counts: dict[str, int]) -> dict[str, int]:
    out: dict[str, int] = {}
    for a, c in seed_artist_counts.items():
        if not is_plausible_artist(a):
            continue
        out[a] = out.get(a, 0) + int(c)
    return out


def seed_profile(
    seed_artist_counts: dict[str, int],
    active: Iterable[Judgment] = (),
) -> dict[str, float]:
    counts: dict[str, float] = {}
    for a, c in sanitized_seed_counts(seed_artist_counts).items():
        k = artist_key(a)
        if not k:
            continue
        counts["artist:" + k] = counts.get("artist:" + k, 0.0) + float(c)
    for j in active:
        bonus = 1.5 if j.rating == "love" else (0.75 if j.rating == "like" else 0.0)
        if bonus <= 0.0:
            continue
        for f in j.features:
            if type_of(f) == "artist":
                counts[f] = counts.get(f, 0.0) + bonus
                break
    return {k: min(1.0, v / SEED_CAP) for k, v in counts.items()}


def known_artists_from_seeds(seed_artist_counts: dict[str, int]) -> set[str]:
    out: set[str] = set()
    for a in sanitized_seed_counts(seed_artist_counts):
        k = artist_key(a)
        if k:
            out.add(k)
    return out


def seed_vector(c: Candidate) -> dict[str, float]:
    v: dict[str, float] = {}
    a = artist_key(c.artist)
    if a:
        v["artist:" + a] = 1.0
    for r in c.related_to_artists or []:
        if not is_plausible_artist(r):
            continue
        k = artist_key(r)
        if not k:
            continue
        v["artist:" + k] = max(v.get("artist:" + k, 0.0), RELATED_WEIGHT)
    return v


def idf(pool: list[Candidate]) -> dict[str, float]:
    df: dict[str, int] = {}
    for c in pool:
        for f in seed_vector(c):
            df[f] = df.get(f, 0) + 1
    nc = float(len(pool))
    return {f: min(IDF_CAP, math.log((1.0 + nc) / (1.0 + d)) + 1.0) for f, d in df.items()}


def seed_similarity(c: Candidate, profile: dict[str, float], idf_map: dict[str, float]) -> float:
    num = den = 0.0
    for f, cv in seed_vector(c).items():
        w = idf_map.get(f, IDF_CAP)
        pv = profile.get(f, 0.0)
        num += min(cv, pv) * w
        den += max(cv, pv) * w
    return num / den if den > 0 else 0.0


def collab_score(c: Candidate) -> float:
    sig = c.source_signals or {}
    track_sim = max(0.0, min(1.0, float(sig.get("lastfm_track_sim", 0.0) or 0.0)))
    lb_sim = max(0.0, min(1.0, float(sig.get("listenbrainz", 0.0) or 0.0)))
    lfm_sim = max(0.0, min(1.0, float(sig.get("lastfm", 0.0) or 0.0)))
    n_disc = sum(1 for k, v in sig.items() if k in DISCOVERY_SOURCES and (v or 0.0) > 0.0)
    multi = min(1.0, max(0, n_disc - 1) * 0.35)
    return min(1.0, 0.50 * track_sim + 0.30 * max(lb_sim, lfm_sim * 0.8) + 0.20 * multi)


@dataclass
class Model:
    stats: Stats
    profile: dict[str, float]
    idf: dict[str, float]
    ratings_count: int
    known_artists: set[str] = field(default_factory=set)
    artist_dislikes: dict[str, float] = field(default_factory=dict)
    discovery_bias: float = 0.5


@dataclass
class Parts:
    seed: float
    tags: float
    artist: float
    label: float
    collab: float
    z: float


def weights_for(ratings_count: int) -> tuple[float, float, float, float, float]:
    rw = float(ratings_count) / (float(ratings_count) + 25.0) if ratings_count > 0 else 0.0
    w_seed = 0.45 * (1.0 - 0.45 * rw)
    w_tags = 0.22 + 0.16 * rw
    w_artist = 0.15 + 0.06 * rw
    w_collab = 0.14
    w_label = 0.04
    return w_seed, w_tags, w_artist, w_collab, w_label


def parts(m: Model, c: Candidate) -> Parts:
    f = cand_features(c)
    seed = seed_similarity(c, m.profile, m.idf)
    tg = m.stats.family("tag", f)
    ar = m.stats.family("artist", f)
    lb = m.stats.family("label", f)
    col = collab_score(c)
    w_seed, w_tags, w_artist, w_collab, w_label = weights_for(m.ratings_count)
    z = w_seed * seed + w_tags * tg + w_artist * ar + w_collab * col + w_label * lb
    return Parts(seed, tg, ar, lb, col, z)


def apply(
    m: Model,
    c: Candidate,
    *,
    session_vibe: float = 0.0,
    radio_boost: float = 0.0,
) -> Parts:
    p = parts(m, c)
    ak = artist_key(c.artist)
    novel = ak not in m.known_artists
    disc_delta = (m.discovery_bias - 0.5) * (0.24 if novel else -0.24)
    aw = m.artist_dislikes.get("artist:" + ak, 0.0)
    dislike_pen = DISLIKE_DIRECT_SCALE * aw if aw < 0.0 else 0.0
    c.affinity = p.z
    c.selection = p.z + LEGACY_WEIGHT * math.tanh(c.score / 4.0) + disc_delta + dislike_pen + session_vibe + radio_boost
    return p


def rank(
    m: Model,
    pool: list[Candidate],
    *,
    vibe_fn=None,
    radio_fn=None,
) -> list[Candidate]:
    for c in pool:
        sv = float(vibe_fn(c)) if vibe_fn else 0.0
        rb = float(radio_fn(c)) if radio_fn else 0.0
        apply(m, c, session_vibe=sv, radio_boost=rb)
    return sorted(pool, key=lambda c: (-c.selection, -c.confidence))


def match_label(z: float, ratings_count: int, p_like: float, exploration: bool) -> str:
    if exploration:
        return "Exploration pick"
    if ratings_count >= MATCH_LABEL_MIN_RATINGS:
        return f"p(like) {round(p_like * 100)}%"
    if z >= 0.30:
        return "Strong match"
    if z >= 0.15:
        return "Good match"
    if z >= 0.05:
        return "Possible match"
    return "Stretch"


# ---- persistence helpers (PC engine) ----

def remember_features(conn, key: str, feats: list[str]) -> None:
    from ..db import cache_get, cache_set
    if cache_get(conn, FEATURE_CACHE_PREFIX + key) is None:
        cache_set(conn, FEATURE_CACHE_PREFIX + key, feats, ttl=10 * 365 * 86400)


def personal_judgments(conn) -> list[Judgment]:
    from ..db import cache_get
    rows = conn.execute("SELECT key, artist, rating, IFNULL(cluster,'') cluster FROM ratings ORDER BY id").fetchall()
    out = []
    for r in rows:
        feats = cache_get(conn, FEATURE_CACHE_PREFIX + r["key"])
        if not isinstance(feats, list):
            feats = features(r["artist"], [], r["cluster"], None)
        out.append(Judgment(r["key"], r["rating"], feats))
    return active_judgments(out)


def seed_artist_counts(conn) -> dict[str, int]:
    # same clauses as db.seed_artists (the proven generator's seed list)
    cols = {r["name"] for r in conn.execute("PRAGMA table_info(seeds)")}
    clauses = ["artist IS NOT NULL", "artist != 'Unknown'", "artist != ''", "holdout=0"]
    if "tier" in cols:
        clauses += ["tier='strong'", "IFNULL(review_status,'') != 'dropped'"]
    q = f"SELECT artist, COUNT(*) c FROM seeds WHERE {' AND '.join(clauses)} GROUP BY artist"
    return {r["artist"]: int(r["c"]) for r in conn.execute(q)}


def build_model(conn, pool: list[Candidate], *, artist_dislikes: dict[str, float] | None = None, discovery_bias: float = 0.5) -> Model:
    active = personal_judgments(conn)
    sc = seed_artist_counts(conn)
    return Model(
        stats(active),
        seed_profile(sc, active),
        idf(pool),
        len(active),
        known_artists=known_artists_from_seeds(sc),
        artist_dislikes=artist_dislikes or {},
        discovery_bias=discovery_bias,
    )


def log_blob(session_id: str, model_version: str, c: Candidate, p: Parts, slot: str, slot_no: int,
             lane_choice: str, mmr_penalty: float, relaxed: bool) -> dict:
    return {
        "session": session_id, "model": model_version, "slot": slot, "slot_no": slot_no,
        "lane_choice": lane_choice, "affinity": c.affinity, "selection": c.selection,
        "p_like": c.confidence, "legacy_score": c.score, "mmr_penalty": mmr_penalty,
        "spacing_relaxed": relaxed, "seed": p.seed, "tags": p.tags, "artist": p.artist,
        "label": p.label, "collab": p.collab,
    }
