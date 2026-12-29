"""Dedicated NAS browser for a single DIC Music account.

The site owns the login form. The browser retains its own profile, and its
request context handles authentication. No password, cookie, page content,
or session export is available through the companion socket.
"""
import asyncio
import json
from html.parser import HTMLParser
import os
from pathlib import Path
import re
import secrets
import signal
import sys
from urllib.parse import parse_qs, urlsplit

BASE = "https://dicmusic.com"
MARK = Path("/ipc/ready")
API = Path("/ipc/catalog.sock")
MAX_FILE = 4 * 1024 * 1024


class LoginRequired(Exception):
    pass


class InvalidSession(LoginRequired):
    """A stale selection cannot invalidate the current signed-in account."""


class CouponUnavailable(Exception):
    """No verified site offer exists. Never retry using the regular link."""


class Offers(HTMLParser):
    """The browser follows an explicit link offered for this release, exactly once.

    Private URLs and form fields never enter the bridge or the phone response.
    """
    def __init__(self, rid=None):
        super().__init__()
        self.rid = rid
        self.in_balance = False
        self.balance = None
        self.links = {}

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "li" and a.get("id") == "fl_tokens":
            self.in_balance = True
        if tag != "a" or not self.rid:
            return
        href = a.get("href") or ""
        if not (0 < len(href) <= 2048 and href.isascii()) or re.search(r"[\x00-\x20\\\x7f]", href):
            return
        try:
            u = urlsplit(href)
            if (u.netloc or u.scheme or u.fragment or u.path not in ("torrents.php","/torrents.php")
                    or href.startswith("//")):
                return
            params = parse_qs(u.query, keep_blank_values=True, strict_parsing=True, max_num_fields=5)
        except ValueError:
            return
        if any(len(v) != 1 or not v[0] for v in params.values()):
            return
        if params.get("action") != ["download"] or params.get("id") != [self.rid]:
            return
        if set(params) - {"usetoken"} != {"action","id","authkey","torrent_pass"}:
            return
        if "usetoken" in params and params["usetoken"] != ["1"]:
            return
        coupon = "usetoken" in params
        if coupon and "令牌" not in (a.get("title") or "") and "token" not in (a.get("title") or "").lower():
            return
        self.links.setdefault(coupon, {k:v[0] for k,v in params.items()})

    def handle_data(self, text):
        value = text.strip()
        if not self.in_balance:
            return
        # DIC can show two balances in the same counter, e.g. 12+3.
        # Only DIC's own release-specific offer decides eligibility.
        parts = [part.strip() for part in value.split("+")]
        if len(parts) in (1, 2) and all(
                re.fullmatch(r"(?:[0-9]{1,8}|[0-9]{1,3}(?:,[0-9]{3}){1,2})", part)
                for part in parts):
            self.balance = sum(int(part.replace(",", "")) for part in parts)

    def handle_endtag(self, tag):
        if tag == "li":
            self.in_balance = False


def groups(rows):
    result = []
    for row in rows[:25]:
        if not isinstance(row,dict) or not isinstance(row.get("groupName"),str):
            continue
        members=[]
        for member in (row.get("torrents") or [])[:16]:
            if not isinstance(member,dict):
                continue
            fields=("torrentId","format","encoding","media","size","seeders","remasterTitle")
            values={k:str(member.get(k) or "")[:160] for k in fields}
            free = any(member.get(k) in (True, 1, "1") for k in
                       ("isFreeleech", "isNeutralLeech", "isPersonalFreeleech", "freeTorrent"))
            eligible = not free and member.get("canUseToken") is True
            values.update(free=free, eligible=eligible, coupon_note=(
                "已免费，无需令牌" if free else "可使用免费令牌" if eligible else "此版本暂不支持令牌"))
            if re.fullmatch(r"[1-9][0-9]{0,19}",values["torrentId"]):
                members.append(values)
        if members:
            result.append({"groupName":row["groupName"][:220],
                           "artist":str(row.get("artist") or "")[:120],"torrents":members})
    return result


class Browser:
    def __init__(self, context):
        self.ctx = context
        self.lock = asyncio.Lock()
        self.changed = asyncio.Event()
        self.issued = {}
        self.recent_attempts = {}
        self.balance_updated = 0.0

    def signed_out(self):
        MARK.unlink(missing_ok=True)
        self.issued.clear()
        self.set_balance(None)

    def set_balance(self, amount):
        # Store only a count for the signed-in catalog, never an account page.
        path = MARK.with_name("balance")
        if amount is None:
            path.unlink(missing_ok=True)
            self.balance_updated = 0.0
        else:
            tmp = path.with_suffix(".next")
            tmp.write_text(str(amount))
            tmp.replace(path)
            self.balance_updated = asyncio.get_running_loop().time()

    async def refresh_balance(self):
        try:
            raw = await self.request("/index.php", {}, 4_000_000)
            page = Offers()
            page.feed(raw.decode("utf8", "replace"))
            self.set_balance(page.balance)
        except Exception:
            self.set_balance(None)


    async def request(self,path,params,limit):
        r = await self.ctx.request.get(BASE+path,params=params,max_redirects=0,
                                       timeout=7000 if path=="/torrents.php" else 3800)
        try:
            if r.status in (301,302,303,307,308,401,403):
                raise LoginRequired
            if r.status!=200 or int(r.headers.get("content-length",0))>limit:
                raise ValueError
            data=await r.body()
            if len(data)>limit:
                raise ValueError
            return data
        finally:
            await r.dispose()

    async def verify(self):
        # Verify the browser's own session on startup and after user navigation.
        # Do not forward the index response. The balance is fetched separately.
        try:
            data=await self.request("/ajax.php",{"action":"index"},1024*1024)
            if json.loads(data).get("status")!="success":
                raise LoginRequired
            if not MARK.exists():
                tmp=MARK.with_suffix(".next")
                tmp.write_text(secrets.token_hex(16))
                tmp.replace(MARK)
                print("DIC signed in")
        except LoginRequired:
            self.signed_out()

    async def watch(self):
        while True:
            await self.changed.wait()
            await asyncio.sleep(1)
            self.changed.clear()
            async with self.lock:
                try:
                    await self.verify()
                    if MARK.exists() and not self.balance_updated:
                        await self.refresh_balance()
                except Exception:
                    print("DIC sign-in status unavailable")

    async def execute(self,msg):
        if not MARK.exists() or msg.get("scope")!=MARK.read_text():
            raise InvalidSession
        op=msg["op"]
        if op=="browse":
            term=msg["term"]
            if not isinstance(term,str) or not 1<=len(term.strip())<=96:
                raise ValueError
            raw=await self.request("/ajax.php",{"action":"browse","searchstr":term,
                                   "filter_cat[1]":"1"},2_000_000)
            data=json.loads(raw)
            if data.get("status")!="success":
                raise ValueError
            rows=data["response"]["results"]
            out=groups(rows)
            group_ids={str(member.get("torrentId")):str(group.get("groupId",""))
                       for group in rows[:25] if isinstance(group,dict)
                       for member in (group.get("torrents") or [])[:16] if isinstance(member,dict)}
            now=asyncio.get_running_loop().time()
            self.issued={k:v for k,v in self.issued.items() if v[0]>now}
            self.recent_attempts={k:v for k,v in self.recent_attempts.items() if v>now}
            for group in out:
                for member in group["torrents"]:
                    rid=member["torrentId"]
                    gid=group_ids.get(rid,"")
                    if not re.fullmatch("[1-9][0-9]{0,19}",gid):
                        member["eligible"]=False
                        member["coupon_note"]="缺少专辑信息，无法核实令牌"
                    self.issued[rid]=(now+1900,gid,member["eligible"])
            return json.dumps(out).encode()
        if op=="select":
            rid=msg["id"]
            if not re.fullmatch("[1-9][0-9]{0,19}",rid):
                raise ValueError
            coupon=msg.get("use_coupon",False)
            if type(coupon) is not bool:
                raise ValueError
            expiry,gid,eligible=self.issued.pop(rid,(0,None,False))
            now=asyncio.get_running_loop().time()
            if expiry<now:
                raise ValueError
            if coupon and (not eligible or self.recent_attempts.get(rid,0)>now):
                raise CouponUnavailable
            if not re.fullmatch("[1-9][0-9]{0,19}",gid or ""):
                raise ValueError
            # Fetch a fresh authenticated offer after confirmation. Never manufacture
            # a redemption link, follow a redirect or retry with a different option.
            raw=await self.request("/torrents.php",{"id":gid},5_000_000)
            offers=Offers(rid)
            offers.feed(raw.decode("utf8","replace"))
            self.set_balance(offers.balance)
            if coupon:
                if not offers.balance or True not in offers.links:
                    raise CouponUnavailable
                self.recent_attempts[rid]=now+1900
                self.set_balance(None)
            if coupon not in offers.links:
                raise ValueError
            data=await self.request("/torrents.php",offers.links[coupon],MAX_FILE)
            if not data.startswith(b"d"):
                raise ValueError
            if coupon:
                self.changed.set()
            return data
        raise ValueError

    async def serve(self,reader,writer):
        try:
            try:
                msg=json.loads(await asyncio.wait_for(reader.readline(),2))
                async with self.lock:
                    result=await self.execute(msg)
                reply=b"OK\n"+result
            except CouponUnavailable:
                reply=b"COUPON\n"
            except InvalidSession:
                reply=b"LOGIN\n"
            except LoginRequired:
                self.signed_out()
                reply=b"LOGIN\n"
            except Exception:
                reply=b"ERROR\n"
            writer.write(reply)
            await writer.drain()
        except OSError:
            pass
        finally:
            writer.close()


async def main():
    from playwright.async_api import async_playwright
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from dic_console import web_listener
    os.umask(0o077)
    MARK.unlink(missing_ok=True)
    MARK.with_name("balance").unlink(missing_ok=True)
    API.unlink(missing_ok=True)
    stopped=asyncio.Event()
    for sig in (signal.SIGINT,signal.SIGTERM):
        asyncio.get_running_loop().add_signal_handler(sig,stopped.set)
    async with async_playwright() as pw:
        ctx=await pw.firefox.launch_persistent_context(
            "/profile/firefox",headless=False,no_viewport=True,accept_downloads=False,
            firefox_user_prefs={"signon.rememberSignons":False,
                                "browser.formfill.enable":False,
                                "browser.shell.checkDefaultBrowser":False,
                                "browser.startup.page":0,
                                "browser.sessionstore.resume_from_crash":False})
        ctx.on("close",lambda _:stopped.set())
        runner=Browser(ctx)
        page=ctx.pages[0] if ctx.pages else await ctx.new_page()
        def navigated(frame):
            if frame==page.main_frame and urlsplit(frame.url).hostname=="dicmusic.com":
                runner.changed.set()
        page.on("framenavigated",navigated)
        try:
            await page.goto(BASE+"/login.php",wait_until="domcontentloaded",timeout=22000)
        except Exception:
            print("DIC website not ready, refresh in the private browser")
        Path("/tmp/cola-display").write_text(json.dumps({k:os.environ[k] for k in ("DISPLAY","XAUTHORITY")}))
        runner.changed.set()
        watcher=asyncio.create_task(runner.watch())
        async with (await web_listener(),
                    await asyncio.start_unix_server(runner.serve,path=str(API),limit=4096)):
            os.chmod(API,0o600)
            print("DIC browser ready")
            await stopped.wait()
        Path("/console/web.sock").unlink(missing_ok=True)
        watcher.cancel()
        runner.signed_out()
        API.unlink(missing_ok=True)
        await ctx.close()


if __name__=="__main__":
    asyncio.run(main())
