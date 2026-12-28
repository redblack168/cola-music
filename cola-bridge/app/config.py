from __future__ import annotations

from functools import lru_cache
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # Bridge API security
    bridge_api_key: str = "change-me-in-env"
    bridge_host: str = "0.0.0.0"
    bridge_port: int = 8765
    data_dir: str = "./data"

    # fnOS qBittorrent WebUI
    qbit_url: str = "http://127.0.0.1:8080"
    qbit_username: str = "admin"
    qbit_password: str = ""
    # Leave empty to use qBittorrent's configured default download folder.
    qbit_save_path: str = ""
    qbit_category: str = ""
    qbit_tag: str = "cola-music"

    # Optional same-volume hardlink directory (leave empty if Navidrome/fn音乐
    # directly watches qBittorrent's default download folder).
    hardlink_target_dir: str = ""

    # Navidrome (Subsonic API) for instant library rescan + song ID lookup
    navidrome_url: str = ""
    navidrome_username: str = ""
    navidrome_password: str = ""

    # Metadata helper (resolves song name -> Artist + Album for album-based PT sites)
    enable_album_resolver: bool = True

    # DIC Music (Gazelle)
    dic_enabled: bool = False
    dic_base_url: str = "https://dicmusic.com"
    dic_api_key: str = ""
    dic_cookie: str = ""
    dic_use_fl_token: bool = True
    dic_fl_token_max_size_mb: int = 2048
    dic_best_quality_only: bool = True
    dic_allow_without_token: bool = False

    # M-Team (Official API v2)
    mteam_enabled: bool = False
    mteam_base_url: str = "https://api.m-team.cc"
    mteam_api_key: str = ""
    # Comma-separated M-Team music category IDs (408=Music HQ/Lossless, 434=Music Other).
    # Leave empty to search all categories and filter music releases automatically.
    mteam_categories: str = "408,434"

    # 52PT (NexusPHP)
    pt52_enabled: bool = False
    pt52_base_url: str = "https://52pt.site"
    pt52_cookie: str = ""
    pt52_passkey: str = ""
    pt52_search_params: str = ""

    # 1PTBA (NexusPHP)
    pt1ba_enabled: bool = False
    pt1ba_base_url: str = "https://1ptba.com"
    pt1ba_cookie: str = ""
    pt1ba_passkey: str = ""
    pt1ba_search_params: str = ""

    # Polling & timeouts
    http_timeout_seconds: float = 15.0
    job_poll_interval_seconds: float = 4.0

    @property
    def mteam_category_list(self) -> list[str]:
        return [c.strip() for c in self.mteam_categories.split(",") if c.strip()]


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
