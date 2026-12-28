from __future__ import annotations

from app.config import Settings
from app.sites.base import PTSiteAdapter
from app.sites.dic import DicMusicAdapter
from app.sites.mteam import MTeamAdapter
from app.sites.nexusphp import NexusPhpAdapter


def build_adapters(settings: Settings) -> dict[str, PTSiteAdapter]:
    adapters: list[PTSiteAdapter] = [
        DicMusicAdapter(settings),
        MTeamAdapter(settings),
        NexusPhpAdapter(
            site_id="52pt",
            site_name="52PT",
            enabled=settings.pt52_enabled,
            base_url=settings.pt52_base_url,
            cookie=settings.pt52_cookie,
            passkey=settings.pt52_passkey,
            search_params=settings.pt52_search_params,
            timeout=settings.http_timeout_seconds,
        ),
        NexusPhpAdapter(
            site_id="1ptba",
            site_name="1PTBA",
            enabled=settings.pt1ba_enabled,
            base_url=settings.pt1ba_base_url,
            cookie=settings.pt1ba_cookie,
            passkey=settings.pt1ba_passkey,
            search_params=settings.pt1ba_search_params,
            timeout=settings.http_timeout_seconds,
        ),
    ]
    return {a.site_id: a for a in adapters}
