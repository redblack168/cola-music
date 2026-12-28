from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Optional

from app.models import QualityTier, TorrentCandidate

_HIRES_BIT_RE = re.compile(r"\b(24\s*[-/]?\s*bit|24bit|hi[- ]?res)\b", re.I)
_RATE_KHZ_RE = re.compile(r"\b(44\.1|48|88\.2|96|176\.4|192|352\.8|384)\s*k(?:hz)?\b", re.I)
_DSD_RE = re.compile(r"\b(dsd\s*64|dsd\s*128|dsd\s*256|dsd\s*512|dsd|dsf|dff|sacd\s*iso)\b", re.I)
_FLAC_RE = re.compile(r"\bflac\b", re.I)
_ALAC_RE = re.compile(r"\balac\b", re.I)
_WAV_RE = re.compile(r"\b(wav|wave|aiff?)\b", re.I)
_APE_RE = re.compile(r"\bape\b", re.I)
_MP3_320_RE = re.compile(r"\b(320\s*k(?:bps)?|mp3\s*320|v0|aac\s*256|m4a)\b", re.I)
_LOSSY_RE = re.compile(r"\b(mp3|aac|ogg|opus|wma|m4a)\b", re.I)

# Video / non-music guard for general PT trackers (M-Team, 52PT, 1PTBA)
_VIDEO_RE = re.compile(
    r"\b(1080p|2160p|720p|4k|uhd|bluray|blu-ray|bdmv|remux|x264|x265|hevc|h\.?264|h\.?265|mkv|mp4|web-dl|mv|concert\s+video)\b",
    re.I,
)
_WHOLE_DISC_RE = re.compile(r"(整轨|单轨|\bcue\b|\bimage\b|\bsacd\s*iso\b|\b\.iso\b)", re.I)
_SPLIT_TRACKS_RE = re.compile(r"(分轨|\btracks\b)", re.I)


@dataclass(frozen=True)
class QualityAssessment:
    format: str
    encoding: str
    quality_tier: QualityTier
    quality_badge: str
    is_split_tracks: Optional[bool]
    score: int


def is_likely_music_release(title: str, subtitle: str = "") -> bool:
    """Filter out obvious video/movie torrents when searching general PT sites."""
    text = f"{title} {subtitle}"
    if _VIDEO_RE.search(text) and not (
        _FLAC_RE.search(text) or _DSD_RE.search(text) or _WAV_RE.search(text) or _ALAC_RE.search(text)
    ):
        return False
    return True


def assess_quality(
    title: str,
    subtitle: str = "",
    fmt: str = "",
    encoding: str = "",
    media: Optional[str] = None,
    seeders: int = 0,
    is_freeleech: bool = False,
    log_score: Optional[int] = None,
    has_cue: bool = False,
) -> QualityAssessment:
    """
    Score a PT audio release so the best playable audio quality rises to the top.

    Ranking priority:
      1. Hi-Res 24-bit FLAC (split tracks) >= 16-bit FLAC (split tracks) >= DSD/ALAC/WAV
      2. Split tracks (分轨) strongly preferred over whole-disc CUE/APE/ISO because
         Navidrome & fn音乐 index individual FLAC tracks cleanly out of the box.
      3. Seeders > 0 required to rank as a healthy download candidate.
      4. Freeleech and 100% EAC/XLD log scores act as tie-breakers.
    """
    combined = f"{title} {subtitle} {fmt} {encoding} {media or ''}"
    fmt_up = fmt.upper().strip()
    enc_low = encoding.lower().strip()

    is_split: Optional[bool] = None
    if _SPLIT_TRACKS_RE.search(combined):
        is_split = True
    elif _WHOLE_DISC_RE.search(combined) and "sacd iso" in combined.lower():
        is_split = False
    elif "整轨" in combined:
        is_split = False

    rate_match = _RATE_KHZ_RE.search(combined)
    sample_rate_khz = float(rate_match.group(1)) if rate_match else None
    is_24bit = ("24bit" in enc_low) or ("24-bit" in enc_low) or bool(_HIRES_BIT_RE.search(combined))

    detected_fmt = fmt_up
    if not detected_fmt or detected_fmt == "UNKNOWN":
        if _FLAC_RE.search(combined):
            detected_fmt = "FLAC"
        elif _DSD_RE.search(combined):
            detected_fmt = "DSD"
        elif _ALAC_RE.search(combined):
            detected_fmt = "ALAC"
        elif _WAV_RE.search(combined):
            detected_fmt = "WAV"
        elif _APE_RE.search(combined):
            detected_fmt = "APE"
        elif _LOSSY_RE.search(combined):
            detected_fmt = _LOSSY_RE.search(combined).group(1).upper()  # type: ignore[union-attr]
        else:
            detected_fmt = "AUDIO"

    # Determine tier & base score
    tier: QualityTier
    badge: str
    base_score: int

    if detected_fmt == "DSD" or _DSD_RE.search(combined):
        detected_fmt = "DSD"
        tier = "dsd"
        dsd_label = _DSD_RE.search(combined).group(1).upper().replace(" ", "") if _DSD_RE.search(combined) else "DSD"  # type: ignore[union-attr]
        badge = dsd_label
        # SACD ISO needs unpacking before Navidrome can play it directly, so rank split Hi-Res FLAC above ISO.
        base_score = 840 if "iso" in combined.lower() else 960
    elif detected_fmt in ("FLAC", "ALAC", "WAV", "AIFF", "APE") or "lossless" in enc_low:
        if is_24bit or (sample_rate_khz is not None and sample_rate_khz > 48.0):
            tier = "hi_res"
            rate_str = f"/{sample_rate_khz:g}k" if sample_rate_khz else ""
            badge = f"Hi-Res 24{rate_str} {detected_fmt}".strip()
            base_score = 1000
        else:
            tier = "lossless"
            rate_str = f" 16/{sample_rate_khz:g}k" if sample_rate_khz else ""
            badge = f"{detected_fmt}{rate_str}".strip()
            base_score = 880

        # Format preference inside lossless tier (FLAC is universally best for Navidrome/Android)
        fmt_bonus = {"FLAC": 40, "ALAC": 30, "WAV": 20, "AIFF": 18, "APE": -25}.get(detected_fmt, 0)
        base_score += fmt_bonus
        if sample_rate_khz and sample_rate_khz >= 96.0:
            base_score += 20
        elif sample_rate_khz and sample_rate_khz >= 88.2:
            base_score += 12
    elif _MP3_320_RE.search(combined) or "320" in enc_low or "v0" in enc_low:
        tier = "high_lossy"
        badge = f"{detected_fmt} 320k" if detected_fmt != "AUDIO" else "HQ 320k"
        base_score = 520
    else:
        tier = "standard"
        badge = detected_fmt if detected_fmt != "AUDIO" else "标准音频"
        base_score = 320

    # Split-track vs whole-disc adjustment
    if is_split is True:
        base_score += 45
    elif is_split is False:
        base_score -= 90

    # Seeders health: dead torrents sink below seeded ones
    if seeders <= 0:
        base_score -= 500
    else:
        base_score += min(seeders, 100)  # up to +100

    # DIC rip verification & Freeleech bonus
    if log_score == 100:
        base_score += 25
        if has_cue:
            base_score += 5
    if is_freeleech:
        base_score += 25

    enc_out = encoding or (
        "24-bit Lossless"
        if tier == "hi_res"
        else ("16-bit Lossless" if tier == "lossless" else badge)
    )

    return QualityAssessment(
        format=detected_fmt,
        encoding=enc_out,
        quality_tier=tier,
        quality_badge=badge,
        is_split_tracks=is_split,
        score=base_score,
    )


def rank_candidates(candidates: list[TorrentCandidate]) -> list[TorrentCandidate]:
    """Sort candidates highest-score first and flag the #1 seeded candidate as recommended."""
    ranked = sorted(
        candidates,
        key=lambda c: (c.seeders > 0, c.quality_score, c.seeders, c.is_freeleech),
        reverse=True,
    )
    out: list[TorrentCandidate] = []
    marked = False
    for c in ranked:
        if not marked and c.seeders > 0:
            out.append(c.model_copy(update={"is_recommended": True}))
            marked = True
        else:
            out.append(c.model_copy(update={"is_recommended": False}))
    if not marked and out:
        out[0] = out[0].model_copy(update={"is_recommended": True})
    return out
