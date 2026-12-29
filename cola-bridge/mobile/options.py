"""Rank catalog metadata on the NAS, keep provider identifiers private."""
import hashlib
import html
import json
import nexus
import re
import secrets
import threading
import time
import unicodedata
from collections import OrderedDict
from urllib.parse import urlencode, urljoin, urlsplit
from urllib.request import ProxyHandler, Request, build_opener
from urllib.error import HTTPError
from http.client import HTTPException

from catalog import NoRedirect, USER_AGENT, names, labels, SiteLoginRequired
from transfer import MAX_BYTES, Invalid, allowed_url, check
from feeds import uses_enclosure, valid_link

RESULT_LIMIT = 10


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
    for row in rows[:50 if uses_enclosure(site) else 25]:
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
            if uses_enclosure(site) and not valid_link(site,row.get("_enclosure")):
                continue
            coupon = {}
            if dic:
                coupon = dict(is_freeleech=r.get("free") is True,
                              will_use_coupon=r.get("eligible") is True and r.get("free") is not True,
                              coupon_note=r.get("coupon_note"))
            out.append(dict(site_id=site,site_name=names.get(site,nexus.short_name(site)),
                            title=title,artist=artist,album=name,subtitle=subtitle,quality_badge=badge,
                            quality_score=quality,size_bytes=number(r.get("size")),seeders=seeders,
                            _release=rid, _enclosure=row.get("_enclosure") if uses_enclosure(site) else None,
                            **coupon))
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
        display = labels(active)
        by_site = {site: [] for site in display}
        with self.lock:
            for entry in sorted(body["results"],key=key,reverse=True):
                row = dict(entry)
                site = row["site_id"]
                if site not in active or len(by_site[site]) >= RESULT_LIMIT:
                    continue
                row["site_name"]=display[site]
                release = row.pop("_release")
                enclosure = row.pop("_enclosure",None)
                ref = (site,release or row["title"])
                if ref in seen:
                    continue
                seen.add(ref)
                row["torrent_id"] = hashlib.sha256(repr(ref).encode()).hexdigest()[:24]
                if enabled and release:
                    token = secrets.token_urlsafe(24)
                    scope = hashlib.sha256(active[site].encode()).digest()
                    can_redeem = site == "dic" and row.get("will_use_coupon") is True
                    self.items[token] = (self.now()+1800,site,enclosure or release,scope,can_redeem)
                    row["selection_id"] = token
                # One opaque selection per release, whichever tab the listener opens.
                by_site[site].append(row)
                if len(results) < RESULT_LIMIT:
                    results.append(row)
            while len(self.items)>1024:
                self.items.popitem(last=False)
        return {**body,"results": results,"site_results":by_site}

    def take(self, token, active, use_coupon=False):
        with self.lock:
            pick = self.items.pop(token,None)
        check(pick and pick[0] >= self.now(), "选择已过期，请重新搜索")
        _,site,rid,scope,can_redeem = pick
        check(not use_coupon or can_redeem, "此版本无法使用 DIC 令牌，请重新搜索")
        check(site in active and hashlib.sha256(active[site].encode()).digest()==scope, "站点授权已更改")
        return site,rid


class ProviderFailure(Exception):
    """Public text and fixed diagnostic codes only. Never include an upstream URL."""
    def __init__(self, site, stage, code, message):
        super().__init__(f"{names.get(site,nexus.short_name(site))} · {stage}：{message}")
        self.code = code
        self.stage = stage


def _mteam_link(url, *, redirected_from=None):
    try:
        if (not isinstance(url,str) or not 0<len(url)<=8192 or not url.isascii()
                or re.search(r"[\x00-\x20\\\x7f]",url)):
            return False
        if allowed_url(url,("m-team.cc","m-team.io")):
            return True
        # M-Team's signed RSS endpoint dispatches to regional file servers.
        # Allow only a final signed HTTPS hop from the API.
        if not redirected_from or not allowed_url(url,("halomt.com",)):
            return False
        origin,dest=urlsplit(redirected_from),urlsplit(url)
        return bool(origin.hostname in ("api.m-team.cc","api.m-team.io")
                    and origin.path in ("/api/rss/dlv2","/api/rss/dl")
                    and re.fullmatch(r"[a-z0-9-]{1,32}\.halomt\.com",dest.hostname or "")
                    and re.search(r"(?:^|&)sign=[^&]+",dest.query))
    except ValueError:
        return False


def _read(client, req, site, stage, maximum, timeout, *, redirects=0, seen=()):
    deadline = time.monotonic()+timeout
    try:
        with client.open(req,timeout=timeout) as response:
            data = response.read(maximum+1)
        if len(data)>maximum:
            raise ProviderFailure(site,stage,"size","响应过大，请选择其他版本")
        return data
    except HTTPError as exc:
        status = exc.code
        location = (exc.headers or {}).get("Location","")
        exc.close()
        if (status in (301,302,303,307,308) and location and site=="mteam"
                and redirects and req.get_method()=="GET" and _mteam_link(req.full_url)):
            try:
                url=urljoin(req.full_url,location)
                parsed=urlsplit(url)
            except ValueError:
                raise ProviderFailure(site,stage,"bad-location","站点跳转地址无效") from None
            if not _mteam_link(url,redirected_from=req.full_url):
                # No path, query, userinfo or signed URL in the log.
                host=parsed.hostname or ""
                if not re.fullmatch(r"[a-z0-9.-]{1,120}",host):
                    host="unknown"
                print("submit mteam blocked redirect host",host,flush=True)
                raise ProviderFailure(site,stage,"untrusted","已拦截未经验证的跳转地址") from None
            if re.search(r"/(?:login|signin|auth)(?:[./]|$)",parsed.path,re.I):
                raise ProviderFailure(site,stage,"login","站点要求登录，请检查下载权限") from None
            if url in seen or url==req.full_url:
                raise ProviderFailure(site,stage,"loop","站点跳转循环，请稍后再试")
            # Rebuild the request without any authorization, cookies, or referrer.
            follow=Request(url,headers={"User-Agent":USER_AGENT})
            remaining=deadline-time.monotonic()
            if remaining<=0:
                raise ProviderFailure(site,stage,"timeout","站点响应超时")
            return _read(client,follow,site,stage,maximum,remaining,redirects=redirects-1,
                         seen=seen+(req.full_url,))
        if status in (401,403):
            message="站点拒绝了请求，请检查授权和下载权限"
        elif status in (301,302,303,307,308):
            message="站点请求跳转，请检查登录状态"
        elif status==429:
            message="站点请求过于频繁，请稍后再试"
        elif status in (400,404,410):
            message="该版本或链接已失效，请重新搜索"
        else:
            message="站点响应异常，请稍后再试"
        raise ProviderFailure(site,stage,str(status),f"{message}（HTTP {status}）") from None
    except (TimeoutError,OSError,HTTPException) as exc:
        raise ProviderFailure(site,stage,type(exc).__name__,"网络超时或连接中断，请稍后重新搜索") from None


def approved_metainfo(site, rid, key, *, use_coupon=False):
    """Invoked only for the release the listener explicitly approved."""
    check(type(use_coupon) is bool and (not use_coupon or site=="dic"),"此站点不支持 DIC 令牌")
    client = build_opener(ProxyHandler({}),NoRedirect(),*nexus.handlers(site))
    if site == "mteam":
        check(isinstance(rid,str) and re.fullmatch("[1-9][0-9]{0,19}",rid))
        # Send a single form value. Putting the same id in the URL as well can
        # make the provider see a list instead of a single release identifier.
        req = Request("https://api.m-team.cc/api/torrent/genDlToken",
                      data=urlencode({"id":rid}).encode("ascii"),
                      headers={"x-api-key":key, "User-Agent":USER_AGENT,
                               "Content-Type":"application/x-www-form-urlencoded",
                               "Accept":"application/json"})
        raw = _read(client,req,site,"获取授权",16384,5)
        try:
            body = json.loads(raw)
        except (ValueError,UnicodeError):
            raise ProviderFailure(site,"获取授权","format","未返回有效的授权信息") from None
        if not isinstance(body,dict) or str(body.get("code"))!="0":
            raise ProviderFailure(site,"获取授权","denied","请检查下载权限、额度和版本状态")
        url=body.get("data")
        if not _mteam_link(url):
            raise ProviderFailure(site,"获取授权","origin","站点未返回可信的下载地址")
    elif uses_enclosure(site):
        check(valid_link(site,rid),"此音源链接已失效，请重新搜索")
        url=rid.url
    elif site=="dic":
        import dic_client
        check(isinstance(rid,str) and re.fullmatch("[1-9][0-9]{0,19}",rid))
        try:
            if use_coupon:
                return dic_client.request("select",key,id=rid,use_coupon=True)
            return dic_client.request("select",key,id=rid)
        except dic_client.CouponUnavailable:
            raise ProviderFailure(site,"免费令牌","unavailable",
                                  "此版本的令牌不可用或已提交，请重新搜索，未转为普通下载") from None
        except SiteLoginRequired:
            raise ProviderFailure(site,"授权","signed-out","请在 fnOS 中重新登录") from None
        except (ValueError,OSError):
            if use_coupon:
                raise ProviderFailure(site,"免费令牌","unknown","请核对站点令牌记录和下载任务后再试") from None
            raise ProviderFailure(site,"读取任务文件","browser","请检查站点权限或重新搜索") from None
    else:
        raise Invalid("请在手机上登录该站点并选择已授权文件")
    # Only allow a bounded series of first-party M-Team HTTPS GETs.
    request=Request(url,headers={"User-Agent":USER_AGENT})
    if site=="uhd":
        request.add_unredirected_header("X-API-Key",nexus.uhd_key(key))
    data = _read(client,request,
                 site,"读取任务文件",MAX_BYTES,7,redirects=3 if site=="mteam" else 0)
    if not data.startswith(b"d"):
        kind = "json" if data.lstrip().startswith(b"{") else "format"
        raise ProviderFailure(site,"读取任务文件",kind,"站点未提供有效文件，请检查下载权限或重新搜索")
    return data
