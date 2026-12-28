from __future__ import annotations

import logging
import os
import shutil
from pathlib import Path

logger = logging.getLogger("cola_bridge.importer")

AUDIO_AND_SIDECAR_EXTS = {
    ".flac",
    ".dsf",
    ".dff",
    ".wav",
    ".alac",
    ".aif",
    ".aiff",
    ".ape",
    ".mp3",
    ".m4a",
    ".aac",
    ".opus",
    ".ogg",
    ".lrc",
    ".jpg",
    ".jpeg",
    ".png",
    ".webp",
    ".cue",
}


def hardlink_into_library(content_path: str, target_root: str) -> int:
    """
    Optional post-download importer.
    When `HARDLINK_TARGET_DIR` is configured on the same fnOS volume, hardlinks
    downloaded audio files into the Navidrome/fn音乐 library while leaving
    qBittorrent's original files untouched for uninterrupted PT seeding.
    """
    if not content_path or not target_root:
        return 0

    src = Path(content_path)
    dst_root = Path(target_root)
    if not src.exists():
        logger.warning("Completed torrent path not visible inside container: %s", content_path)
        return 0
    dst_root.mkdir(parents=True, exist_ok=True)

    linked = 0
    if src.is_file():
        if src.suffix.lower() in AUDIO_AND_SIDECAR_EXTS:
            _link_or_copy(src, dst_root / src.name)
            linked += 1
        return linked

    dest_dir = dst_root / src.name
    for root, _, files in os.walk(src):
        rel = Path(root).relative_to(src)
        for fname in files:
            src_file = Path(root) / fname
            if src_file.suffix.lower() not in AUDIO_AND_SIDECAR_EXTS:
                continue
            dst_file = dest_dir / rel / fname
            dst_file.parent.mkdir(parents=True, exist_ok=True)
            if not dst_file.exists():
                _link_or_copy(src_file, dst_file)
                linked += 1
    return linked


def _link_or_copy(src: Path, dst: Path) -> None:
    try:
        os.link(src, dst)
    except OSError:
        # Cross-device fallback (still preserves original file for PT seeding)
        shutil.copy2(src, dst)
