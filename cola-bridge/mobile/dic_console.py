"""Single-session fnOS Firefox viewer for fnOS App Center or an interactive SSH operator."""
import asyncio
import base64
import fcntl
import json
import os
from pathlib import Path
import posixpath
import re
import secrets
import signal
import sys

HOST = b"127.0.0.1:48765"
VIEWER = Path("/usr/share/novnc")
READY = Path("/ipc/ready")
IMPORT = re.compile(r"""(?m)^(\s*(?:import|export)\s+[^;\n]*?\bfrom\s+['"])(\.[^'"]+)(['"])""")


def viewer_page(root=VIEWER):
    # Serve only the transitive dependencies of the packaged noVNC client.
    # An import map lets one page load without any external HTTP requests.
    modules = {}
    pending = ["core/rfb.js"]
    while pending:
        name = pending.pop()
        if name in modules:
            continue
        if not re.fullmatch(r"(?:core|vendor)/[a-zA-Z0-9_./-]+\.js", name) or ".." in name:
            raise ValueError("invalid module path")

        def resolve(match):
            src = posixpath.normpath(posixpath.join(posixpath.dirname(name), match[2]))
            pending.append(src)
            return match[1] + "novnc/" + src + match[3]

        source = IMPORT.sub(resolve, (root / name).read_text())
        payload = base64.b64encode(source.encode()).decode("ascii")
        modules[name] = "data:text/javascript;base64," + payload
    imports = json.dumps({"imports": {"novnc/" + k: v for k, v in modules.items()}})
    return ("""<!doctype html><html lang="en"><meta charset="utf-8">
<title>Cola Music | DIC Music on fnOS</title>
<link rel="icon" href="data:,">
<style>body{margin:0;background:#10171d;color:#fff;font:16px system-ui;display:flex;
flex-direction:column;height:100dvh}header{padding:12px 20px}main{flex:1;min-height:0}</style>
<header id="status">Opening Firefox on fnOS. Keep the Windows terminal open.</header>
<main id="display"></main>
<script type="importmap">""" + imports + """</script>
<script type="module">
import RFB from 'novnc/core/rfb.js';
const status = document.querySelector('#status');
const screen = document.querySelector('#display');
const path = location.pathname;
history.replaceState(null, '', '/');
const rfb = new RFB(screen, 'ws://' + location.host + path + '/display', {wsProtocols:['binary']});
rfb.scaleViewport = true;
rfb.resizeSession = false;
rfb.addEventListener('connect', () => {
    status.textContent = 'Firefox on fnOS | Sign in only on https://dicmusic.com. The window closes automatically.';
    rfb.focus();
});
rfb.addEventListener('disconnect', () => {
    screen.replaceChildren();
    status.textContent = 'Display closed. Check the terminal for sign-in status. You can close this tab.';
});
</script></html>""").encode()


def first_response(page):
    return (b"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
            b"Connection: close\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\n"
            b"Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"
            b"Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline' data:; "
            b"style-src 'unsafe-inline'; img-src data: blob:; connect-src ws://" + HOST +
            b"; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n"
            b"Content-Length: " + str(len(page)).encode() + b"\r\n\r\n" + page)


def display_request(raw, ticket):
    """Accept one same-origin WebSocket for the current session and nothing else."""
    lines = raw.split(b"\r\n")
    if len(raw) > 8192 or lines[0] != b"GET /" + ticket + b"/display HTTP/1.1":
        return None
    headers = {}
    for line in lines[1:]:
        if not line:
            continue
        key, sep, value = line.partition(b":")
        if not sep or key.lower() in headers:
            return None
        headers[key.lower()] = value.strip()
    key = headers.get(b"sec-websocket-key", b"")
    if (headers.get(b"host") != HOST or headers.get(b"origin") != b"http://" + HOST
            or headers.get(b"upgrade", b"").lower() != b"websocket"
            or headers.get(b"sec-websocket-version") != b"13"
            or not re.fullmatch(rb"[A-Za-z0-9+/]{22}==", key)):
        return None
    return (b"GET /websockify HTTP/1.1\r\nHost: " + HOST + b"\r\nConnection: Upgrade\r\n"
            b"Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: binary\r\n"
            b"Sec-WebSocket-Key: " + key + b"\r\nOrigin: http://" + HOST + b"\r\n\r\n")


async def display():
    # SSH is running this one application in the foreground. stdin and stdout
    # carry the viewer protocol. No NAS network socket or shell is exposed.
    loop = asyncio.get_running_loop()
    client = asyncio.StreamReader(limit=8192)
    in_pipe, _ = await loop.connect_read_pipe(
        lambda: asyncio.StreamReaderProtocol(client), sys.stdin.buffer)
    out_pipe, out_proto = await loop.connect_write_pipe(
        asyncio.streams.FlowControlMixin, sys.stdout.buffer)
    output = asyncio.StreamWriter(out_pipe, out_proto, None, loop)
    server = None
    tasks = []
    try:
        ticket = secrets.token_hex(24).encode("ascii")
        response = first_response(viewer_page())
        output.write(b"COLA1 " + str(len(response)).encode() + b" " + ticket + b"\n" + response)
        await output.drain()
        raw = await asyncio.wait_for(client.readuntil(b"\r\n\r\n"), 90)
        request = display_request(raw, ticket)
        if not request:
            raise ValueError("invalid viewer request")
        frames, server = await asyncio.open_connection("127.0.0.1", 6080)
        server.write(request)
        await server.drain()

        async def copy(reader, writer):
            while chunk := await reader.read(65536):
                writer.write(chunk)
                await writer.drain()

        tasks = [asyncio.create_task(copy(client, server)), asyncio.create_task(copy(frames, output))]
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    finally:
        for task in tasks:
            task.cancel()
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
        if server:
            server.close()
        in_pipe.close()
        output.close()


async def wait_port(port):
    for _ in range(80):
        try:
            _, writer = await asyncio.open_connection("127.0.0.1", port)
            writer.close()
            return
        except OSError:
            await asyncio.sleep(.15)
    raise RuntimeError("display unavailable")


async def main(web_session=None):
    os.umask(0o077)
    with open("/console/display.lock", "a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("A login window is already in use.", file=sys.stderr)
            return 1
        env = Path("/tmp/cola-display")
        if READY.exists():
            print("Already signed in on fnOS. No window is needed.", file=sys.stderr)
            return 0
        if not env.exists():
            print("The NAS browser is starting. Please try again shortly.", file=sys.stderr)
            return 1
        if not web_session:
            os.environ.update(json.loads(env.read_text()))
        loop = asyncio.get_running_loop()
        stop = asyncio.Event()
        if not web_session:
            for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
                loop.add_signal_handler(sig, stop.set)
        children = []
        job = None
        try:
            for port, cmd in (
                (5901, ["x11vnc", "-localhost", "-listen", "127.0.0.1", "-no6", "-rfbport",
                        "5901", "-nopw", "-nosel", "-forever", "-noxdamage", "-quiet"]),
                (6080, ["websockify", "127.0.0.1:6080", "127.0.0.1:5901"])
            ):
                proc = await asyncio.create_subprocess_exec(*cmd, stdin=asyncio.subprocess.DEVNULL,
                    stdout=asyncio.subprocess.DEVNULL, stderr=asyncio.subprocess.DEVNULL)
                children.append(proc)
                await wait_port(port)
                if proc.returncode is not None:
                    raise RuntimeError("unable to start private display")
            job = asyncio.create_task(web_session() if web_session else display())
            end = loop.time() + 600
            while not stop.is_set() and loop.time() < end:
                if READY.exists():
                    print("DIC sign-in verified on fnOS. You can close this tab.", file=sys.stderr)
                    return 0
                if job.done() or any(c.returncode is not None for c in children):
                    break
                await asyncio.sleep(.5)
            print("Display closed before verification. Run the launcher again to retry.", file=sys.stderr)
            return 1
        finally:
            if job:
                job.cancel()
                await asyncio.gather(job, return_exceptions=True)
            for c in reversed(children):
                if c.returncode is None:
                    c.terminate()
                    try:
                        await asyncio.wait_for(c.wait(), 2)
                    except asyncio.TimeoutError:
                        c.kill()
                        await c.wait()


async def web_console(reader, writer):
    """Only the owner's private socket. No cookies or site credentials are received."""
    async def stream():
        frames, server = await asyncio.open_connection("127.0.0.1", 6080)
        tasks = []
        try:
            server.write(b"GET /websockify HTTP/1.1\r\nHost: 127.0.0.1:6080\r\n"
                         b"Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\n"
                         b"Sec-WebSocket-Protocol: binary\r\nSec-WebSocket-Key: " + key +
                         b"\r\nOrigin: http://127.0.0.1:6080\r\n\r\n")
            await server.drain()

            async def copy(src, dst):
                while chunk := await src.read(65536):
                    dst.write(chunk)
                    await dst.drain()

            tasks = [asyncio.create_task(copy(reader, server)), asyncio.create_task(copy(frames, writer))]
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        finally:
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            server.close()

    try:
        line = await asyncio.wait_for(reader.readline(), 4)
        if line == b"STATUS\n":
            writer.write(b"READY\n" if READY.exists() else b"LOGIN\n")
            await writer.drain()
        elif re.fullmatch(rb"SHOW [A-Za-z0-9+/]{22}==\n", line):
            key = line[5:-1]
            await main(stream)
    except (RuntimeError, ValueError, OSError, asyncio.IncompleteReadError):
        pass
    finally:
        writer.close()


async def web_listener(path=Path("/console/web.sock")):
    path.unlink(missing_ok=True)
    listener = await asyncio.start_unix_server(web_console, path=str(path), limit=4096)
    os.chmod(path, 0o600)
    return listener


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
