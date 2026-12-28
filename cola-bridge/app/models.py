from __future__ import annotations

from typing import Literal, Optional
from pydantic import BaseModel, Field


QualityTier = Literal["dsd", "hi_res", "lossless", "high_lossy", "standard"]
JobStatus = Literal[
    "queued",
    "downloading",
    "importing",
    "scanning",
    "ready",
    "completed",
    "failed",
]


class SiteStatus(BaseModel):
    id: str
    name: str
    enabled: bool
    ok: bool
    message: str = ""
    fl_tokens: Optional[int] = None


class BridgeStatusResponse(BaseModel):
    ok: bool
    version: str = "1.0.0"
    qbittorrent_ok: bool = False
    qbittorrent_version: Optional[str] = None
    qbittorrent_default_save_path: Optional[str] = None
    navidrome_ok: bool = False
    sites: list[SiteStatus] = Field(default_factory=list)


class TorrentCandidate(BaseModel):
    site_id: str
    site_name: str
    torrent_id: str
    title: str
    subtitle: Optional[str] = None
    artist: Optional[str] = None
    album: Optional[str] = None
    year: Optional[int] = None
    format: str = "UNKNOWN"
    encoding: str = ""
    media: Optional[str] = None
    quality_badge: str = "音频"
    quality_tier: QualityTier = "standard"
    is_split_tracks: Optional[bool] = None
    quality_score: int = 0
    size_bytes: int = 0
    seeders: int = 0
    leechers: int = 0
    is_freeleech: bool = False
    will_use_coupon: bool = False
    coupon_note: Optional[str] = None
    download_hint: Optional[str] = None
    details_url: Optional[str] = None
    is_recommended: bool = False


class SearchResponse(BaseModel):
    query: str
    resolved_albums: list[str] = Field(default_factory=list)
    recommended: Optional[TorrentCandidate] = None
    results: list[TorrentCandidate] = Field(default_factory=list)
    site_errors: dict[str, str] = Field(default_factory=dict)


class DownloadRequest(BaseModel):
    site_id: str
    torrent_id: str
    title: str
    query: str = ""
    artist: Optional[str] = None
    album: Optional[str] = None
    use_coupon: bool = True
    download_hint: Optional[str] = None


class DownloadJob(BaseModel):
    job_id: str
    site_id: str
    site_name: str
    torrent_id: str
    torrent_hash: Optional[str] = None
    title: str
    query: str = ""
    artist: Optional[str] = None
    album: Optional[str] = None
    used_coupon: bool = False
    coupon_note: Optional[str] = None
    status: JobStatus = "queued"
    progress: float = 0.0
    download_speed_bps: int = 0
    eta_seconds: int = -1
    save_path: Optional[str] = None
    navidrome_song_id: Optional[str] = None
    navidrome_album_id: Optional[str] = None
    navidrome_match_title: Optional[str] = None
    error: Optional[str] = None
    created_at: int
    updated_at: int
