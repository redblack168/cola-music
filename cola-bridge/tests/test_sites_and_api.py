from __future__ import annotations

import hashlib
import pytest
import httpx

from app.config import Settings
from app.qbittorrent import extract_infohash_v1
from app.sites.dic import DicMusicAdapter
from app.sites.mteam import MTeamAdapter
from app.sites.nexusphp import NexusPhpAdapter, parse_size_bytes


def _sample_torrent_bytes() -> bytes:
    info_dict = b"d4:name9:album.txt12:piece lengthi16384e6:pieces20:01234567890123456789e"
    return b"d8:announce15:http://test/ann4:info" + info_dict + b"e"


def test_extract_infohash_v1_matches_sha1_of_info_dict():
    raw = _sample_torrent_bytes()
    info_dict = b"d4:name9:album.txt12:piece lengthi16384e6:pieces20:01234567890123456789e"
    expected = hashlib.sha1(info_dict).hexdigest().lower()
    assert extract_infohash_v1(raw) == expected


def test_dic_parse_group_best_quality_and_coupon_flags():
    settings = Settings(
        dic_enabled=True,
        dic_api_key="test-key",
        dic_use_fl_token=True,
        dic_fl_token_max_size_mb=2048,
        dic_best_quality_only=True,
    )
    adapter = DicMusicAdapter(settings)
    group = {
        "groupId": 100,
        "artist": "Jay Chou",
        "groupName": "Ye Hui Mei",
        "groupYear": 2003,
        "torrents": [
            {
                "torrentId": 11,
                "format": "MP3",
                "encoding": "320",
                "media": "CD",
                "size": 100 * 1024 * 1024,
                "seeders": 40,
                "leechers": 1,
                "isFreeleech": False,
            },
            {
                "torrentId": 12,
                "format": "FLAC",
                "encoding": "24bit Lossless",
                "media": "WEB",
                "size": 600 * 1024 * 1024,
                "seeders": 15,
                "leechers": 2,
                "isFreeleech": False,
                "hasLog": False,
            },
        ],
    }
    parsed = adapter._parse_group(group, fl_tokens=10, max_token_bytes=2048 * 1024 * 1024)
    best = max(parsed, key=lambda c: (c.seeders > 0, c.quality_score, c.seeders))
    assert best.torrent_id == "12"
    assert best.quality_tier == "hi_res"
    assert best.will_use_coupon is True
    assert "优惠券" in (best.coupon_note or "")


@pytest.mark.asyncio
async def test_dic_download_applies_usetoken_and_blocks_when_zero_tokens():
    torrent_bytes = _sample_torrent_bytes()
    captured_urls: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured_urls.append(str(request.url))
        action = request.url.params.get("action")
        if action == "index":
            return httpx.Response(200, json={"status": "success", "response": {"userstats": {"flTokens": 5}}})
        if action == "torrent":
            return httpx.Response(
                200,
                json={"status": "success", "response": {"torrent": {"size": 300 * 1024 * 1024, "freeTorrent": False}}},
            )
        if action == "download":
            return httpx.Response(200, content=torrent_bytes)
        return httpx.Response(404)

    settings = Settings(dic_enabled=True, dic_api_key="test-key", dic_use_fl_token=True)
    adapter = DicMusicAdapter(settings)
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as client:
        payload = await adapter.download_torrent(client, "999", use_coupon=True)
        assert payload.used_coupon is True
        assert any("usetoken=1" in u for u in captured_urls)

    # Now test 0 tokens guardrail
    def zero_token_handler(request: httpx.Request) -> httpx.Response:
        action = request.url.params.get("action")
        if action == "index":
            return httpx.Response(200, json={"status": "success", "response": {"userstats": {"flTokens": 0}}})
        if action == "torrent":
            return httpx.Response(
                200,
                json={"status": "success", "response": {"torrent": {"size": 300 * 1024 * 1024, "freeTorrent": False}}},
            )
        return httpx.Response(404)

    async with httpx.AsyncClient(transport=httpx.MockTransport(zero_token_handler)) as client:
        with pytest.raises(RuntimeError, match="优惠券余额为 0"):
            await adapter.download_torrent(client, "999", use_coupon=True)


def test_mteam_parse_item_filters_video_and_scores_flac():
    adapter = MTeamAdapter(Settings(mteam_enabled=True, mteam_api_key="mt-key"))
    music = adapter._parse_item(
        {
            "id": "555",
            "name": "Jay Chou - Ye Hui Mei 2003 FLAC 24bit 96kHz",
            "smallDescr": "周杰伦 叶惠美 分轨无损",
            "size": "524288000",
            "status": {"seeders": "42", "leechers": "3", "discount": "FREE"},
        }
    )
    assert music is not None
    assert music.site_id == "mteam"
    assert music.quality_tier == "hi_res"
    assert music.is_freeleech is True
    assert music.seeders == 42

    video = adapter._parse_item(
        {
            "id": "556",
            "name": "Some Movie 2024 2160p BluRay x265",
            "smallDescr": "4K 电影",
            "size": "15000000000",
            "status": {"seeders": "100", "leechers": "5", "discount": "FREE"},
        }
    )
    assert video is None


def test_nexusphp_parses_52pt_and_1ptba_html_table():
    sample_html = """
    <table class="torrents">
      <tr><th>Cat</th><th>Name</th><th>Size</th><th>Seeders</th><th>Leechers</th></tr>
      <tr>
        <td>Music</td>
        <td>
          <table class="torrentname">
            <tr><td>
              <a title="周杰伦 - 范特西 [FLAC 16bit 44.1kHz 分轨]" href="details.php?id=88123&hit=1">
                <b>周杰伦 - 范特西 [FLAC 16bit 44.1kHz 分轨]</b>
              </a>
              <img class="pro_free" alt="Free" />
              <br />无损分轨专辑
            </td></tr>
          </table>
        </td>
        <td>412.50 MB</td>
        <td><a href="details.php?id=88123#seeders">27</a></td>
        <td><a href="details.php?id=88123#leechers">4</a></td>
      </tr>
    </table>
    """
    adapter = NexusPhpAdapter(
        site_id="52pt",
        site_name="52PT",
        enabled=True,
        base_url="https://52pt.site",
        cookie="c_secure_uid=1",
    )
    items = adapter.parse_torrents_html(sample_html)
    assert len(items) == 1
    it = items[0]
    assert it.torrent_id == "88123"
    assert it.site_id == "52pt"
    assert it.quality_tier == "lossless"
    assert it.is_freeleech is True
    assert it.seeders == 27
    assert it.leechers == 4
    assert it.size_bytes == parse_size_bytes("412.50 MB")


def test_fastapi_health_and_api_key_guard(tmp_path):
    from fastapi.testclient import TestClient
    from app.main import create_app

    app = create_app(
        Settings(
            bridge_api_key="super-secret-key",
            data_dir=str(tmp_path),
            enable_album_resolver=False,
        )
    )
    with TestClient(app) as client:
        assert client.get("/health").status_code == 200
        assert client.get("/api/v1/jobs").status_code == 401
        assert client.get("/api/v1/jobs", headers={"X-Bridge-Key": "wrong"}).status_code == 401
        ok = client.get("/api/v1/jobs", headers={"X-Bridge-Key": "super-secret-key"})
        assert ok.status_code == 200
        assert ok.json() == []


@pytest.mark.asyncio
async def test_qbit_add_torrent_omits_savepath_when_using_default_folder():
    from app.qbittorrent import QBittorrentClient

    captured_body = b""

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal captured_body
        if request.url.path == "/api/v2/auth/login":
            return httpx.Response(200, text="Ok.")
        if request.url.path == "/api/v2/torrents/add":
            captured_body = request.content
            return httpx.Response(200, text="Ok.")
        return httpx.Response(404)

    qbit = QBittorrentClient(
        Settings(
            qbit_url="http://127.0.0.1:8080",
            qbit_username="admin",
            qbit_password="pw",
            qbit_save_path="",
            qbit_tag="cola-music",
        )
    )
    await qbit.aclose()
    qbit._client = httpx.AsyncClient(
        base_url="http://127.0.0.1:8080",
        transport=httpx.MockTransport(handler),
    )
    infohash = await qbit.add_torrent("test.torrent", _sample_torrent_bytes())
    await qbit.aclose()

    assert infohash is not None
    assert b'name="tags"' in captured_body
    assert b"cola-music" in captured_body
    assert b'name="savepath"' not in captured_body

