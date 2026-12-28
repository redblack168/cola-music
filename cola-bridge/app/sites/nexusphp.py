from __future__ import annotations

import logging
import re
from typing import Optional
from urllib.parse import parse_qsl, urlencode, urljoin

from bs4 import BeautifulSoup
import httpx

from app.models import SiteStatus, TorrentCandidate
from app.quality import assess_quality, is_likely_music_release
from app.resolver import ResolvedAlbumHint
from app.sites.base import PTSiteAdapter, TorrentPayload, validate_bencode_torrent

logger = logging.getLogger("cola_bridge.sites.nexusphp")

_ID_RE = re.compile(r"(?:details|download)\.php\?[^\"']*?\bid=(\d+)")
_SIZE_RE = re.compile(r"\b(\d+(?:\.\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB|KB|KiB|B)\b", re.I)
_SIZE_CELL_RE = re.compile(r"^\s*(\d+(?:\.\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB|KB|KiB|B)\s*$", re.I)
_SIZE_MULT = {
    "B": 1,
    "KB": 1024,
    "KIB": 1024,
    "MB": 1024**2,
    "MIB": 1024**2,
    "GB": 1024**3,
    "GIB": 1024**3,
    "TB": 1024**4,
    "TIB": 1024**4,
}


def parse_size_bytes(text: str) -> int:
    m = _SIZE_RE.search(text.replace(",", ""))
    if not m:
        return 0
    val = float(m.group(1))
    unit = m.group(2).upper()
    return int(val * _SIZE_MULT.get(unit, 1))


class NexusPhpAdapter(PTSiteAdapter):
    """
    Generic NexusPHP adapter used for 52PT and 1PTBA.
    Authenticates with user's browser Cookie (+ optional passkey for .torrent download).
    """

    def __init__(
        self,
        site_id: str,
        site_name: str,
        enabled: bool,
        base_url: str,
        cookie: str,
        passkey: str = "",
        search_params: str = "",
        timeout: float = 15.0,
    ) -> None:
        self.site_id = site_id
        self.site_name = site_name
        self._enabled = enabled
        self._base_url = base_url.rstrip("/")
        self._cookie = cookie.strip()
        self._passkey = passkey.strip()
        self._search_params = search_params.strip()
        self._timeout = timeout

    @property
    def enabled(self) -> bool:
        return bool(self._enabled and self._cookie)

    def _headers(self) -> dict[str, str]:
        return {
            "Cookie": self._cookie,
            "User-Agent": (
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
            ),
            "Referer": f"{self._base_url}/torrents.php",
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
        }

    async def check_status(self, client: httpx.AsyncClient) -> SiteStatus:
        if not self.enabled:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=False,
                ok=False,
                message="未启用或未配置 Cookie",
            )
        try:
            resp = await client.get(
                f"{self._base_url}/index.php",
                headers=self._headers(),
                timeout=self._timeout,
                follow_redirects=True,
            )
            resp.raise_for_status()
            if "login.php" in str(resp.url) or "logout.php" not in resp.text:
                return SiteStatus(
                    id=self.site_id,
                    name=self.site_name,
                    enabled=True,
                    ok=False,
                    message="Cookie 已失效或需要重新登录",
                )
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=True,
                message="Cookie 有效",
            )
        except Exception as exc:
            return SiteStatus(
                id=self.site_id,
                name=self.site_name,
                enabled=True,
                ok=False,
                message=str(exc),
            )

    async def search(
        self,
        client: httpx.AsyncClient,
        query: str,
        album_hints: list[ResolvedAlbumHint],
    ) -> list[TorrentCandidate]:
        if not self.enabled:
            return []

        terms = [query.strip()]
        for hint in album_hints[:1]:
            if hint.search_term and hint.search_term.lower() != query.strip().lower():
                terms.append(hint.search_term)

        seen_ids: set[str] = set()
        results: list[TorrentCandidate] = []
        for idx, term in enumerate(terms):
            if idx > 0 and len(results) >= 6:
                break
            params: list[tuple[str, str]] = [
                ("search", term),
                ("incldead", "0"),
                ("sort", "7"),
                ("type", "desc"),
            ]
            if self._search_params:
                params.extend(parse_qsl(self._search_params.lstrip("&?")))

            url = f"{self._base_url}/torrents.php?{urlencode(params)}"
            resp = await client.get(
                url,
                headers=self._headers(),
                timeout=self._timeout,
                follow_redirects=True,
            )
            resp.raise_for_status()
            if "login.php" in str(resp.url):
                raise RuntimeError(f"{self.site_name} Cookie 已过期")

            for cand in self.parse_torrents_html(resp.text):
                if cand.torrent_id not in seen_ids:
                    seen_ids.add(cand.torrent_id)
                    results.append(cand)
        return results

    def parse_torrents_html(self, html_doc: str) -> list[TorrentCandidate]:
        soup = BeautifulSoup(html_doc, "html.parser")
        table = soup.select_one("table.torrents")
        if table is None:
            return []

        candidates: list[TorrentCandidate] = []
        for row in table.find_all("tr", recursive=False):
            # Some NexusPHP templates wrap rows in <tbody>
            pass
        rows = table.select("tr")
        for row in rows[1:]:
            name_table = row.select_one("table.torrentname")
            if name_table is None:
                continue

            details_a = name_table.select_one("a[href*='details.php']")
            if details_a is None:
                continue
            href = str(details_a.get("href") or "")
            m = _ID_RE.search(href)
            if not m:
                continue
            tid = m.group(1)

            title = (details_a.get("title") or details_a.get_text(" ", strip=True) or "").strip()
            # Subtitle usually sits in the same td after <br> or inside a <span>/second text line
            embedded_td = details_a.parent
            full_text = embedded_td.get_text("\n", strip=True) if embedded_td else title
            lines = [ln.strip() for ln in full_text.splitlines() if ln.strip()]
            subtitle = lines[-1] if len(lines) > 1 and lines[-1] != title else ""

            if not is_likely_music_release(title, subtitle):
                continue

            is_free = bool(
                name_table.select_one(
                    "img.pro_free, img.pro_free2up, img[alt*='Free' i], span.free, font.free"
                )
            )
            is_half = bool(name_table.select_one("img.pro_50pctdown, img[alt*='50%' i]"))

            # Extract size, seeders, leechers from outer row cells
            tds = row.find_all("td", recursive=False)
            size_bytes = 0
            seeders = 0
            leechers = 0

            for td in tds:
                if td.select_one("table.torrentname") is not None:
                    continue
                txt = td.get_text(" ", strip=True)
                if not size_bytes and _SIZE_CELL_RE.match(txt):
                    size_bytes = parse_size_bytes(txt)

            seed_a = row.select_one("a[href*='#seeders']")
            leech_a = row.select_one("a[href*='#leechers']")
            if seed_a:
                seeders = _safe_int(seed_a.get_text(strip=True))
            if leech_a:
                leechers = _safe_int(leech_a.get_text(strip=True))

            # Fallback for templates where 0 seeders/leechers are plain text spans
            if seed_a is None and len(tds) >= 8:
                seeders = _safe_int(tds[-4].get_text(strip=True))
                leechers = _safe_int(tds[-3].get_text(strip=True))

            dl_a = row.select_one("a[href*='download.php']")
            dl_hint = urljoin(f"{self._base_url}/", str(dl_a.get("href"))) if dl_a else None

            qa = assess_quality(
                title=title,
                subtitle=subtitle,
                seeders=seeders,
                is_freeleech=is_free,
            )

            candidates.append(
                TorrentCandidate(
                    site_id=self.site_id,
                    site_name=self.site_name,
                    torrent_id=tid,
                    title=title,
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
                    coupon_note="Free" if is_free else ("50%" if is_half else None),
                    download_hint=dl_hint,
                    details_url=urljoin(f"{self._base_url}/", href),
                )
            )
        return candidates

    async def download_torrent(
        self,
        client: httpx.AsyncClient,
        torrent_id: str,
        use_coupon: bool = True,
        download_hint: Optional[str] = None,
    ) -> TorrentPayload:
        if not self.enabled:
            raise RuntimeError(f"{self.site_name} 未启用或未配置 Cookie")

        if download_hint and download_hint.startswith(self._base_url):
            url = download_hint
        else:
            url = f"{self._base_url}/download.php?id={torrent_id}"
            if self._passkey:
                url = f"{url}&passkey={self._passkey}"

        resp = await client.get(
            url,
            headers=self._headers(),
            timeout=self._timeout,
            follow_redirects=True,
        )
        resp.raise_for_status()
        content = validate_bencode_torrent(resp.content, self.site_name)
        return TorrentPayload(
            filename=f"{self.site_id}_{torrent_id}.torrent",
            content=content,
            used_coupon=False,
        )


def _safe_int(val: str) -> int:
    digits = re.sub(r"[^\d]", "", val)
    return int(digits) if digits else 0
