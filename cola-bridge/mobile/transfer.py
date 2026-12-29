"""Small, bounded private audio-job adapter. No phone-provided URLs, paths or credentials."""
import hashlib
import http.cookiejar
import json
import os
import re
import sqlite3
import threading
import time
import uuid
from pathlib import Path
from urllib.parse import urlencode, urlsplit
from urllib.error import HTTPError
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener

from catalog import NoRedirect
import library

MAX_BYTES = 4 * 1024 * 1024
AUDIO = {".flac", ".wav", ".mp3", ".ogg", ".opus", ".aac", ".m4a", ".alac", ".aif", ".aiff",
         ".ape", ".wv", ".dsf", ".dff", ".wma", ".mpc", ".mka", ".tak"}
EXTRAS = {".cue", ".jpg", ".jpeg", ".png", ".webp", ".txt", ".log", ".md5", ".lrc", ".nfo",
          ".sfv", ".pdf", ".gif", ".m3u", ".m3u8", ".accurip", ".bmp", ".tif", ".tiff"}
SITES = ("m-team.cc", "m-team.io", "dicmusic.com", "tracker.52dic.vip", "1ptba.com", "52pt.site",
         "lunacd.cc", "pthive.site")


class Invalid(ValueError):
    pass


def check(ok, message="无法识别此音乐文件"):
    if not ok:
        raise Invalid(message)


def allowed_url(url, hosts=SITES):
    p = urlsplit(url)
    host = p.hostname or ""
    return (p.scheme == "https" and p.port in (None, 443) and p.username is None and
            not p.fragment and bool(re.fullmatch(r"[a-z0-9.-]+", host)) and
            any(host == suffix or host.endswith("." + suffix) for suffix in hosts))


def decode(data):
    """Read original bencode offsets. Re-encoding info would change some torrent IDs."""
    check(isinstance(data, bytes) and 0 < len(data) <= MAX_BYTES)
    pos = tokens = 0
    span = None

    def read(depth=0):
        nonlocal pos, tokens, span
        tokens += 1
        check(depth < 18 and tokens < 60000 and pos < len(data))
        tag = data[pos:pos + 1]
        if tag in (b"l", b"d"):
            pos += 1
            container = [] if tag == b"l" else {}
            while data[pos:pos+1] != b"e":
                if tag == b"l":
                    container.append(read(depth + 1))
                else:
                    key = read(depth + 1)
                    check(isinstance(key, bytes) and key not in container)
                    start = pos
                    container[key] = read(depth + 1)
                    if not depth and key == b"info":
                        span = data[start:pos]
            pos += 1
            return container
        if tag == b"i":
            end = data.find(b"e", pos + 1, pos + 24)
            check(end != -1 and re.fullmatch(rb"-?(0|[1-9]\d*)", data[pos+1:end]))
            number = int(data[pos+1:end])
            pos = end + 1
            return number
        end = data.find(b":", pos, pos + 10)
        check(end != -1 and data[pos:end].isdigit())
        size = int(data[pos:end])
        pos = end + 1
        check(pos + size <= len(data))
        pos += size
        return data[pos-size:pos]

    root = read()
    check(pos == len(data) and isinstance(root, dict) and span)
    return root, span


def component(raw):
    check(isinstance(raw, bytes) and 0 < len(raw) <= 255)
    value = raw.decode("utf8")
    check(value.strip() and value == value.strip() and not value.startswith(".") and
          not re.search(r"[\\/:\x00-\x1f]", value), "文件名不安全")
    return value


def parse(data, *, provider=None):
    top, info_bytes = decode(data)
    info = top[b"info"]
    check(isinstance(info, dict) and info.get(b"private") == 1, "仅接受授权的私有音乐任务")
    check(not set(top) & {b"url-list", b"httpseeds", b"nodes", b"similar", b"collections"})
    trackers = [top[b"announce"]]
    for tier in top.get(b"announce-list", []):
        check(isinstance(tier, list))
        trackers.extend(tier)
    # A custom source is allowed only for its own confirmed selection, never a manual import.
    origins = (provider.removeprefix("www."),) if provider else SITES
    check(all(isinstance(t, bytes) and allowed_url(t.decode("ascii"),origins) for t in trackers),
          "不支持此来源")
    check(b"meta version" not in info, "此版本仅支持 v1 文件")
    name = component(info[b"name"])
    check(info.get(b"name.utf-8", info[b"name"]) == info[b"name"])
    multi = b"files" in info
    check(multi != (b"length" in info))
    files = info[b"files"] if multi else [info]
    check(isinstance(files, list) and 1 <= len(files) <= 1024)
    total = 0
    audio = []
    for row in files:
        check(isinstance(row, dict) and not row.get(b"attr") and b"symlink path" not in row)
        length = row[b"length"]
        check(type(length) is int and length >= 0)
        if multi:
            parts = row[b"path"]
            check(isinstance(parts, list) and 0 < len(parts) <= 15 and
                  row.get(b"path.utf-8", parts) == parts)
            path = "/".join([name] + [component(p) for p in parts])
        else:
            path = name
        suffix = Path(path).suffix.lower()
        check(suffix in AUDIO | EXTRAS, "只支持音乐、封面和相关说明文件")
        if suffix in AUDIO and length:
            audio.append((path, length))
        total += length
    check(audio and len({s.casefold() for s, _ in audio}) == len(audio))
    chunk = info[b"piece length"]
    check(isinstance(chunk, int) and chunk > 0 and isinstance(info[b"pieces"], bytes))
    check(len(info[b"pieces"]) == 20 * ((total + chunk - 1) // chunk))
    return {"hash": hashlib.sha1(info_bytes, usedforsecurity=False).hexdigest(),
            "name": name, "audio": audio, "bytes": total}


class Qbit:
    """Single local WebUI session. Authentication material never goes to the phone."""
    def __init__(self, port, credential_file):
        self.base = f"http://127.0.0.1:{int(port)}"
        self.file = Path(credential_file)
        self.client = build_opener(NoRedirect(), ProxyHandler({}),
                                   HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.expires = 0

    def raw(self, path, data=None, mime="application/x-www-form-urlencoded"):
        req = Request(self.base + "/api/v2/" + path, data=data,
                      headers={"Origin": self.base, "Referer": self.base + "/", "Content-Type": mime})
        try:
            with self.client.open(req, timeout=6) as r:
                return r.read(3_000_000)
        except OSError:
            self.expires = 0
            raise

    def auth(self):
        if time.monotonic() >= self.expires:
            values = json.loads(self.file.read_text())
            check(self.raw("auth/login", urlencode(values).encode()).strip() == b"Ok.",
                  "下载服务暂时不可用")
            self.expires = time.monotonic() + 600

    def get(self, path, **kv):
        self.auth()
        endpoint = path + "?" + urlencode(kv)
        try:
            return json.loads(self.raw(endpoint))
        except HTTPError as exc:
            # The WebUI can expire a session before our timer. Only retry a
            # read, never add a second time after an ambiguous submission.
            exc.close()
            if exc.code not in (401,403):
                raise
            self.expires=0
            self.auth()
            return json.loads(self.raw(endpoint))

    def add(self, content, destination, incoming):
        self.auth()
        boundary = uuid.uuid4().hex
        parts = []
        fields = {"savepath": destination, "autoTMM": "false", "paused": "false",
                  "downloadPath": incoming, "useDownloadPath": "true",
                  "tags": "ColaMusic", "contentLayout": "Original"}
        for name, value in fields.items():
            parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
        parts.extend([f'--{boundary}\r\nContent-Disposition: form-data; name="torrents"; filename="music.torrent"\r\nContent-Type: application/x-bittorrent\r\n\r\n'.encode(),
                      content, f'\r\n--{boundary}--\r\n'.encode()])
        check(self.raw("torrents/add", b"".join(parts),
                       "multipart/form-data; boundary=" + boundary).strip() == b"Ok.",
              "下载服务暂未接受任务")


class Queue:
    def __init__(self, qbit, root, alias, database, ledger, limit, incoming):
        self.qbit, self.root, self.alias = qbit, root, alias
        self.incoming = incoming
        self.database, self.limit = Path(database), limit
        check(root != incoming and "/" not in alias and alias not in ("", ".", ".."))
        for path in (root, incoming):
            check(path.startswith("/") and len(Path(path).parts) >= 3 and
                  ".." not in Path(path).parts and str(Path(path)) == path)
        self.lock = threading.RLock()
        self.wake = threading.Event()
        self.client_lock=threading.Lock()
        self.db = sqlite3.connect(ledger, check_same_thread=False)
        self.db.execute("""CREATE TABLE IF NOT EXISTS jobs(
            id TEXT PRIMARY KEY, hash TEXT UNIQUE, name TEXT, audio TEXT, created INTEGER,
            state TEXT, progress REAL, tracks TEXT, detail TEXT, bytes INTEGER)""")
        self.db.row_factory = sqlite3.Row

    @staticmethod
    def public(row):
        return {**{k: row[k] for k in ("id","name","state","progress","detail")},
                "tracks": json.loads(row["tracks"])}

    def job(self, key):
        return self.db.execute("SELECT * FROM jobs WHERE id=?", (key,)).fetchone()

    def submit(self, data, *, provider=None):
        try:
            item = parse(data, provider=provider)
        except (ValueError, KeyError, IndexError, TypeError, AttributeError) as exc:
            if isinstance(exc, Invalid):
                raise
            raise Invalid("无法解析音乐文件") from None
        with self.lock:
            prior = self.db.execute("SELECT * FROM jobs WHERE hash=?", (item["hash"],)).fetchone()
            if prior:
                return self.public(prior)
            check(item["bytes"] <= self.limit, "文件过大")
            count, reserved = self.db.execute(
                "SELECT count(*),coalesce(sum(bytes),0) FROM jobs WHERE state IN ('queued','downloading')"
            ).fetchone()
            check(count < 24, "请等待部分任务完成")
            fs = min((os.statvfs(d) for d in ("/music","/incoming")), key=lambda st: st.f_bavail*st.f_frsize)
            check(fs.f_bavail * fs.f_frsize - reserved - item["bytes"] > 10 * 1024**3, "曲库空间不足")
            # Never let the client merge existing directories or follow a dangling root link.
            check(not any(os.path.lexists(Path(d) / item["name"]) for d in ("/music","/incoming")), "已有同名文件")
            check(not self.db.execute(
                "SELECT 1 FROM jobs WHERE name=? COLLATE NOCASE AND state IN ('queued','downloading')",
                (item["name"],)).fetchone(), "已有同名任务")
            with self.client_lock:
                check(not self.qbit.get("torrents/info", hashes=item["hash"]), "已有相同的下载任务")
            job_id = uuid.uuid4().hex
            with self.db:
                self.db.execute("INSERT INTO jobs VALUES(?,?,?,?,?,'queued',0,'[]','',?)",
                                (job_id,item["hash"],item["name"],json.dumps(item["audio"]),
                                 int(time.time()),item["bytes"]))
            try:
                with self.client_lock:
                    self.qbit.add(data, self.root, self.incoming)
            except Invalid:
                self.update(job_id, "error", 0, "任务未被接受，请检查下载服务")
                raise
            except OSError:
                # A lost add response is ambiguous. Reconcile, never immediately submit twice.
                pass
            self.wake.set()
            return self.public(self.job(job_id))

    def update(self, jid, state, progress, message="", tracks=None):
        with self.lock, self.db:
            self.db.execute("UPDATE jobs SET state=?, progress=?, detail=?, tracks=? WHERE id=?",
                            (state,progress,message,json.dumps(tracks or []),jid))

    def index(self, row):
        files = json.loads(row["audio"])
        if self.database.name=="library.sock":
            return library.indexed(files)
        return library.query_index(self.database,self.alias,files)

    def refresh(self):
        with self.lock:
            rows = self.db.execute("SELECT * FROM jobs WHERE state NOT IN ('ready','error')").fetchall()
            if not rows:
                return
        with self.client_lock:
            data = self.qbit.get("torrents/info", hashes="|".join(r["hash"] for r in rows))
        snapshots = {v["hash"]:v for v in data}
        for row in rows:
            job = row["id"]
            snap = snapshots.get(row["hash"])
            if not snap:
                if time.time()-row["created"] > 120:
                    self.update(job,"error",0,"未找到任务，请检查下载服务")
                continue
            if snap.get("state") in ("error","missingFiles"):
                self.update(job,"error",0,"保存失败，请检查曲库写入权限")
                continue
            progress = min(1.0,max(0.0,float(snap.get("progress",0))))
            if progress < 1 or snap.get("state") not in ("uploading","pausedUP","queuedUP","stalledUP","forcedUP","stoppedUP"):
                self.update(job,"downloading",progress)
                continue
            if row["state"] != "indexing":
                try:
                    for relative,size in json.loads(row["audio"]):
                        check(snap.get("save_path","").rstrip("/") == self.root)
                        library.verify(relative,size)
                except (ValueError, OSError):
                    self.update(job,"error",1,"文件未能加入曲库，请检查文件或目录权限")
                    continue
                self.update(job,"indexing",1,"正在加入曲库")
            tracks = self.index(row)
            if len(tracks) == len(json.loads(row["audio"])):
                self.update(job,"ready",1,"",tracks)
            else:
                detail = f"正在加入曲库 · {len(tracks)}/{len(json.loads(row['audio']))}"
                if row["detail"] != detail or json.loads(row["tracks"]) != tracks:
                    self.update(job,"indexing",1,detail,tracks)

    def list(self):
        with self.lock:
            return [self.public(r) for r in self.db.execute("SELECT * FROM jobs ORDER BY rowid DESC LIMIT 100")]

    def poll_delay(self):
        with self.lock:
            states = {row[0] for row in self.db.execute(
                "SELECT DISTINCT state FROM jobs WHERE state IN ('queued','downloading','indexing')")}
        if "indexing" in states or "queued" in states:
            return 2
        return 4 if states else 30

    def monitor(self):
        while True:
            self.wake.clear()
            try:
                self.refresh()
                delay=self.poll_delay()
            except (OSError, ValueError, sqlite3.Error, KeyError, TypeError):
                delay=8
            self.wake.wait(delay)
