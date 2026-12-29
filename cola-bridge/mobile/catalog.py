"""LAN-only Cola Music catalog with optional confirmed transfers."""
import hashlib, hmac, ipaddress, json, threading, time
import nexus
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

names = {"mteam": "M-Team", "dic": "DIC", "1ptba": "1PTBA", "52pt": "52PT",
         "lunacd": "LunaCD", "pthive": "PTHive", "uhd": "UHD", "nhd": "NHD"}
SERVER_SITES = tuple(names)
USER_AGENT = "ColaMusic/0.4.18 (fnOS; private library catalog)"


def labels(active):
    display = {k:v for k,v in names.items() if k not in ("uhd","nhd") or k in active}
    used = {value.casefold() for value in display.values()} | set(names)
    for site in sorted(active):
        if not nexus.custom(site):
            continue
        base = nexus.short_name(site)
        label = base
        number = 1
        while label.casefold() in used:
            number += 1
            label = base[:6-len(str(number))] + str(number)
        display[site] = label
        used.add(label.casefold())
    return display


class SiteLoginRequired(Exception):
    """Do not follow a cookie login page or forward the API key."""


class FeedPending(Exception):
    """A private RSS refresh is running outside the phone request."""


class FeedOffline(Exception):
    """Private feed temporarily unreachable."""


def lookup(site, term, key):
    from feeds import uses_enclosure,cache
    from options import candidates
    try:
        if site=="uhd":
            return candidates(site,nexus.uhd_rows(term,key))
        if uses_enclosure(site):
            if nexus.API_KEY.fullmatch(key):
                return candidates(site, nexus.api_rows(site,term,key))
            return cache.search(site,term,key)
        if site=="dic":
            import dic_client
            return candidates(site,dic_client.request("browse",key,term=term))
        if site != 'mteam':
            raise SiteLoginRequired()
        payload = dict(mode='normal', keyword=term, pageNumber=1, pageSize=25, categories=['408','434'])
        req = Request('https://api.m-team.cc/api/torrent/search', data=json.dumps(payload).encode(),
                      headers={'x-api-key':key,'User-Agent':USER_AGENT,'Accept':'application/json',
                               'Content-Type':'application/json'})
        with build_opener(ProxyHandler({}), NoRedirect()).open(req, timeout=4) as r:
            info = json.loads(r.read(2000000))
    except HTTPError as exc:
        with exc:
            if exc.code in (301, 302, 303, 307, 308, 401, 403):
                raise SiteLoginRequired() from None
            raise
    if str(info.get('code'))=='0':
        rows=info['data']['data']
    else:
        raise ValueError()
    return candidates(site,rows)

class Busy(Exception):
    """An upstream search is active or the NAS cooldown has not elapsed."""


class CatalogSearch:
    """Share identical requests without weakening the three-second site limit."""

    def __init__(self, fetch, *, now=time.monotonic, ttl=45, capacity=48, deadline=4.5):
        self.fetch, self.now = fetch, now
        self.ttl, self.capacity, self.deadline = ttl, capacity, deadline
        self.lock = threading.Lock()
        self.pool = ThreadPoolExecutor(max_workers=len(names)+nexus.MAX_EXTRA, thread_name_prefix="catalog")
        self.cache = OrderedDict()
        self.health = {}
        self.rejected_uhd = None
        self.next_allowed = 0.0
        self.inflight = None
        self.unfinished = ()

    def search(self, term, selected, active):
        display = labels(active)
        sites = tuple(s for s in display if s in selected and s in active)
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
            futures = {}
            for site,digest in scope:
                if (site=="uhd" and self.rejected_uhd and self.rejected_uhd[0]==digest
                        and self.now()<self.rejected_uhd[1]):
                    denied=Future()
                    denied.set_exception(SiteLoginRequired())
                    futures[site]=denied
                else:
                    futures[site]=self.pool.submit(self.fetch,site,term,active[site])
            done, pending = wait(futures.values(), timeout=self.deadline)
            results, errors = [], {}
            for site, future in futures.items():
                if future in done and not future.cancelled() and future.exception() is None:
                    results.extend(future.result())
                elif future in done and not future.cancelled() and isinstance(future.exception(), SiteLoginRequired):
                    errors[display[site]] = ('RSS 密钥无效或已过期，请在 UHD 的 RSS 页面生成新链接并更新 catalog.json'
                                             if site=="uhd" else '站点未接受 API 请求，请检查授权方式和权限')
                elif future in done and not future.cancelled() and isinstance(future.exception(), FeedPending):
                    errors[display[site]] = '订阅更新较慢，正在后台刷新，请稍后重新搜索'
                elif future in done and not future.cancelled() and isinstance(future.exception(), FeedOffline):
                    errors[display[site]] = '站点暂时没有响应，请稍后重新搜索'
                else:
                    errors[display[site]] = '目录查询失败，请检查网络和站点授权'
            body = dict(query=term, results=results, site_errors=errors)
            with self.lock:
                for site,digest in scope:
                    self.health[site] = (digest, errors.get(display[site]))
                    if site=="uhd" and futures[site] in done and not futures[site].cancelled():
                        if isinstance(futures[site].exception(),SiteLoginRequired):
                            if not self.rejected_uhd or self.rejected_uhd[0]!=digest or self.now()>=self.rejected_uhd[1]:
                                self.rejected_uhd = (digest,self.now()+300)
                        else:
                            self.rejected_uhd = None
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

    def statuses(self,active):
        import dic_client
        result = []
        with self.lock:
            for site,label in labels(active).items():
                if site=="dic" and site not in active:
                    result.append(dict(id=site,name=label,enabled=False,ok=False,
                                       message="请在 fnOS 的专用浏览器中登录 DIC Music"))
                    continue
                enabled = site in active
                digest,error = self.health.get(site,(None,None))
                checked = enabled and hashlib.sha256(active[site].encode()).digest()==digest
                recent = site not in ("mteam","dic","uhd") and not nexus.API_KEY.fullmatch(active.get(site,""))
                mode = "最近 50 条 · RSS" if recent else "目录搜索"
                message = "未配置" if not enabled else f"{mode} · 搜索时验证"
                if site=="dic" and not checked:
                    checked,error=True,None
                    message="fnOS 已登录"
                elif checked:
                    message = error or f"{mode} · 最近查询成功"
                row=dict(id=site,name=label,enabled=enabled,ok=checked and not error,message=message,
                         recent_only=recent)
                if site=="dic" and enabled:
                    row["fl_tokens"]=dic_client.balance()
                result.append(row)
        return result


searches = CatalogSearch(lookup)


def sites():
    import dic_client
    path = Path('/config/catalog.json')
    cfg = json.loads(path.read_text(encoding="utf-8-sig"))
    # DIC's credential stays in the separate browser. The local generation
    # only invalidates cached selections when that browser signs out.
    config={k:cfg[k].strip() for k in SERVER_SITES if k!="dic" and isinstance(cfg.get(k),str) and cfg[k].strip()}
    nexus.configure(config,cfg)
    generation=dic_client.scope()
    if generation:
        config["dic"]=generation
    return config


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
            statuses=searches.statuses(active)
            return self.answer(200,dict(ok=True,version='cola-1.2' if queue else 'catalog-only-1.0',
                                        sites=statuses, manual_import=bool(queue),
                                        selected_download=bool(queue and active),
                                        qbittorrent_ok=bool(queue),navidrome_ok=bool(queue)))
        if url.path!='/api/v1/search':return self.answer(404,{'detail':'Unknown endpoint'})
        args=parse_qs(url.query)
        term=args.get('q',[''])[0].strip()
        if not 1<=len(term)<=96:return self.answer(400,{'detail':'请输入 1 到 96 个字符'})
        selected=set(args.get('sites',[','.join(active)])[0].split(','))
        if not selected.intersection(active):
            return self.answer(503,{'detail':'Bridge 已连接，尚未配置所选 PT 站点的目录 API 密钥'})
        try:
            body = searches.search(term, selected, active)
        except Busy:
            return self.answer(429, {'detail':'请稍后再搜索'})
        self.answer(200, picks.present(body,active,bool(queue)))
    def do_POST(self):
        from transfer import Invalid, MAX_BYTES
        from options import approved_metainfo, ProviderFailure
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
        stage,site="读取确认","import" if is_import else "select"
        try:
            data=self.rfile.read(int(length))
            if len(data)!=int(length): raise Invalid("文件不完整")
            if not is_import:
                active=sites()
                payload=json.loads(data)
                if not isinstance(payload,dict) or not isinstance(payload.get("selection_id"),str):
                    raise Invalid("选择信息无效，请重新搜索")
                token=payload["selection_id"]
                coupon=payload.get("use_coupon",False)
                if type(coupon) is not bool:
                    raise Invalid("令牌选项无效")
                site,rid=picks.take(token,active,coupon)
                stage="读取站点任务"
                if coupon:
                    data=approved_metainfo(site,rid,active[site],use_coupon=True)
                else:
                    data=approved_metainfo(site,rid,active[site])
            stage="检查存储与下载服务"
            if site in ("uhd","nhd"):
                job=queue.submit(data, provider={"uhd":"uhddolby.com","nhd":"nexushd.org"}[site])
            elif nexus.custom(site):
                job=queue.submit(data, provider=site)
            else:
                job=queue.submit(data)
        except ProviderFailure as exc:
            print("submit",site,exc.stage,exc.code,flush=True)
            return self.answer(502,{'detail':str(exc)})
        except Invalid as exc:
            print("submit",site,stage,"rejected",str(exc),flush=True)
            return self.answer(400,{'detail':str(exc)})
        except (json.JSONDecodeError,UnicodeDecodeError):
            print("submit",site,stage,"invalid-json",flush=True)
            return self.answer(400 if stage=="读取确认" else 502,{'detail':stage+"失败：数据格式异常"})
        except Exception as exc:
            print("submit",site,stage,type(exc).__name__,getattr(exc,"code",None),flush=True)
            return self.answer(502,{'detail':stage+"失败，请先检查下载任务"})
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
