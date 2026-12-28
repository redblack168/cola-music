from __future__ import annotations

import hashlib
import logging
import secrets
from dataclasses import dataclass
from typing import Any, Optional

import httpx

from app.config import Settings

logger = logging.getLogger("cola_bridge.navidrome")


@dataclass(frozen=True)
class NavidromeMatch:
    song_id: Optional[str] = None
    album_id: Optional[str] = None
    title: Optional[str] = None


class NavidromeClient:
    """Lightweight OpenSubsonic / Navidrome client for triggering rescans and finding indexed songs."""

    def __init__(self, settings: Settings) -> None:
        self._s = settings

    @property
    def configured(self) -> bool:
        return bool(
            self._s.navidrome_url.strip()
            and self._s.navidrome_username.strip()
            and self._s.navidrome_password.strip()
        )

    def _base(self) -> str:
        return self._s.navidrome_url.rstrip("/")

    def _auth_params(self) -> dict[str, str]:
        salt = secrets.token_hex(8)
        token = hashlib.md5(f"{self._s.navidrome_password}{salt}".encode("utf-8")).hexdigest()
        return {
            "u": self._s.navidrome_username,
            "t": token,
            "s": salt,
            "v": "1.16.1",
            "c": "cola-bridge",
            "f": "json",
        }

    async def _call(
        self,
        client: httpx.AsyncClient,
        endpoint: str,
        extra: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        params = self._auth_params()
        if extra:
            params.update({k: str(v) for k, v in extra.items() if v is not None})
        resp = await client.get(
            f"{self._base()}/rest/{endpoint}",
            params=params,
            timeout=self._s.http_timeout_seconds,
        )
        resp.raise_for_status()
        body = resp.json().get("subsonic-response") or {}
        if body.get("status") != "ok":
            err = (body.get("error") or {}).get("message") or "Subsonic error"
            raise RuntimeError(str(err))
        return body

    async def ping(self, client: httpx.AsyncClient) -> bool:
        if not self.configured:
            return False
        try:
            await self._call(client, "ping.view")
            return True
        except Exception as exc:
            logger.warning("Navidrome ping failed: %s", exc)
            return False

    async def start_scan(self, client: httpx.AsyncClient) -> bool:
        if not self.configured:
            return False
        try:
            await self._call(client, "startScan.view")
            return True
        except Exception as exc:
            logger.warning("Navidrome startScan failed: %s", exc)
            return False

    async def search_best_match(
        self,
        client: httpx.AsyncClient,
        query: str,
        artist: Optional[str] = None,
        album: Optional[str] = None,
    ) -> Optional[NavidromeMatch]:
        if not self.configured:
            return None
        terms = [t.strip() for t in (query, album, f"{artist or ''} {album or ''}".strip()) if t and t.strip()]
        seen_terms: set[str] = set()
        for term in terms:
            if term.lower() in seen_terms:
                continue
            seen_terms.add(term.lower())
            try:
                body = await self._call(
                    client,
                    "search3.view",
                    {"query": term, "songCount": 10, "albumCount": 5, "artistCount": 0},
                )
                sr = body.get("searchResult3") or {}
                songs = sr.get("song") or []
                albums = sr.get("album") or []
                if songs:
                    # Pick highest-quality indexed copy (lossless / highest bitRate)
                    best_song = max(
                        songs,
                        key=lambda s: (
                            str(s.get("suffix") or "").lower() in {"flac", "dsf", "dff", "alac", "wav"},
                            int(s.get("bitDepth") or 0),
                            int(s.get("samplingRate") or 0),
                            int(s.get("bitRate") or 0),
                        ),
                    )
                    return NavidromeMatch(
                        song_id=str(best_song.get("id")),
                        album_id=str(best_song.get("albumId")) if best_song.get("albumId") else None,
                        title=str(best_song.get("title") or term),
                    )
                if albums:
                    first_album = albums[0]
                    return NavidromeMatch(
                        song_id=None,
                        album_id=str(first_album.get("id")),
                        title=str(first_album.get("name") or term),
                    )
            except Exception as exc:
                logger.debug("Navidrome search3(%s) failed: %s", term, exc)
        return None
