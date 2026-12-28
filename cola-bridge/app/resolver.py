from __future__ import annotations

import logging
import re
from dataclasses import dataclass

import httpx

logger = logging.getLogger("cola_bridge.resolver")

_PAREN_RE = re.compile(r"\s*[\(\[（【][^)\]）】]*(?:single|ep|deluxe|remaster|edition|version|live)[^)\]）】]*[\)\]）】]", re.I)


@dataclass(frozen=True)
class ResolvedAlbumHint:
    artist: str
    album: str
    track: str

    @property
    def search_term(self) -> str:
        return f"{self.artist} {self.album}".strip()


async def resolve_song_to_albums(
    client: httpx.AsyncClient,
    query: str,
    limit: int = 3,
) -> list[ResolvedAlbumHint]:
    """
    Resolve a song title (e.g. '晴天 周杰伦' or 'Bohemian Rhapsody') into candidate
    (artist, album) pairs via Apple's public iTunes Search API.

    Album-oriented PT trackers like DIC Music rarely index individual track titles;
    searching the resolved album name dramatically improves hit rate.
    """
    cleaned = query.strip()
    if not cleaned:
        return []

    seen: set[tuple[str, str]] = set()
    hints: list[ResolvedAlbumHint] = []

    # Query CN/HK storefront for CJK coverage, falling back to US if empty.
    for country in ("HK", "US"):
        try:
            resp = await client.get(
                "https://itunes.apple.com/search",
                params={
                    "term": cleaned,
                    "media": "music",
                    "entity": "song",
                    "limit": "6",
                    "country": country,
                },
                timeout=5.0,
            )
            if resp.status_code != 200:
                continue
            payload = resp.json()
            for item in payload.get("results", []):
                artist = str(item.get("artistName") or "").strip()
                raw_album = str(item.get("collectionName") or "").strip()
                track = str(item.get("trackName") or "").strip()
                if not artist or not raw_album:
                    continue
                album = _PAREN_RE.sub("", raw_album).strip() or raw_album
                key = (artist.lower(), album.lower())
                if key in seen:
                    continue
                seen.add(key)
                hints.append(ResolvedAlbumHint(artist=artist, album=album, track=track))
                if len(hints) >= limit:
                    return hints
            if hints:
                return hints
        except Exception as exc:
            logger.debug("iTunes resolver skipped (%s): %s", country, exc)

    return hints
