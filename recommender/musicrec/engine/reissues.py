from __future__ import annotations

import re
from datetime import date, datetime
from typing import Optional

REISSUE_TITLE_RE = re.compile(
    r"("
    r"\bremaster(?:ed)?\b|\bre[\s-]?issue\b|\bre[\s-]?release\b|\banniversary\b|"
    r"\bdeluxe\b|\bsuper\s*deluxe\b|\bexpanded\b|\bbonus\s*track\b|"
    r"\bresurrect(?:ion|ed)\b|\bremix(?:ed)?\b|\brework\b|\bbootleg\b|"
    r"\blive\s+at\b|\bfrom\s+the\s+.+\s+sessions\b|"
    r"\bfrom\s+[\"'][^\"']+[\"']|"       # From "Movie" …
    r"\b\d{4}\s+remaster\b|"
    r"\(\s*(?:19|20)\d{2}\s*\)|"         # (2013) year tag
    r"\boriginal\s+soundtrack\b|\bsoundtrack\b|\bost\b|"
    r"\b(?:main|end|love|flying|opening|closing)\s+theme\b"
    r")",
    re.I,
)


def title_looks_like_reissue(title: str, album: str = "") -> bool:
    blob = f"{title} {album}"
    return bool(REISSUE_TITLE_RE.search(blob))


CLASSICAL_COMPOSERS = frozenset({
    "claude debussy", "debussy", "frederic chopin", "frédéric chopin", "chopin",
    "johann sebastian bach", "j.s. bach", "bach", "wolfgang amadeus mozart", "mozart",
    "ludwig van beethoven", "beethoven", "antonio vivaldi", "vivaldi",
    "pyotr ilyich tchaikovsky", "tchaikovsky", "johannes brahms", "brahms",
    "franz schubert", "schubert", "franz liszt", "liszt", "sergei rachmaninoff",
    "rachmaninoff", "erik satie", "satie", "maurice ravel", "ravel",
    "george frideric handel", "handel", "joseph haydn", "haydn",
    "felix mendelssohn", "mendelssohn", "robert schumann", "schumann",
    "antonin dvorak", "antonín dvořák", "dvorak", "gustav mahler", "mahler",
    "johann strauss", "richard strauss", "giuseppe verdi", "verdi",
    "giacomo puccini", "puccini", "richard wagner", "wagner",
    "edvard grieg", "grieg", "sergei prokofiev", "prokofiev",
    "dmitri shostakovich", "shostakovich", "igor stravinsky", "stravinsky",
    "jean sibelius", "sibelius", "edward elgar", "elgar",
    "camille saint-saens", "camille saint-saëns", "gabriel faure", "gabriel fauré",
    "niccolo paganini", "paganini", "gioachino rossini", "rossini",
})


def is_classical_composer(artist: str) -> bool:
    a = " ".join((artist or "").casefold().split())
    return a in CLASSICAL_COMPOSERS


def is_reissue_or_old(
    *,
    title: str,
    album: str = "",
    release_date: str = "",
    original_date: str | None = None,
    fresh_days: int = 30,
    today: date | None = None,
    artist: str = "",
) -> bool:
    """Fresh lane gate: exclude remasters/reissues, historical classical catalog recordings, and old tracks."""
    today = today or date.today()
    if artist and is_classical_composer(artist):
        return True
    if title_looks_like_reissue(title, album):
        return True
    orig = _parse_date(original_date) if original_date else None
    rel = _parse_date(release_date) if release_date else None
    if orig and (today - orig).days > fresh_days:
        return True
    if rel and (today - rel).days > fresh_days:
        return True
    return False


def _parse_date(s: str) -> Optional[date]:
    s = (s or "").strip()[:10]
    if not s:
        return None
    for fmt in ("%Y-%m-%d", "%Y-%m", "%Y"):
        try:
            return datetime.strptime(s, fmt).date()
        except ValueError:
            continue
    return None
