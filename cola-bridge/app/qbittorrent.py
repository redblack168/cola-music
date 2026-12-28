from __future__ import annotations

import hashlib
import logging
from typing import Any, Optional

import httpx

from app.config import Settings

logger = logging.getLogger("cola_bridge.qbit")

COMPLETED_STATES = {
    "uploading",
    "stalledup",
    "pausedup",
    "stoppedup",
    "forcedup",
    "queuedup",
    "checkingup",
}
ERROR_STATES = {"error", "missingfiles"}


def extract_infohash_v1(torrent_bytes: bytes) -> Optional[str]:
    """
    Pure-Python bencode slice extractor to compute a torrent's SHA-1 infohash
    without adding heavy external bencode packages.
    """
    try:
        info_slice = _find_info_dict_bytes(torrent_bytes)
        if info_slice is None:
            return None
        return hashlib.sha1(info_slice).hexdigest().lower()
    except Exception:
        return None


def _find_info_dict_bytes(data: bytes) -> Optional[bytes]:
    if not data or data[0:1] != b"d":
        return None
    pos = 1
    n = len(data)
    while pos < n and data[pos : pos + 1] != b"e":
        key, pos = _read_bencode_bytes(data, pos)
        val_start = pos
        pos = _skip_bencode_value(data, pos)
        if key == b"info":
            return data[val_start:pos]
    return None


def _read_bencode_bytes(data: bytes, pos: int) -> tuple[bytes, int]:
    colon = data.index(b":", pos)
    length = int(data[pos:colon])
    start = colon + 1
    end = start + length
    return data[start:end], end


def _skip_bencode_value(data: bytes, pos: int) -> int:
    tag = data[pos : pos + 1]
    if tag == b"i":
        return data.index(b"e", pos + 1) + 1
    if tag == b"l":
        pos += 1
        while data[pos : pos + 1] != b"e":
            pos = _skip_bencode_value(data, pos)
        return pos + 1
    if tag == b"d":
        pos += 1
        while data[pos : pos + 1] != b"e":
            _, pos = _read_bencode_bytes(data, pos)
            pos = _skip_bencode_value(data, pos)
        return pos + 1
    _, end = _read_bencode_bytes(data, pos)
    return end


class QBittorrentClient:
    """Async client for fnOS qBittorrent WebUI API v2."""

    def __init__(self, settings: Settings) -> None:
        self._s = settings
        self._client = httpx.AsyncClient(
            base_url=settings.qbit_url.rstrip("/"),
            timeout=settings.http_timeout_seconds,
            follow_redirects=True,
        )
        self._logged_in = False

    async def aclose(self) -> None:
        await self._client.aclose()

    async def login(self) -> None:
        if not self._s.qbit_username and not self._s.qbit_password:
            self._logged_in = True
            return
        resp = await self._client.post(
            "/api/v2/auth/login",
            data={
                "username": self._s.qbit_username,
                "password": self._s.qbit_password,
            },
            headers={"Referer": self._s.qbit_url.rstrip("/")},
        )
        resp.raise_for_status()
        if resp.text.strip().lower() != "ok.":
            raise RuntimeError(f"qBittorrent 登录失败: {resp.text.strip() or '检查用户名和密码'}")
        self._logged_in = True

    async def _request(self, method: str, path: str, **kwargs: Any) -> httpx.Response:
        if not self._logged_in:
            await self.login()
        resp = await self._client.request(method, path, **kwargs)
        if resp.status_code == 403:
            self._logged_in = False
            await self.login()
            resp = await self._client.request(method, path, **kwargs)
        resp.raise_for_status()
        return resp

    async def status(self) -> tuple[bool, Optional[str], Optional[str]]:
        try:
            v_resp = await self._request("GET", "/api/v2/app/version")
            p_resp = await self._request("GET", "/api/v2/app/defaultSavePath")
            return True, v_resp.text.strip(), p_resp.text.strip()
        except Exception as exc:
            logger.warning("qBittorrent status check failed: %s", exc)
            return False, None, None

    async def add_torrent(
        self,
        filename: str,
        torrent_bytes: bytes,
    ) -> Optional[str]:
        """
        Add a .torrent file to fnOS qBittorrent.
        Leaves `savepath` unset when `QBIT_SAVE_PATH` is blank so qBittorrent
        uses its configured default download folder.
        """
        infohash = extract_infohash_v1(torrent_bytes)
        form_data: dict[str, str] = {}
        if self._s.qbit_save_path.strip():
            form_data["savepath"] = self._s.qbit_save_path.strip()
        if self._s.qbit_category.strip():
            form_data["category"] = self._s.qbit_category.strip()
        if self._s.qbit_tag.strip():
            form_data["tags"] = self._s.qbit_tag.strip()

        resp = await self._request(
            "POST",
            "/api/v2/torrents/add",
            data=form_data,
            files={"torrents": (filename, torrent_bytes, "application/x-bittorrent")},
        )
        if resp.text.strip().lower() not in ("ok.", ""):
            raise RuntimeError(f"qBittorrent 添加任务失败: {resp.text.strip()}")
        return infohash

    async def get_torrents(self, hashes: list[str]) -> dict[str, dict[str, Any]]:
        if not hashes:
            return {}
        resp = await self._request(
            "GET",
            "/api/v2/torrents/info",
            params={"hashes": "|".join(hashes)},
        )
        items = resp.json()
        return {str(t.get("hash", "")).lower(): t for t in items if t.get("hash")}

    async def find_recent_tagged(self) -> list[dict[str, Any]]:
        params: dict[str, str] = {"sort": "added_on", "reverse": "true"}
        if self._s.qbit_tag.strip():
            params["tag"] = self._s.qbit_tag.strip()
        resp = await self._request("GET", "/api/v2/torrents/info", params=params)
        return resp.json()
