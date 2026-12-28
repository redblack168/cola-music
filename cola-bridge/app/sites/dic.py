from __future__ import annotations

import html
import logging
from typing import Any, Optional

import httpx

from app.config import Settings
from app.models import SiteStatus, TorrentCandidate
from app.quality import assess_quality
from app.resolver import ResolvedAlbumHint
from app.sites.base import PTSiteAdapter, TorrentPayload, validate_bencode_torrent

logger = logging.getLogger("cola_bridge.sites.dic")


class DicMusicAdapter(PTSiteAdapter):
    """
    DIC Music (Gazelle) adapter.

    Features:
    - Supports Gazelle API Key (`Authorization: <key>`) or browser session Cookie.
    - Best-quality-only mode: selects the top lossless/highest-fidelity torrent per release group.
    - FL coupon (`usetoken=1`) guardrails: verifies freeleech status, remaining FL token balance,
      and token size cap before downloading.
    """

    site_id = "dic"
    site_name = "DIC Music"

    def __init__(self, settings: Settings) -> None:
        self._s = settings

    @property
    def enabled(self) -> bool:
        return bool(
            self._s.dic_enabled
            and (self._s.dic_api_key.strip() or self._s.dic_cookie.strip())
        )

    def _base(self) -> str:
        return self._s.dic_base_url.rstrip("/")

    def _headers(self) -> dict[str, str]:
        headers = {
            "User-Agent": "ColaMusicBridge/1.0 (+https://github.com/redblack168/cola-music)",
            "Accept": "application/json",
        }
        if self._s.dic_api_key.strip():
            headers["Authorization"] = self._s.dic_api_key.strip()
        elif self._s.dic_cookie.strip():
            headers["Cookie"] = self._s.dic_cookie.strip()
        return headers

    async def _fetch_index(self, client: httpx.AsyncClient) -> dict[str, Any]:
        resp = await client.get(
            f"{self._base()}/ajax.php",
            params={"action": "index"},
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
        )
        resp.raise_for_status()
        data = resp.json()
        if data.get("status") != "success":
            raise RuntimeError(f"DIC index failed: {data.get('error') or 'unknown error'}")
        return data.get("response") or {}

    @staticmethod
    def _extract_fl_tokens(index_resp: dict[str, Any]) -> Optional[int]:
        stats = index_resp.get("userstats") or {}
        for key in ("flTokens", "fl_tokens", "tokens", "giftTokens"):
            val = stats.get(key)
            if val is not None:
                try:
                    return int(val)
                except (TypeError, ValueError):
                    pass
        for key in ("flTokens", "tokens"):
            val = index_resp.get(key)
            if val is not None:
                try:
                    return int(val)
                except (TypeError, ValueError):
                    pass
        return None

    async def check_status(self, client: httpx.AsyncClient) -> SiteStatus:
        if not self.enabled:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=False,
                ok=False,
                message="未启用或未配置 API Key / Cookie",
            )
        try:
            idx = await self._fetch_index(client)
            user = idx.get("username") or "OK"
            tokens = self._extract_fl_tokens(idx)
            token_msg = f" · 优惠券 {tokens} 张" if tokens is not None else ""
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=True,
                message=f"已登录 ({user}){token_msg}",
                fl_tokens=tokens,
            )
        except Exception as exc:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=False,
                message=str(exc),
            )

    async def _browse(self, client: httpx.AsyncClient, term: str) -> list[dict[str, Any]]:
        resp = await client.get(
            f"{self._base()}/ajax.php",
            params={
                "action": "browse",
                "searchstr": term,
                "order_by": "seeders",
                "order_way": "desc",
            },
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
        )
        resp.raise_for_status()
        payload = resp.json()
        if payload.get("status") != "success":
            raise RuntimeError(f"DIC search failed: {payload.get('error') or 'unknown'}")
        return (payload.get("response") or {}).get("results") or []

    async def search(
        self,
        client: httpx.AsyncClient,
        query: str,
        album_hints: list[ResolvedAlbumHint],
    ) -> list[TorrentCandidate]:
        if not self.enabled:
            return []

        fl_tokens: Optional[int] = None
        try:
            idx = await self._fetch_index(client)
            fl_tokens = self._extract_fl_tokens(idx)
        except Exception as exc:
            logger.debug("DIC index lookup failed during search: %s", exc)

        # Query direct term first; if few results, also query top resolved album hints
        search_terms: list[str] = [query.strip()]
        for hint in album_hints[:2]:
            for term in (hint.search_term, hint.album):
                if term and term.lower() not in {t.lower() for t in search_terms}:
                    search_terms.append(term)

        groups_by_id: dict[str, dict[str, Any]] = {}
        for idx_term, term in enumerate(search_terms):
            if idx_term > 0 and len(groups_by_id) >= 6:
                break
            groups = await self._browse(client, term)
            for g in groups:
                gid = str(g.get("groupId") or "")
                if gid and gid not in groups_by_id:
                    groups_by_id[gid] = g

        max_token_bytes = self._s.dic_fl_token_max_size_mb * 1024 * 1024
        candidates: list[TorrentCandidate] = []

        for group in groups_by_id.values():
            group_candidates = self._parse_group(group, fl_tokens, max_token_bytes)
            if not group_candidates:
                continue
            if self._s.dic_best_quality_only:
                best = max(
                    group_candidates,
                    key=lambda c: (c.seeders > 0, c.quality_score, c.seeders),
                )
                candidates.append(best)
            else:
                candidates.extend(group_candidates)

        return candidates

    def _parse_group(
        self,
        group: dict[str, Any],
        fl_tokens: Optional[int],
        max_token_bytes: int,
    ) -> list[TorrentCandidate]:
        artist = html.unescape(str(group.get("artist") or "")).strip() or None
        album = html.unescape(str(group.get("groupName") or "")).strip()
        group_id = str(group.get("groupId") or "")
        year = group.get("groupYear")
        try:
            year_int = int(year) if year else None
        except (TypeError, ValueError):
            year_int = None

        torrents = group.get("torrents") or []
        out: list[TorrentCandidate] = []
        for t in torrents:
            tid = str(t.get("torrentId") or "")
            if not tid:
                continue
            fmt = str(t.get("format") or "FLAC").upper()
            enc = str(t.get("encoding") or "")
            media = str(t.get("media") or "") or None
            size_bytes = int(t.get("size") or 0)
            seeders = int(t.get("seeders") or 0)
            leechers = int(t.get("leechers") or 0)
            is_free = bool(
                t.get("isFreeleech")
                or t.get("isNeutralLeech")
                or t.get("isPersonalFreeleech")
            )
            has_log = bool(t.get("hasLog"))
            log_score = int(t.get("logScore") or 0) if has_log else None
            has_cue = bool(t.get("hasCue"))
            remaster = html.unescape(str(t.get("remasterTitle") or "")).strip()

            title = f"{artist} - {album}" if artist else album
            sub_parts = [p for p in (media, fmt, enc, remaster) if p]
            if has_log and log_score is not None:
                sub_parts.append(f"Log {log_score}%")
            subtitle = " / ".join(sub_parts)

            qa = assess_quality(
                title=title,
                subtitle=subtitle,
                fmt=fmt,
                encoding=enc,
                media=media,
                seeders=seeders,
                is_freeleech=is_free,
                log_score=log_score,
                has_cue=has_cue,
            )

            # Determine FL coupon eligibility
            will_use_coupon = False
            coupon_note: Optional[str] = None
            if is_free:
                coupon_note = "已免费（无需优惠券）"
            elif self._s.dic_use_fl_token:
                if max_token_bytes > 0 and size_bytes > max_token_bytes:
                    coupon_note = f"超过优惠券上限 ({self._s.dic_fl_token_max_size_mb}MB)"
                elif fl_tokens is not None and fl_tokens <= 0:
                    coupon_note = "DIC 优惠券余额为 0"
                else:
                    will_use_coupon = True
                    coupon_note = (
                        f"使用 DIC 优惠券 (余 {fl_tokens})"
                        if fl_tokens is not None
                        else "使用 DIC 优惠券"
                    )

            out.append(
                TorrentCandidate(
                    site_id=self.site_id,
                    site_name=self.site_name,
                    torrent_id=tid,
                    title=title,
                    subtitle=subtitle,
                    artist=artist,
                    album=album,
                    year=year_int,
                    format=qa.format,
                    encoding=qa.encoding,
                    media=media,
                    quality_badge=qa.quality_badge,
                    quality_tier=qa.quality_tier,
                    is_split_tracks=True,  # DIC strictly distributes individual track FLACs
                    quality_score=qa.score,
                    size_bytes=size_bytes,
                    seeders=seeders,
                    leechers=leechers,
                    is_freeleech=is_free,
                    will_use_coupon=will_use_coupon,
                    coupon_note=coupon_note,
                    details_url=f"{self._base()}/torrents.php?id={group_id}&torrentid={tid}",
                )
            )
        return out

    async def download_torrent(
        self,
        client: httpx.AsyncClient,
        torrent_id: str,
        use_coupon: bool = True,
        download_hint: Optional[str] = None,
    ) -> TorrentPayload:
        if not self.enabled:
            raise RuntimeError("DIC Music 未启用或未配置凭据")

        idx = await self._fetch_index(client)
        fl_tokens = self._extract_fl_tokens(idx)
        authkey = str(idx.get("authkey") or "")
        passkey = str(idx.get("passkey") or "")

        # Fetch fresh torrent metadata to verify freeleech status & size before spending a coupon
        t_resp = await client.get(
            f"{self._base()}/ajax.php",
            params={"action": "torrent", "id": torrent_id},
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
        )
        t_resp.raise_for_status()
        t_json = t_resp.json()
        torrent_info = (t_json.get("response") or {}).get("torrent") or {}
        size_bytes = int(torrent_info.get("size") or 0)
        already_free = bool(
            torrent_info.get("freeTorrent")
            or torrent_info.get("isFreeleech")
            or torrent_info.get("isNeutralLeech")
            or torrent_info.get("isPersonalFreeleech")
        )

        want_coupon = bool(use_coupon and self._s.dic_use_fl_token)
        apply_token = False
        coupon_note: Optional[str] = None
        max_token_bytes = self._s.dic_fl_token_max_size_mb * 1024 * 1024

        if already_free:
            apply_token = False
            coupon_note = "种子已免费，未消耗 DIC 优惠券"
        elif want_coupon:
            if max_token_bytes > 0 and size_bytes > max_token_bytes:
                if not self._s.dic_allow_without_token:
                    raise RuntimeError(
                        f"种子大小 ({size_bytes // (1024 * 1024)}MB) 超过 DIC 优惠券上限 "
                        f"({self._s.dic_fl_token_max_size_mb}MB)，已阻止直接下载以保护分享率"
                    )
                coupon_note = "超出优惠券大小上限，已按普通方式下载"
            elif fl_tokens is not None and fl_tokens <= 0:
                if not self._s.dic_allow_without_token:
                    raise RuntimeError("DIC 优惠券余额为 0，已阻止直接下载以保护分享率")
                coupon_note = "优惠券不足，已按普通方式下载"
            else:
                apply_token = True
                remaining_after = (fl_tokens - 1) if fl_tokens is not None else None
                coupon_note = (
                    f"已使用 1 张 DIC 优惠券（剩余约 {remaining_after} 张）"
                    if remaining_after is not None
                    else "已使用 DIC 优惠券 (usetoken=1)"
                )

        if self._s.dic_api_key.strip():
            params: dict[str, Any] = {"action": "download", "id": torrent_id}
            if apply_token:
                params["usetoken"] = "1"
            dl_url = f"{self._base()}/ajax.php"
        else:
            params = {"action": "download", "id": torrent_id}
            if authkey:
                params["authkey"] = authkey
            if passkey:
                params["torrent_pass"] = passkey
            if apply_token:
                params["usetoken"] = "1"
            dl_url = f"{self._base()}/torrents.php"

        dl_resp = await client.get(
            dl_url,
            params=params,
            headers=self._headers(),
            timeout=self._s.http_timeout_seconds,
            follow_redirects=True,
        )
        dl_resp.raise_for_status()
        content = validate_bencode_torrent(dl_resp.content, self.site_name)
        return TorrentPayload(
            filename=f"dic_{torrent_id}.torrent",
            content=content,
            used_coupon=apply_token,
            coupon_note=coupon_note,
        )
