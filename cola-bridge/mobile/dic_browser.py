"""Dedicated NAS browser for a single DIC Music account.

The site owns the login form. The browser retains its own profile, and its
request context handles authentication. No password, cookie, page content,
or session export is available through the companion socket.
"""
import asyncio
import json
import os
from pathlib import Path
import re
import secrets
import signal
import sys
from urllib.parse import urlsplit

BASE = "https://dicmusic.com"
MARK = Path("/ipc/ready")
API = Path("/ipc/catalog.sock")
MAX_FILE = 4 * 1024 * 1024


class LoginRequired(Exception):
    pass


class InvalidSession(LoginRequired):
    """A stale selection cannot invalidate the current signed-in account."""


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

    def signed_out(self):
        MARK.unlink(missing_ok=True)
        self.issued.clear()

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
        # Only the success flag is used. No account data is retained here.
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
            out=groups(data["response"]["results"])
            now=asyncio.get_running_loop().time()
            self.issued={k:v for k,v in self.issued.items() if v>now}
            for group in out:
                for member in group["torrents"]:
                    self.issued[member["torrentId"]]=now+1900
            return json.dumps(out).encode()
        if op=="select":
            rid=msg["id"]
            if not re.fullmatch("[1-9][0-9]{0,19}",rid):
                raise ValueError
            if self.issued.pop(rid,0)<asyncio.get_running_loop().time():
                raise ValueError
            data=await self.request("/torrents.php",{"action":"download","id":rid},MAX_FILE)
            if not data.startswith(b"d"):
                raise ValueError
            return data
        raise ValueError

    async def serve(self,reader,writer):
        try:
            try:
                msg=json.loads(await asyncio.wait_for(reader.readline(),2))
                async with self.lock:
                    result=await self.execute(msg)
                reply=b"OK\n"+result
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
