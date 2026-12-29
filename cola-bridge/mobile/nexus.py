"""Only the private NAS catalog.json can add provider origins."""
import html
import ipaddress
import json
import re
import socket
import time
from http.client import HTTPSConnection
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener


API_KEY = re.compile(r"[0-9]{1,20}\|[a-zA-Z0-9]{40,100}")
PASSKEY = re.compile(r"[a-fA-F0-9]{32}")
KNOWN = {"lunacd.cc": "lunacd", "www.lunacd.cc": "lunacd", "pthive.site": "pthive",
         "uhddolby.com": "uhd", "www.uhddolby.com": "uhd",
         "v6.nexushd.org": "nhd",
         "1ptba.com": "1ptba", "52pt.site": "52pt"}
MAX_EXTRA = 8
NHD_HOST = "v6.nexushd.org"


def _connect6(address, timeout, source_address=None):
    """Keep DNS, the TCP connection and TLS hostname bound to NexusHD's IPv6 site."""
    hostname,port=address
    if (hostname,port)!=(NHD_HOST,443):
        raise OSError("Unexpected IPv6 origin")
    deadline=time.monotonic()+timeout
    for _,_,_,_,target in socket.getaddrinfo(hostname,port,socket.AF_INET6,socket.SOCK_STREAM):
        addr=ipaddress.IPv6Address(target[0])
        if not addr.is_global or addr.is_multicast or addr.ipv4_mapped is not None:
            continue
        remaining=deadline-time.monotonic()
        if remaining<=0:
            break
        sock=socket.socket(socket.AF_INET6,socket.SOCK_STREAM)
        try:
            sock.settimeout(remaining)
            if source_address:
                sock.bind(source_address)
            sock.connect(target)
            return sock
        except OSError:
            sock.close()
    raise OSError("IPv6 connection unavailable")


class _PublicConnection(HTTPSConnection):
    """Check the actual TLS peer before sending an HTTP request to an added site."""
    def connect(self):
        super().connect()
        addr = ipaddress.ip_address(self.sock.getpeername()[0])
        addr = getattr(addr, "ipv4_mapped", None) or addr
        if not addr.is_global or addr.is_multicast:
            self.close()
            raise OSError("Private provider address")


class _PublicOrigin(HTTPSHandler):
    def https_open(self, req):
        return self.do_open(_PublicConnection, req, context=self._context)


class _V6Connection(_PublicConnection):
    def __init__(self,*args,**kwargs):
        super().__init__(*args,**kwargs)
        self._create_connection=_connect6


class _V6Origin(HTTPSHandler):
    def https_open(self, req):
        return self.do_open(_V6Connection,req,context=self._context)


def handlers(site):
    if site=="nhd":
        return (_V6Origin(),)
    return (_PublicOrigin(),) if custom(site) else ()


def custom(site):
    """The exact DNS name doubles as a stable Android filter ID."""
    return (isinstance(site, str) and len(site) <= 48
            and re.fullmatch(r"(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,24}", site) is not None
            and site.split(".")[-1] not in ("local", "lan", "internal", "localhost", "home", "arpa")
            and site not in KNOWN)


def host(site):
    if site == "nhd":
        return NHD_HOST
    if site == "uhd":
        return "www.uhddolby.com"
    if site == "lunacd":
        return "www.lunacd.cc"
    if site == "pthive":
        return "pthive.site"
    if custom(site):
        return site
    raise ValueError("Unknown provider")


def configure(config, values):
    """Read domain entries from the same JSON object as the original site IDs."""
    count = 0
    for field, value in values.items():
        domain = field.strip().lower()
        site = KNOWN.get(domain, domain)
        if domain not in KNOWN and (not custom(domain) or count >= MAX_EXTRA):
            continue
        if not isinstance(value, str) or not value.strip() or len(value)>4096:
            continue
        if domain not in KNOWN and not (API_KEY.fullmatch(value.strip()) or PASSKEY.fullmatch(value.strip())):
            continue
        if domain not in KNOWN and site not in config:
            count += 1
        config.setdefault(site,value.strip())


def short_name(site):
    return site.removeprefix("www.").split(".")[0][:6].upper()


def uhd_key(value):
    """Accept a direct RSS key or extract it locally from a site-generated URL."""
    from catalog import SiteLoginRequired
    # The site can generate HTTP links. Parse the key locally and never open
    # the supplied URL. All outgoing requests use our fixed HTTPS origin.
    if value.startswith(("https://","http://")):
        try:
            u=urlsplit(value)
            if (u.netloc not in ("uhddolby.com",host("uhd")) or u.fragment
                    or u.path!="/torrentrss.php" or re.search(r"[\s\\]",value)):
                raise SiteLoginRequired()
            args=parse_qs(u.query,keep_blank_values=True,max_num_fields=128)
            matches=[args[k] for k in ("rsskey","rss_key","passkey","key") if k in args]
            if len(matches)!=1 or len(matches[0])!=1:
                raise SiteLoginRequired()
            value=matches[0][0]
        except ValueError:
            raise SiteLoginRequired() from None
    if not re.fullmatch(r"[a-zA-Z0-9_.~-]{16,256}",value):
        raise SiteLoginRequired()
    return value


def uhd_rows(term, value):
    """UHD Dolby's title search uses its own request format and RSS credential."""
    from catalog import NoRedirect, SiteLoginRequired, USER_AGENT
    from feeds import Enclosure, valid_link
    key=uhd_key(value)
    origin="https://"+host("uhd")
    # Global FLAC searches can be saturated by video releases with FLAC audio.
    payload={"keyword":term,"categories":[408],"page_number":0,"page_size":50,"visible":1}
    req=Request(origin+"/api/v1/torrent/search",data=json.dumps(payload).encode(),
                headers={"User-Agent":USER_AGENT,"Content-Type":"application/json","Accept":"application/json"})
    req.add_unredirected_header("X-API-Key",key)
    with build_opener(ProxyHandler({}),NoRedirect()).open(req,timeout=4) as resp:
        raw=resp.read(2_000_001)
    if len(raw)>2_000_000:
        raise ValueError("Oversized listing")
    body=json.loads(raw)
    if str(body.get("status"))=="30001":
        raise SiteLoginRequired()
    if str(body.get("status"))!="0" or body.get("error"):
        raise ValueError("Site unavailable")
    data=body.get("data")
    items=data.get("data") if isinstance(data,dict) else data
    if not isinstance(items,list):
        raise ValueError("Invalid listing")
    rows=[]
    for item in items[:50]:
        if not isinstance(item,dict):
            continue
        title=clean(item.get("name"),key)
        desc=clean(item.get("small_descr"),key)
        text=title+" "+desc
        if not title or re.search(r"\b(?:HEVC|AVC|BluRay|REMUX|MV|[0-9]{3,4}[pi]|x26[45]|MKV)\b|演唱会|视频",text,re.I):
            continue
        if not music_category("uhd",str(item.get("category")), "", text):
            continue
        rid=str(item.get("id",""))
        handle=item.get("downhash")
        if not isinstance(handle,str) or not re.fullmatch(r"[A-Za-z0-9_.~+/=-]{1,2048}",handle):
            continue
        ref=Enclosure(rid,origin+"/download.php?"+urlencode({"id":rid,"downhash":handle}))
        if valid_link("uhd",ref) and handle not in text:
            rows.append(dict(name=title,id=rid,smallDescr=desc,size=item.get("size"),
                             status={"seeders":item.get("seeders")},_enclosure=ref))
    return rows


def clean(value, key):
    if not isinstance(value, str):
        return ""
    text = html.unescape(html.unescape(value))
    if key in text or re.search(
            r"https?://|(?:downhash|passkey|authkey)\s*=|[0-9]+\|[A-Za-z0-9]{32,}|[a-f0-9]{32,}", text, re.I):
        return ""
    return " ".join(text.split())[:220]


def api_rows(site, term, key):
    from catalog import NoRedirect, SiteLoginRequired, USER_AGENT
    from feeds import Enclosure, valid_link
    if not API_KEY.fullmatch(key):
        raise SiteLoginRequired()
    params = urlencode({"filter[title]": " ".join(term.split()), "filter[visible]": 1,
                        "include_fields[torrent]": "download_url", "per_page": 25, "page": 1})
    req = Request("https://" + host(site) + "/api/v1/torrents?" + params,
                  headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
    req.add_unredirected_header("Authorization", "Bearer " + key)
    with build_opener(ProxyHandler({}), NoRedirect(), *handlers(site)).open(req, timeout=4) as resp:
        raw = resp.read(2_000_001)
    if len(raw) > 2_000_000:
        raise ValueError("Oversized listing")
    body = json.loads(raw)
    if not isinstance(body, dict) or str(body.get("ret", 0)) != "0":
        raise SiteLoginRequired()
    data = body.get("data")
    items = data.get("data") if isinstance(data, dict) else data
    if not isinstance(items, list):
        raise ValueError("Invalid listing")
    rows = []
    missing_links = 0
    for item in items[:25]:
        if not isinstance(item, dict):
            continue
        cat = item.get("category_info")
        cat = cat if isinstance(cat, dict) else {}
        sub = item.get("sub_categories")
        def field(k):
            obj = sub.get(k) if isinstance(sub, dict) else None
            return clean(obj.get("value"), key) if isinstance(obj, dict) else ""
        title = clean(item.get("name"), key)
        desc = clean(item.get("small_descr"), key)
        codec = field("codec") or field("standard")
        if not title or not music_category(site, str(cat.get("id") or item.get("category")),
                                           str(cat.get("name", "")), " ".join((title, desc, codec))):
            continue
        ref = Enclosure(str(item.get("id", "")), item.get("download_url") or "")
        if not valid_link(site, ref):
            missing_links += 1
            continue
        rows.append({"name": title, "id": ref.release, "size": item.get("size"),
                     "format": codec, "media": field("medium"), "encoding": field("processing"),
                     "smallDescr": desc, "status": {"seeders": item.get("seeders")}, "_enclosure": ref})
    if missing_links and not rows:
        raise ValueError("Missing selection metadata")
    return rows


def music_category(site, ident, label, title):
    if site == "nhd":
        return ident == "108"
    if site in ("1ptba", "52pt", "lunacd", "uhd"):
        return ident == "408"
    if site == "pthive":
        return ident in {"410", "412", "414"}
    if re.search(r"video|concert|电影|演唱会|视频|\bMV\b", label, re.I):
        return False
    return bool(re.search(r"music|audio|album|音乐|专辑|单曲|音频", label, re.I)
                or re.search(r"\b(FLAC|ALAC|WAV|APE|DSD|MP3|AAC)\b", title, re.I))
