"""Private NexusPHP music feeds. Never expose an enclosure or a passkey to clients."""
from dataclasses import dataclass, field
import hashlib
import html
import re
import threading
import time
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET

from catalog import NoRedirect, SiteLoginRequired, USER_AGENT
from transfer import check

HOSTS = {"1ptba": "1ptba.com", "52pt": "52pt.site"}
MAX_FEED = 6 * 1024 * 1024


@dataclass(frozen=True)
class Enclosure:
    release: str
    url: str = field(repr=False)


def valid_link(site, target):
    """Only a provider-issued HTTPS enclosure at its exact origin is usable."""
    if not isinstance(target, Enclosure) or site not in HOSTS:
        return False
    if (not re.fullmatch("[1-9][0-9]{0,19}", target.release)
            or len(target.url)>4096 or not target.url.isascii()
            or re.search(r"[\x00-\x20\\\x7f]", target.url)):
        return False
    u = urlsplit(target.url)
    if (u.scheme != "https" or u.netloc not in (HOSTS[site], "www."+HOSTS[site])
            or u.path != "/download.php" or u.fragment):
        return False
    params = parse_qs(u.query,keep_blank_values=True)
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
            if cat is None or parse_qs(urlsplit(cat.get("domain","")).query).get("cat")!=["408"]:
                continue
            detail = urlsplit(item.findtext("link","").strip())
            rid = parse_qs(detail.query).get("id",[""])[0]
            enc = item.find("enclosure")
            if enc is None:
                continue
            ref = Enclosure(rid,enc.get("url",""))
            if not valid_link(site, ref):
                continue
            title = html.unescape(item.findtext("title","")).strip()[:300]
            if (not title or key in title or re.search(
                    r"https?://|(?:passkey|downhash|authkey)\s*=|[0-9a-f]{32,}",title,re.I)):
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
    params = urlencode(dict(cat408=1,rows=50,paid=0,sticky=0,ismalldescr=1,
                            linktype="dl",passkey=key))
    req = Request("https://"+HOSTS[site]+"/torrentrss.php?"+params, headers={
        "User-Agent":USER_AGENT,"Accept":"application/rss+xml, application/xml, text/xml"})
    with build_opener(ProxyHandler({}),NoRedirect()).open(req,timeout=4) as response:
        return parse_feed(site,response.read(MAX_FEED+1),key)


class FeedCache:
    """One snapshot per provider and credential, refreshed on demand at most hourly."""
    def __init__(self):
        self.locks = {k:threading.Lock() for k in HOSTS}
        self.snapshots = {}

    def search(self,site,term,key):
        from options import fold, candidates
        digest=hashlib.sha256(key.encode()).digest()
        with self.locks[site]:
            expiry,scope,rows=self.snapshots.get(site,(0,None,()))
            if scope!=digest or time.monotonic()>=expiry:
                rows=fetch(site,key)
                self.snapshots[site]=(time.monotonic()+3600,digest,rows)
        terms = [word for part in term.split() if (word:=fold(part))]
        if not terms:
            return []
        matches = [r for r in rows if all(word in fold(r["name"]) for word in terms)]
        return candidates(site,matches)


cache = FeedCache()
