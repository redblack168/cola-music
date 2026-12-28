from __future__ import annotations

import asyncio
import json
import logging
import time
import uuid
from pathlib import Path
from typing import Optional

import httpx

from app.config import Settings
from app.importer import hardlink_into_library
from app.models import DownloadJob, DownloadRequest
from app.navidrome import NavidromeClient
from app.qbittorrent import COMPLETED_STATES, ERROR_STATES, QBittorrentClient
from app.sites.base import PTSiteAdapter

logger = logging.getLogger("cola_bridge.jobs")

ACTIVE_JOB_STATUSES = {"queued", "downloading", "importing", "scanning"}
MAX_STORED_JOBS = 50


class JobManager:
    """Manages PT -> fnOS qBittorrent -> Navidrome scan download jobs."""

    def __init__(
        self,
        settings: Settings,
        qbit: QBittorrentClient,
        navidrome: NavidromeClient,
        adapters: dict[str, PTSiteAdapter],
        http_client: httpx.AsyncClient,
    ) -> None:
        self._s = settings
        self._qbit = qbit
        self._navidrome = navidrome
        self._adapters = adapters
        self._http = http_client
        self._jobs: dict[str, DownloadJob] = {}
        self._scan_started_at: dict[str, float] = {}
        self._lock = asyncio.Lock()
        self._poll_task: Optional[asyncio.Task[None]] = None
        self._state_path = Path(settings.data_dir) / "jobs.json"
        self._load_jobs()

    def _load_jobs(self) -> None:
        try:
            if not self._state_path.exists():
                return
            raw = json.loads(self._state_path.read_text(encoding="utf-8"))
            for item in raw:
                job = DownloadJob.model_validate(item)
                self._jobs[job.job_id] = job
        except Exception as exc:
            logger.warning("Failed to load saved jobs: %s", exc)

    def _save_jobs(self) -> None:
        try:
            self._state_path.parent.mkdir(parents=True, exist_ok=True)
            ordered = sorted(
                self._jobs.values(),
                key=lambda j: j.created_at,
                reverse=True,
            )[:MAX_STORED_JOBS]
            self._jobs = {j.job_id: j for j in ordered}
            self._state_path.write_text(
                json.dumps([j.model_dump() for j in ordered], ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
        except Exception as exc:
            logger.warning("Failed to persist jobs: %s", exc)

    def start(self) -> None:
        if self._poll_task is None or self._poll_task.done():
            self._poll_task = asyncio.create_task(self._poll_loop())

    async def stop(self) -> None:
        if self._poll_task is not None:
            self._poll_task.cancel()
            try:
                await self._poll_task
            except asyncio.CancelledError:
                pass
            self._poll_task = None

    def list_jobs(self) -> list[DownloadJob]:
        return sorted(self._jobs.values(), key=lambda j: j.created_at, reverse=True)

    def get_job(self, job_id: str) -> Optional[DownloadJob]:
        return self._jobs.get(job_id)

    async def delete_job(self, job_id: str) -> bool:
        async with self._lock:
            removed = self._jobs.pop(job_id, None) is not None
            self._scan_started_at.pop(job_id, None)
            if removed:
                self._save_jobs()
            return removed

    async def start_download(self, req: DownloadRequest) -> DownloadJob:
        adapter = self._adapters.get(req.site_id)
        if adapter is None:
            raise ValueError(f"不支持的 PT 站点: {req.site_id}")
        if not adapter.enabled:
            raise RuntimeError(f"{adapter.site_name} 未在 fnOS Bridge 中启用")

        payload = await adapter.download_torrent(
            client=self._http,
            torrent_id=req.torrent_id,
            use_coupon=req.use_coupon,
            download_hint=req.download_hint,
        )
        torrent_hash = await self._qbit.add_torrent(
            filename=payload.filename,
            torrent_bytes=payload.content,
        )

        now = int(time.time())
        job = DownloadJob(
            job_id=uuid.uuid4().hex[:12],
            site_id=adapter.site_id,
            site_name=adapter.site_name,
            torrent_id=req.torrent_id,
            torrent_hash=torrent_hash,
            title=req.title,
            query=req.query or req.title,
            artist=req.artist,
            album=req.album,
            used_coupon=payload.used_coupon,
            coupon_note=payload.coupon_note,
            status="downloading",
            progress=0.0,
            created_at=now,
            updated_at=now,
        )
        async with self._lock:
            self._jobs[job.job_id] = job
            self._save_jobs()
        return job

    async def _poll_loop(self) -> None:
        while True:
            try:
                await self.poll_once()
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                logger.warning("Job poll iteration failed: %s", exc)
            await asyncio.sleep(self._s.job_poll_interval_seconds)

    async def poll_once(self) -> None:
        active = [j for j in self._jobs.values() if j.status in ACTIVE_JOB_STATUSES]
        if not active:
            return

        hashes = [j.torrent_hash for j in active if j.torrent_hash and j.status in ("queued", "downloading")]
        qbit_map: dict[str, dict] = {}
        if hashes:
            try:
                qbit_map = await self._qbit.get_torrents(hashes)
            except Exception as exc:
                logger.debug("qBittorrent poll error: %s", exc)

        changed = False
        now = int(time.time())

        for job in active:
            if job.status in ("queued", "downloading"):
                info = qbit_map.get(job.torrent_hash or "")
                if info is None:
                    continue
                state = str(info.get("state") or "").lower()
                progress = float(info.get("progress") or 0.0)
                speed = int(info.get("dlspeed") or 0)
                eta = int(info.get("eta") or -1)
                save_path = str(info.get("content_path") or info.get("save_path") or "") or None

                if state in ERROR_STATES:
                    job.status = "failed"
                    job.error = f"qBittorrent 任务异常 ({state})"
                    job.updated_at = now
                    changed = True
                    continue

                if progress >= 0.9999 or state in COMPLETED_STATES:
                    job.progress = 1.0
                    job.download_speed_bps = 0
                    job.eta_seconds = 0
                    job.save_path = save_path
                    job.updated_at = now
                    await self._on_download_finished(job)
                    changed = True
                else:
                    if abs(job.progress - progress) > 0.001 or job.download_speed_bps != speed:
                        job.progress = progress
                        job.download_speed_bps = speed
                        job.eta_seconds = eta
                        job.save_path = save_path
                        job.updated_at = now
                        changed = True

            elif job.status == "scanning":
                match = await self._navidrome.search_best_match(
                    self._http,
                    query=job.query,
                    artist=job.artist,
                    album=job.album,
                )
                if match and (match.song_id or match.album_id):
                    job.status = "ready"
                    job.navidrome_song_id = match.song_id
                    job.navidrome_album_id = match.album_id
                    job.navidrome_match_title = match.title
                    job.updated_at = now
                    self._scan_started_at.pop(job.job_id, None)
                    changed = True
                else:
                    started = self._scan_started_at.get(job.job_id, time.time())
                    if time.time() - started > 90.0:
                        # Scan finished or took longer; mark completed so client can still search & play
                        job.status = "completed"
                        job.updated_at = now
                        self._scan_started_at.pop(job.job_id, None)
                        changed = True

        if changed:
            async with self._lock:
                self._save_jobs()

    async def _on_download_finished(self, job: DownloadJob) -> None:
        if self._s.hardlink_target_dir.strip() and job.save_path:
            job.status = "importing"
            try:
                await asyncio.to_thread(
                    hardlink_into_library,
                    job.save_path,
                    self._s.hardlink_target_dir.strip(),
                )
            except Exception as exc:
                logger.warning("Hardlink import failed for %s: %s", job.job_id, exc)

        if self._navidrome.configured:
            job.status = "scanning"
            self._scan_started_at[job.job_id] = time.time()
            await self._navidrome.start_scan(self._http)
            # Quick immediate check in case Navidrome already picked up the file
            match = await self._navidrome.search_best_match(
                self._http,
                query=job.query,
                artist=job.artist,
                album=job.album,
            )
            if match and (match.song_id or match.album_id):
                job.status = "ready"
                job.navidrome_song_id = match.song_id
                job.navidrome_album_id = match.album_id
                job.navidrome_match_title = match.title
                self._scan_started_at.pop(job.job_id, None)
        else:
            job.status = "completed"
