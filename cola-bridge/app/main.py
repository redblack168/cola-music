from __future__ import annotations

import asyncio
import hmac
import logging
from contextlib import asynccontextmanager
from typing import Optional

import httpx
from fastapi import Depends, FastAPI, Header, HTTPException, Query

from app.config import Settings, get_settings
from app.models import (
    BridgeStatusResponse,
    DownloadJob,
    DownloadRequest,
    SearchResponse,
    TorrentCandidate,
)
from app.navidrome import NavidromeClient
from app.qbittorrent import QBittorrentClient
from app.quality import rank_candidates
from app.resolver import resolve_song_to_albums
from app.sites import build_adapters
from app.sites.base import PTSiteAdapter
from app.tracker_manager import JobManager

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("cola_bridge")


class BridgeContainer:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.http = httpx.AsyncClient(
            timeout=settings.http_timeout_seconds,
            follow_redirects=True,
        )
        self.qbit = QBittorrentClient(settings)
        self.navidrome = NavidromeClient(settings)
        self.adapters: dict[str, PTSiteAdapter] = build_adapters(settings)
        self.jobs = JobManager(
            settings=settings,
            qbit=self.qbit,
            navidrome=self.navidrome,
            adapters=self.adapters,
            http_client=self.http,
        )

    async def start(self) -> None:
        self.jobs.start()

    async def stop(self) -> None:
        await self.jobs.stop()
        await self.qbit.aclose()
        await self.http.aclose()


def create_app(settings: Optional[Settings] = None) -> FastAPI:
    cfg = settings or get_settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        container = BridgeContainer(cfg)
        app.state.container = container
        await container.start()
        try:
            yield
        finally:
            await container.stop()

    app = FastAPI(
        title="Cola Music fnOS Bridge",
        version="1.0.0",
        lifespan=lifespan,
    )

    def require_api_key(x_bridge_key: Optional[str] = Header(default=None)) -> None:
        expected = cfg.bridge_api_key.strip()
        if not expected:
            return
        if not x_bridge_key or not hmac.compare_digest(x_bridge_key.strip(), expected):
            raise HTTPException(status_code=401, detail="Invalid or missing X-Bridge-Key")

    def get_container() -> BridgeContainer:
        return app.state.container

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "ok", "service": "cola-bridge"}

    @app.get(
        "/api/v1/status",
        response_model=BridgeStatusResponse,
        dependencies=[Depends(require_api_key)],
    )
    async def status(c: BridgeContainer = Depends(get_container)) -> BridgeStatusResponse:
        qbit_task = c.qbit.status()
        navi_task = c.navidrome.ping(c.http)
        site_tasks = [adapter.check_status(c.http) for adapter in c.adapters.values()]

        (qbit_ok, qbit_ver, qbit_path), nav_ok, *site_statuses = await asyncio.gather(
            qbit_task,
            navi_task,
            *site_tasks,
        )
        return BridgeStatusResponse(
            ok=qbit_ok,
            qbittorrent_ok=qbit_ok,
            qbittorrent_version=qbit_ver,
            qbittorrent_default_save_path=qbit_path,
            navidrome_ok=nav_ok,
            sites=list(site_statuses),
        )

    @app.get(
        "/api/v1/search",
        response_model=SearchResponse,
        dependencies=[Depends(require_api_key)],
    )
    async def search(
        q: str = Query(..., min_length=1, max_length=200),
        sites: Optional[str] = Query(default=None, description="Optional comma-separated site IDs"),
        c: BridgeContainer = Depends(get_container),
    ) -> SearchResponse:
        requested_sites = (
            {s.strip().lower() for s in sites.split(",") if s.strip()} if sites else None
        )
        active_adapters = [
            a
            for a in c.adapters.values()
            if a.enabled and (requested_sites is None or a.site_id in requested_sites)
        ]

        album_hints = []
        if cfg.enable_album_resolver:
            album_hints = await resolve_song_to_albums(c.http, q)

        async def _run_site(adapter: PTSiteAdapter) -> tuple[str, list[TorrentCandidate], Optional[str]]:
            try:
                items = await adapter.search(c.http, q, album_hints)
                return adapter.site_id, items, None
            except Exception as exc:
                logger.warning("PT search failed on %s: %s", adapter.site_id, exc)
                return adapter.site_id, [], str(exc)

        site_outcomes = await asyncio.gather(*(_run_site(a) for a in active_adapters))

        all_candidates: list[TorrentCandidate] = []
        site_errors: dict[str, str] = {}
        for site_id, items, err in site_outcomes:
            all_candidates.extend(items)
            if err:
                site_errors[site_id] = err

        ranked = rank_candidates(all_candidates)
        recommended = next((item for item in ranked if item.is_recommended), None)

        return SearchResponse(
            query=q,
            resolved_albums=[f"{h.artist} - {h.album}" for h in album_hints],
            recommended=recommended,
            results=ranked,
            site_errors=site_errors,
        )

    @app.post(
        "/api/v1/download",
        response_model=DownloadJob,
        dependencies=[Depends(require_api_key)],
    )
    async def download(
        req: DownloadRequest,
        c: BridgeContainer = Depends(get_container),
    ) -> DownloadJob:
        try:
            return await c.jobs.start_download(req)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        except Exception as exc:
            raise HTTPException(status_code=502, detail=str(exc)) from exc

    @app.get(
        "/api/v1/jobs",
        response_model=list[DownloadJob],
        dependencies=[Depends(require_api_key)],
    )
    async def list_jobs(c: BridgeContainer = Depends(get_container)) -> list[DownloadJob]:
        return c.jobs.list_jobs()

    @app.get(
        "/api/v1/jobs/{job_id}",
        response_model=DownloadJob,
        dependencies=[Depends(require_api_key)],
    )
    async def get_job(job_id: str, c: BridgeContainer = Depends(get_container)) -> DownloadJob:
        job = c.jobs.get_job(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found")
        return job

    @app.delete(
        "/api/v1/jobs/{job_id}",
        dependencies=[Depends(require_api_key)],
    )
    async def delete_job(job_id: str, c: BridgeContainer = Depends(get_container)) -> dict[str, bool]:
        return {"deleted": await c.jobs.delete_job(job_id)}

    return app


app = create_app()
