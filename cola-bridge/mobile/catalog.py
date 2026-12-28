"""LAN-only Cola Music catalog with optional confirmed transfers."""
import hashlib, hmac, ipaddress, json, threading, time
from collections import OrderedDict
from concurrent.futures import Future, ThreadPoolExecutor, TimeoutError, wait
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit, parse_qs, urlencode
from urllib.request import Request, build_opener, HTTPRedirectHandler, ProxyHandler
from urllib.error import HTTPError

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *a, **kw):
        return None

names = {"dic": "DIC Music", "mteam": "M-Team"}
USER_AGENT = "ColaMusic/0.4.12 (fnOS; private library catalog)"


class SiteLoginRequired(Exception):
    """Do not follow a cookie login page or forward the API key."""


def lookup(site, term, key):
    if site == 'dic':
        req = Request('https://dicmusic.com/ajax.php?' + urlencode(dict(action='browse', searchstr=term)),
                      headers={'Authorization':key, 'Accept':'application/json'})
    elif site == 'mteam':
        payload = dict(mode='normal', keyword=term, pageNumber=1, pageSize=25, categories=['408','434'])
        req = Request('https://api.m-team.cc/api/torrent/search', data=json.dumps(payload).encode(),
                      headers={'x-api-key':key, 'Content-Type':'application/json'})
    else:
        raise ValueError()
    req.add_header("User-Agent", USER_AGENT)
    req.add_header("Accept", "application/json")
    try:
        with build_opener(ProxyHandler({}), NoRedirect()).open(req, timeout=4) as r:
            info = json.loads(r.read(2000000))
    except HTTPError as exc:
        with exc:
            if exc.code in (301, 302, 303, 307, 308, 401, 403):
                raise SiteLoginRequired() from None
            raise
    if site=='dic' and info.get('status')=='success':
        rows=info['response']['results']
    elif site=='mteam' and str(info.get('code'))=='0':
        rows=info['data']['data']
    else:
        raise ValueError()
    from options import candidates
    return candidates(site,rows)

class Busy(Exception):
    """An upstream search is active or the NAS cooldown has not elapsed."""


class CatalogSearch:
    """Share identical requests without weakening the three-second site limit."""

    def __init__(self, fetch, *, now=time.monotonic, ttl=45, capacity=48, deadline=4.5):
        self.fetch, self.now = fetch, now
        self.ttl, self.capacity, self.deadline = ttl, capacity, deadline
        self.lock = threading.Lock()
        self.pool = ThreadPoolExecutor(max_workers=len(names), thread_name_prefix="catalog")
        self.cache = OrderedDict()
        self.next_allowed = 0.0
        self.inflight = None
        self.unfinished = ()

    def search(self, term, selected, active):
        sites = tuple(s for s in names if s in selected and s in active)
        if not sites:
            raise ValueError("No configured sites selected")
        # Share no results across a credential rotation. Never persist queries or keys.
        scope = tuple((s, hashlib.sha256(active[s].encode()).digest()) for s in sites)
        identity = (term, scope)
        with self.lock:
            now = self.now()
            for key in list(self.cache):
                if self.cache[key][0] <= now:
                    del self.cache[key]
            if identity in self.cache:
                self.cache.move_to_end(identity)
                return self.cache[identity][1]
            if self.inflight:
                current, promise = self.inflight
                if current != identity:
                    raise Busy()
                owner = False
            else:
                if now < self.next_allowed or any(not f.done() for f in self.unfinished):
                    raise Busy()
                self.next_allowed = now + 3
                owner = True
                promise = Future()
                self.inflight = (identity, promise)
        if not owner:
            try:
                return promise.result(timeout=self.deadline + 0.25)
            except TimeoutError as exc:
                raise Busy() from exc

        try:
            futures = {s: self.pool.submit(self.fetch, s, term, active[s]) for s in sites}
            done, pending = wait(futures.values(), timeout=self.deadline)
            results, errors = [], {}
            for site, future in futures.items():
                if future in done and not future.cancelled() and future.exception() is None:
                    results.extend(future.result())
                elif future in done and not future.cancelled() and isinstance(future.exception(), SiteLoginRequired):
                    errors[names[site]] = '站点未接受 API 请求，请检查授权方式和权限'
                else:
                    errors[names[site]] = '目录查询失败，请检查网络和站点授权'
            body = dict(query=term, results=results, site_errors=errors)
            with self.lock:
                self.unfinished = tuple(pending)
                if not errors:
                    self.cache[identity] = (self.now() + self.ttl, body)
                    while len(self.cache) > self.capacity:
                        self.cache.popitem(last=False)
            promise.set_result(body)
            return body
        except Exception as exc:
            promise.set_exception(exc)
            raise
        finally:
            with self.lock:
                self.inflight = None


searches = CatalogSearch(lookup)


def sites():
    cfg = json.loads(Path('/config/catalog.json').read_text())
    return {k:cfg[k].strip() for k in names if isinstance(cfg.get(k),str) and cfg[k].strip()}


class Catalog(BaseHTTPRequestHandler):
    server_version='ColaCatalog'
    sys_version=''
    def setup(self):
        super().setup()
        self.connection.settimeout(8)
    def log_message(self,*a):
        pass
    def answer(self,status,body):
        raw=json.dumps(body,ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type','application/json; charset=utf-8')
        self.send_header('Content-Length',str(len(raw)))
        # This HTTP/1.0 handler serves one request per socket. OkHttp shares
        # its pool across reads and writes and must retire this socket before
        # the next confirmation, which deliberately has retries disabled.
        self.send_header('Connection','close')
        self.send_header('Cache-Control','no-store')
        self.end_headers()
        self.wfile.write(raw)
    def authenticated(self):
        if ipaddress.ip_address(self.client_address[0]) not in lan:
            self.answer(403,{'detail':'LAN only'})
            return False
        key=self.headers.get('X-Bridge-Key','')
        if not key or not hmac.compare_digest(hashlib.sha256(key.encode()).hexdigest(),expected):
            self.answer(401,{'detail':'Invalid bridge key'})
            return False
        return True
    def do_GET(self):
        if not self.authenticated(): return
        url=urlsplit(self.path)
        if url.path=='/api/v1/jobs': return self.answer(200,[])
        if url.path=='/api/v1/cola/jobs':
            return self.answer(200,queue.list() if queue else [])
        try:
            active=sites()
        except Exception:
            return self.answer(503,{'detail':'配置不可用'})
        if url.path=='/api/v1/status':
            statuses=[dict(id=k,name=n,enabled=k in active,ok=False,
                message='目录密钥已配置，搜索时验证' if k in active else '未配置站点 API 密钥') for k,n in names.items()]
            return self.answer(200,dict(ok=True,version='cola-1.1' if queue else 'catalog-only-1.0',
                                        sites=statuses, manual_import=bool(queue),
                                        selected_download=bool(queue and active),
                                        qbittorrent_ok=bool(queue),navidrome_ok=bool(queue)))
        if url.path!='/api/v1/search':return self.answer(404,{'detail':'Unknown endpoint'})
        args=parse_qs(url.query)
        term=args.get('q',[''])[0].strip()
        if not 1<=len(term)<=96:return self.answer(400,{'detail':'请输入 1 到 96 个字符'})
        selected=set(args.get('sites',[','.join(names)])[0].split(','))
        if not selected.intersection(active):
            return self.answer(503,{'detail':'Bridge 已连接，尚未配置所选 PT 站点的目录 API 密钥'})
        try:
            body = searches.search(term, selected, active)
        except Busy:
            return self.answer(429, {'detail':'请稍后再搜索'})
        self.answer(200, picks.present(body,active,bool(queue)))
    def do_POST(self):
        from transfer import Invalid, MAX_BYTES
        from options import approved_metainfo
        if not self.authenticated(): return
        if not queue or self.path not in ('/api/v1/cola/select','/api/v1/cola/import'):
            return self.answer(405,{'detail':'当前服务不支持此操作'})
        if self.headers.get("X-Cola-Confirm") != "1" or self.headers.get('Origin'):
            return self.answer(403,{'detail':'请在应用内确认'})
        is_import=self.path.endswith("/import")
        if self.headers.get_content_type() != ("application/x-bittorrent" if is_import else "application/json"):
            return self.answer(415,{'detail':'格式不支持'})
        length=self.headers.get("Content-Length","")
        if (self.headers.get("Transfer-Encoding") or not length.isdecimal() or len(length)>9
                or not 0<int(length)<=(MAX_BYTES if is_import else 512)):
            return self.answer(413,{'detail':'文件大小不符合要求'})
        if not writing.acquire(timeout=3):
            return self.answer(429,{'detail':'请稍后再试'})
        try:
            data=self.rfile.read(int(length))
            if len(data)!=int(length): raise Invalid("文件不完整")
            if not is_import:
                active=sites()
                token=json.loads(data)["selection_id"]
                site,rid=picks.take(token,active)
                data=approved_metainfo(site,rid,active[site])
            job=queue.submit(data)
        except Invalid as exc:
            return self.answer(400,{'detail':str(exc)})
        except Exception:
            return self.answer(502,{'detail':'暂时无法处理，请先查看下载列表'})
        finally:
            writing.release()
        self.answer(202,job)
    def do_DELETE(self):
        self.answer(405,{'detail':'不支持删除'})


def main():
    global expected, lan, picks, queue, writing
    from options import Picks
    from transfer import Qbit, Queue
    settings=json.loads(Path('/config/service.json').read_text())
    expected=Path('/config/digest').read_text().strip()
    if len(expected)!=64: raise ValueError('invalid pairing')
    lan=ipaddress.ip_network(settings["lan"])
    bind=ipaddress.ip_address(settings["bind"])
    if bind not in lan or not bind.is_private or bind.is_unspecified: raise ValueError('private LAN required')
    writing=threading.BoundedSemaphore(1)
    picks=Picks()
    queue=None
    if settings.get("enable"):
        client=Qbit(settings["qbit_port"],"/config/qbit.json")
        client.auth()
        queue=Queue(client,settings["destination"],settings["alias"],"/lookup/library.sock",
                    "/state/jobs.sqlite",settings.get("limit_bytes",12*1024**3),settings["incoming"])
        threading.Thread(target=queue.monitor,daemon=True).start()
    ThreadingHTTPServer((str(bind),8765),Catalog).serve_forever()
