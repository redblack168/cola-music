"""Rank catalog metadata on the NAS, keep provider identifiers private."""
import hashlib
import html
import json
import re
import secrets
import threading
import time
import unicodedata
from collections import OrderedDict
from urllib.parse import urlencode
from urllib.request import ProxyHandler, Request, build_opener

from catalog import NoRedirect, USER_AGENT
from transfer import MAX_BYTES, allowed_url, check


def fold(s):
    return "".join(c for c in unicodedata.normalize("NFKC", s).casefold() if c.isalnum())


def number(value):
    try:
        return max(0, min(2**50, int(value)))
    except (TypeError, ValueError, OverflowError):
        return 0


def audio_hint(text):
    # Advertised metadata only. Real playback format is measured separately.
    text = text.upper()
    high = bool(re.search(r"\b(24|32)\s*(?:[- ]?BIT|[/_-](?:44|48|88|96|176|192))", text))
    if re.search(r"\bFLAC\b", text):
        return ("24-bit FLAC" if high and "24" in text else "FLAC"), 95 if high else 90
    for tag, rank in [("WAV",85),("ALAC",80),("APE",70),("DSD",65),("AAC",45),("MP3",40)]:
        if re.search(r"\b" + tag + r"\b",text):
            return tag,rank
    if "LOSSLESS" in text or "无损" in text:
        return "无损",75
    return "音质待确认",10


def candidates(site, rows):
    out = []
    for row in rows[:25]:
        if not isinstance(row,dict):
            continue
        dic = site == "dic"
        name = html.unescape(str(row.get("groupName" if dic else "name") or "")).strip()[:220]
        if not name:
            continue
        artist = html.unescape(str(row.get("artist") or "")).strip()[:120]
        title = " – ".join(filter(None, [artist,name]))
        if re.search(r"\b(?:HEVC|AVC|BluRay|1080p|2160p|x26[45]|720p)\b",title,re.I):
            continue
        for r in ((row.get("torrents") or [{}])[:16] if dic else [row]):
            rid = str(r.get("torrentId" if dic else "id") or "")
            if not re.fullmatch("[1-9][0-9]{0,19}",rid):
                rid = ""
            subtitle = " ".join(str(r.get(k) or "") for k in
                                ("format","encoding","media","smallDescr","remasterTitle")).strip()[:160]
            badge, quality = audio_hint(title+" "+subtitle)
            seeders = min(1000000,number((r.get("status") or {}).get("seeders") if not dic else r.get("seeders")))
            out.append(dict(site_id=site,site_name="DIC Music" if dic else "M-Team",
                            title=title,artist=artist,album=name,subtitle=subtitle,quality_badge=badge,
                            quality_score=quality,size_bytes=number(r.get("size")),seeders=seeders,
                            _release=rid))
    return out


class Picks:
    def __init__(self, now=time.monotonic):
        self.lock = threading.Lock()
        self.now = now
        self.items = OrderedDict()

    def present(self, body, active, enabled):
        query = fold(body["query"])
        def key(r):
            title = fold(r["title"])
            relevant = 2 if title == query else 1 if query in title else 0
            return (relevant, bool(r["_release"]), r["seeders"] > 0, r["quality_score"], min(100,r["seeders"]))
        results, seen = [], set()
        with self.lock:
            for entry in sorted(body["results"],key=key,reverse=True):
                row = dict(entry)
                site = row["site_id"]
                release = row.pop("_release")
                ref = (site,release or row["title"])
                if ref in seen:
                    continue
                seen.add(ref)
                row["torrent_id"] = hashlib.sha256(repr(ref).encode()).hexdigest()[:24]
                if enabled and release:
                    token = secrets.token_urlsafe(24)
                    scope = hashlib.sha256(active[site].encode()).digest()
                    self.items[token] = (self.now()+1800,site,release,scope)
                    row["selection_id"] = token
                results.append(row)
                if len(results) == 3:
                    break
            while len(self.items)>1024:
                self.items.popitem(last=False)
        return {**body,"results": results}

    def take(self, token, active):
        with self.lock:
            pick = self.items.pop(token,None)
        check(pick and pick[0] >= self.now(), "选择已过期，请重新搜索")
        _,site,rid,scope = pick
        check(site in active and hashlib.sha256(active[site].encode()).digest()==scope, "站点授权已更改")
        return site,rid


def approved_metainfo(site, rid, key):
    """Invoked only for the specific release the user explicitly approved."""
    check(re.fullmatch("[1-9][0-9]{0,19}", rid))
    client = build_opener(ProxyHandler({}),NoRedirect())
    if site == "mteam":
        encoded = urlencode({"id":rid})
        req = Request("https://api.m-team.cc/api/torrent/genDlToken?"+encoded,
                      data=encoded.encode(),headers={"x-api-key":key, "User-Agent":USER_AGENT,
                                                    "Accept":"application/json"})
        with client.open(req,timeout=6) as response:
            body=json.loads(response.read(16384))
        url=body.get("data")
        check(str(body.get("code"))=="0" and isinstance(url,str)
              and allowed_url(url,("m-team.cc",)), "此来源暂不可用，请选择其他版本")
        # The second request must not carry the account API key.
        req=Request(url, headers={"User-Agent":USER_AGENT})
    elif site == "dic":
        # Do not consume a voucher or attach cookies.
        req=Request("https://dicmusic.com/ajax.php?" + urlencode({"action":"download","id":rid}),
                    headers={"Authorization":key,"User-Agent":USER_AGENT})
    else:
        raise ValueError()
    with client.open(req,timeout=8) as response:
        data=response.read(MAX_BYTES+1)
    check(len(data)<=MAX_BYTES and data.startswith(b"d"), "站点未提供有效的音乐任务")
    return data
