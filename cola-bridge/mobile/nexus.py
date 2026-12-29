"""NexusPHP provider configuration. Only private NAS files can add an origin."""
import html
import ipaddress
import json
import os
import re
import stat
from http.client import HTTPSConnection
from urllib.parse import urlencode
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener


API_KEY = re.compile(r"[0-9]{1,20}\|[a-zA-Z0-9]{40,100}")
PASSKEY = re.compile(r"[a-fA-F0-9]{32}")
KNOWN = {"lunacd.cc": "lunacd", "www.lunacd.cc": "lunacd", "pthive.site": "pthive",
         "1ptba.com": "1ptba", "52pt.site": "52pt"}
MAX_EXTRA = 8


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


def handlers(site):
    return (_PublicOrigin(),) if custom(site) else ()


def custom(site):
    """The exact DNS name doubles as a stable Android filter ID."""
    return (isinstance(site, str) and len(site) <= 48
            and re.fullmatch(r"(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,24}", site) is not None
            and site.split(".")[-1] not in ("local", "lan", "internal", "localhost", "home", "arpa")
            and site not in KNOWN)


def host(site):
    if site == "lunacd":
        return "www.lunacd.cc"
    if site == "pthive":
        return "pthive.site"
    if custom(site):
        return site
    raise ValueError("Unknown provider")


def _read_one(path):
    # Ignore links, devices, partial uploads, invalid encodings and multiline files.
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as f:
        meta = os.fstat(f.fileno())
        if not stat.S_ISREG(meta.st_mode) or meta.st_nlink != 1 or meta.st_size > 256:
            return ""
        return f.read(257).decode("utf-8-sig").strip()


def configure(config, values, directory):
    """Support existing catalog entries plus one credential per private host.txt."""
    for domain, site in KNOWN.items():
        value = values.get(domain)
        if isinstance(value, str) and value.strip():
            config.setdefault(site, value.strip())
    count = 0
    for path in sorted(directory.glob("*.txt")):
        domain = path.stem.lower()
        site = KNOWN.get(domain, domain)
        if domain not in KNOWN and (not custom(domain) or count >= MAX_EXTRA):
            continue
        try:
            value = _read_one(path)
        except (OSError, UnicodeError):
            continue
        if not (API_KEY.fullmatch(value) or PASSKEY.fullmatch(value)):
            continue
        if site in ("1ptba", "52pt") and not PASSKEY.fullmatch(value):
            continue
        if domain not in KNOWN:
            count += 1
        config[site] = value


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
    if site in ("1ptba", "52pt", "lunacd"):
        return ident == "408"
    if site == "pthive":
        return ident in {"410", "412", "414"}
    if re.search(r"video|concert|电影|演唱会|视频|\bMV\b", label, re.I):
        return False
    return bool(re.search(r"music|audio|album|音乐|专辑|单曲|音频", label, re.I)
                or re.search(r"\b(FLAC|ALAC|WAV|APE|DSD|MP3|AAC)\b", title, re.I))
