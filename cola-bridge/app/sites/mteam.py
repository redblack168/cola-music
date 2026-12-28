from __future__ import annotations

import logging
from typing import Any, Optional

import httpx

from app.config import Settings
from app.models import SiteStatus, TorrentCandidate
from app.quality import assess_quality, is_likely_music_release
from app.resolver import ResolvedAlbumHint
from app.sites.base import PTSiteAdapter, TorrentPayload, validate_bencode_torrent

logger = logging.getLogger("cola_bridge.sites.mteam")

_FREE_DISCOUNTS = {"FREE", "_2X_FREE", "2XFREE", "2X_FREE"}


class MTeamAdapter(PTSiteAdapter):
    """
    M-Team official API v2 adapter using `x-api-key` authentication.
    """

    site_id = "mteam"
    site_name = "M-Team"

    def __init__(self, settings: Settings) -> None:
        self._s = settings

    @property
    def enabled(self) -> bool:
        return bool(self._s.mteam_enabled and self._s.mteam_api_key.strip())

    def _base(self) -> str:
        return self._s.mteam_base_url.rstrip("/")

    def _headers(self) -> dict[str, str]:
        return {
            "x-api-key": self._s.mteam_api_key.strip(),
            "User-Agent": "ColaMusicBridge/1.0",
            "Accept": "application/json",
        }

    async def check_status(self, client: httpx.AsyncClient) -> SiteStatus:
        if not self.enabled:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=False,
                ok=False,
                message="未启用或未配置 x-api-key",
            )
        try:
            resp = await client.post(
                f"{self._base()}/api/member/profile",
                headers=self._headers(),
                timeout=self._s.http_timeout_seconds,
            )
            resp.raise_for_status()
            payload = resp.json()
            if str(payload.get("code")) != "0":
                raise RuntimeError(str(payload.get("message") or "API auth failed"))
            username = (payload.get("data") or {}).get("username") or "OK"
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=True,
                message=f"已登录 ({username})",
            )
        except Exception as exc:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=False,
                message=str(exc),
            )

    async def _search_term(
        self,
        client: httpx.AsyncClient,
        keyword: str,
        categories: list[str],
    ) -> list[dict[str, Any]]:
        body: dict[str, Any] = {
            "mode": "normal",
            "keyword": keyword,
            "pageNumber": 1,
            "pageSize": 25,
            "sortField": "SEEDERS",
            "sortDirection": "DESC",
        }
        if categories:
            body["categories"] = categories

        resp = await client.post(
            f"{self._base()}/api/torrent/search",
            json=body,
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
        )
        resp.raise_for_status()
        payload = resp.json()
        if str(payload.get("code")) != "0":
            raise RuntimeError(f"M-Team search failed: {payload.get('message')}")
        data = payload.get("data") or {}
        return data.get("data") or []

    async def search(
        self,
        client: httpx.AsyncClient,
        query: str,
        album_hints: list[ResolvedAlbumHint],
    ) -> list[TorrentCandidate]:
        if not self.enabled:
            return []

        categories = self._s.mteam_category_list
        terms = [query.strip()]
        for hint in album_hints[:1]:
            if hint.search_term and hint.search_term.lower() != query.strip().lower():
                terms.append(hint.search_term)

        raw_by_id: dict[str, dict[str, Any]] = {}
        for idx, term in enumerate(terms):
            if idx > 0 and len(raw_by_id) >= 6:
                break
            rows = await self._search_term(client, term, categories)
            # If strict music category list returned nothing, retry once without category filter
            if not rows and categories:
                rows = await self._search_term(client, term, [])
            for r in rows:
                tid = str(r.get("id") or "")
                if tid and tid not in raw_by_id:
                    raw_by_id[tid] = r

        out: list[TorrentCandidate] = []
        for item in raw_by_id.values():
            cand = self._parse_item(item)
            if cand is not None:
                out.append(cand)
        return out

    def _parse_item(self, item: dict[str, Any]) -> Optional[TorrentCandidate]:
        tid = str(item.get("id") or "")
        name = str(item.get("name") or "").strip()
        subtitle = str(item.get("smallDescr") or "").strip()
        if not tid or not name:
            return None
        if not is_likely_music_release(name, subtitle):
            return None

        status = item.get("status") or {}
        seeders = int(status.get("seeders") or 0)
        leechers = int(status.get("leechers") or 0)
        discount = str(status.get("discount") or "").upper()
        is_free = discount in _FREE_DISCOUNTS

        try:
            size_bytes = int(item.get("size") or 0)
        except (TypeError, ValueError):
            size_bytes = 0

        qa = assess_quality(
            title=name,
            subtitle=subtitle,
            seeders=seeders,
            is_freeleech=is_free,
        )

        coupon_note = "Free" if is_free else ("50%" if "50" in discount else None)
        return TorrentCandidate(
            site_id=self.site_id,
            site_name=self.site_name,
            torrent_id=tid,
            title=name,
            subtitle=subtitle or None,
            format=qa.format,
            encoding=qa.encoding,
            quality_badge=qa.quality_badge,
            quality_tier=qa.quality_tier,
            is_split_tracks=qa.is_split_tracks,
            quality_score=qa.score,
            size_bytes=size_bytes,
            seeders=seeders,
            leechers=leechers,
            is_freeleech=is_free,
            will_use_coupon=False,
            coupon_note=coupon_note,
            details_url=f"https://kp.m-team.cc/detail/{tid}",
        )

    async def download_torrent(
        self,
        client: httpx.AsyncClient,
        torrent_id: str,
        use_coupon: bool = True,
        download_hint: Optional[str] = None,
    ) -> TorrentPayload:
        if not self.enabled:
            raise RuntimeError("M-Team 未启用或未配置 x-api-key")

        resp = await client.post(
            f"{self._base()}/api/torrent/genDlToken",
            params={"id": torrent_id},
            data={"id": torrent_id},
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
        )
        resp.raise_for_status()
        payload = resp.json()
        if str(payload.get("code")) != "0":
            raise RuntimeError(f"M-Team 获取下载链接失败: {payload.get('message')}")
        dl_url = str(payload.get("data") or "").strip()
        if not dl_url.startswith("http"):
            raise RuntimeError("M-Team 返回的下载链接无效")

        dl_resp = await client.get(
            dl_url,
            headers={"User-Agent": "ColaMusicBridge/1.0"},
            timeout=self._s.http_timeout_seconds,
            follow_redirects=True,
        )
        dl_resp.raise_for_status()
        content = validate_bencode_torrent(dl_resp.content, self.site_name)
        return TorrentPayload(
            filename=f"mteam_{torrent_id}.torrent",
            content=content,
            used_coupon=False,
        )
