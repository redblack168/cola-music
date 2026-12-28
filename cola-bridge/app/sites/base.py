from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass
from typing import Optional

import httpx

from app.models import SiteStatus, TorrentCandidate
from app.resolver import ResolvedAlbumHint


@dataclass(frozen=True)
class TorrentPayload:
    filename: str
    content: bytes
    used_coupon: bool = False
    coupon_note: Optional[str] = None


class PTSiteAdapter(ABC):
    site_id: str
    site_name: str

    @property
    @abstractmethod
    def enabled(self) -> bool:
        ...

    @abstractmethod
    async def check_status(self, client: httpx.AsyncClient) -> SiteStatus:
        ...

    @abstractmethod
    async def search(
        self,
        client: httpx.AsyncClient,
        query: str,
        album_hints: list[ResolvedAlbumHint],
    ) -> list[TorrentCandidate]:
        ...

    @abstractmethod
    async def download_torrent(
        self,
        client: httpx.AsyncClient,
        torrent_id: str,
        use_coupon: bool = True,
        download_hint: Optional[str] = None,
    ) -> TorrentPayload:
        ...


def validate_bencode_torrent(content: bytes, site_name: str) -> bytes:
    """Ensure the PT site returned an actual .torrent file rather than a login/CF HTML page."""
    if not content or not content.startswith(b"d"):
        snippet = content[:160].decode("utf-8", errors="ignore").strip()
        raise RuntimeError(
            f"{site_name} 未返回有效的 .torrent 种子文件（可能 Cookie/API Key 失效或触发风控）：{snippet[:80]}"
        )
    return content
