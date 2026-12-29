"""Private NexusPHP music feeds. Never expose an enclosure or a passkey to clients."""
from dataclasses import dataclass, field
from concurrent.futures import ThreadPoolExecutor, wait
import hashlib
import re
import threading
import time
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET
import nexus

from catalog import FeedOffline, FeedPending, NoRedirect, SiteLoginRequired, USER_AGENT

HOSTS = {"1ptba": "1ptba.com", "52pt": "52pt.site", "pthive": "pthive.site"}
MAX_FEED = 6 * 1024 * 1024


def uses_enclosure(site):
    return site in HOSTS or site in ("lunacd","uhd","nhd") or nexus.custom(site)


@dataclass(frozen=True)
class Enclosure:
    release: str
    url: str = field(repr=False)


def valid_link(site, target):
    """Only a provider-issued HTTPS enclosure at its exact origin is usable."""
    if not isinstance(target, Enclosure) or not uses_enclosure(site) or not isinstance(target.url, str):
        return False
    if (not re.fullmatch("[1-9][0-9]{0,19}", target.release)
            or len(target.url)>4096 or not target.url.isascii()
            or re.search(r"[\x00-\x20\\\x7f]", target.url)):
        return False
    try:
        u = urlsplit(target.url)
    except ValueError:
        return False
    origins = (HOSTS[site], "www."+HOSTS[site]) if site in HOSTS else (nexus.host(site),)
    if (u.scheme != "https" or u.netloc not in origins
            or u.path != "/download.php" or u.fragment):
        return False
    params = parse_qs(u.query,keep_blank_values=True)
    if site=="uhd" and set(params)!={"id","downhash"}:
        return False
    if site == "lunacd" and "downhash" in params:
        return bool(re.fullmatch(r"downhash=[A-Za-z0-9.%_=+/-]{10,2048}", u.query))
    if "id" in params and params["id"] != [target.release]:
        return False
    if any(len(values)!=1 for values in params.values()):
        return False
    return bool(params.get("downhash", [""])[0] or
                ("id" in params and params.get("passkey", [""])[0]))


def parse_feed(site, data, key):
    """Read only the title, size and release reference, never HTML descriptions."""
    if len(data)>MAX_FEED or b"\x00" in data or re.search(br"<!\s*(?:DOCTYPE|ENTITY)", data, re.I):
        raise ValueError("invalid feed")
    if b"passkey" in data[:120].lower() and b"<" not in data[:120]:
        raise SiteLoginRequired()
    root = ET.fromstring(data)
    channel = root.find("channel")
    if root.tag!="rss" or channel is None:
        raise ValueError("missing RSS channel")
    rows = []
    for item in channel.findall("item")[:50]:
        try:
            cat = item.find("category")
            if cat is None:
                continue
            ids = parse_qs(urlsplit(cat.get("domain","")).query).get("cat", [])
            title = nexus.clean(item.findtext("title",""),key)
            if len(ids) != 1 or not nexus.music_category(site,ids[0],cat.text or "",title):
                continue
            detail = urlsplit(item.findtext("link","").strip())
            rid = parse_qs(detail.query).get("id",[""])[0]
            enc = item.find("enclosure")
            if enc is None:
                continue
            ref = Enclosure(rid,enc.get("url",""))
            if not valid_link(site, ref):
                continue
            if not title:
                continue
            rows.append({"name":title,"id":rid,"size":enc.get("length"),"_enclosure":ref})
        except (ValueError, TypeError):
            continue
    if channel.find("item") is not None and not rows:
        raise ValueError("no valid audio enclosures")
    return rows


def fetch(site,key):
    if not re.fullmatch(r"[0-9a-fA-F]{32}",key):
        raise SiteLoginRequired()
    # These servers ignore keyword searches. Fetch only music, not the user's query.
    categories = {"cat408":1} if site in ("1ptba","52pt","lunacd") else {}
    if site=="nhd":
        categories={"cat108":1}
    params = urlencode(dict(rows=50,paid=0,sticky=0,ismalldescr=1,
                            linktype="dl",passkey=key,**categories))
    host = HOSTS.get(site) or nexus.host(site)
    req = Request("https://"+host+"/torrentrss.php?"+params, headers={
        "User-Agent":USER_AGENT,"Accept":"application/rss+xml, application/xml, text/xml"})
    with build_opener(ProxyHandler({}),NoRedirect(),*nexus.handlers(site)).open(req,timeout=12) as response:
        return parse_feed(site,response.read(MAX_FEED+1),key)


class FeedCache:
    """One snapshot per provider and credential, refreshed on demand at most hourly."""
    def __init__(self, budget=1.2, now=time.monotonic):
        self.budget = budget
        self.now = now
        self.pool = ThreadPoolExecutor(max_workers=len(HOSTS)+nexus.MAX_EXTRA+1,
                                       thread_name_prefix="rss")
        self.guard = threading.Lock()
        self.snapshots = {}

    def _refresh(self,site,key):
        # Store a sanitized failure, never an exception containing a credentialed URL.
        try:
            rows=fetch(site,key)
            return self.now()+3600, rows, None
        except HTTPError as exc:
            with exc:
                reason = SiteLoginRequired if exc.code in (301,302,303,307,308,401,403) else FeedOffline
                return self.now()+(300 if exc.code==429 else 60), (), reason
        except SiteLoginRequired:
            return self.now()+300, (), SiteLoginRequired
        except Exception:
            return self.now()+60, (), FeedOffline

    def search(self,site,term,key):
        from options import fold, candidates
        digest=hashlib.sha256(key.encode()).digest()
        with self.guard:
            scope,task=self.snapshots.get(site,(None,None))
            if scope!=digest or task is None or (task.done() and self.now()>=task.result()[0]):
                task=self.pool.submit(self._refresh,site,key)
                self.snapshots[site]=(digest,task)
        # A slow feed must not delay the other providers or block the next search.
        done,_=wait((task,),timeout=self.budget)
        if not done:
            raise FeedPending()
        _,rows,error=task.result()
        if error:
            raise error()
        terms = [word for part in term.split() if (word:=fold(part))]
        if not terms:
            return []
        matches = [r for r in rows if all(word in fold(r["name"]) for word in terms)]
        return candidates(site,matches)


cache = FeedCache()
