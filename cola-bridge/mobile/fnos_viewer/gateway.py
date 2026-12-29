"""fnOS authenticated gateway to an isolated, short-lived DIC sign-in display."""
import asyncio
from collections import OrderedDict
import json
import os
from pathlib import Path
import re
import secrets
import socket
import struct
import time
from urllib.parse import urlsplit

ENTRY = "/app/coladic"
SOCKET = Path("/target/app.sock")
DISPLAY = Path("/console/web.sock")
NOVNC = Path("/usr/share/novnc")
UID = os.environ.get("COLA_OWNER", "")
ORIGIN = os.environ.get("COLA_HTTPS", "")
TICKETS = OrderedDict()


def issue():
    ticket = secrets.token_hex(24)
    TICKETS[ticket] = time.monotonic() + 90
    while len(TICKETS) > 16:
        TICKETS.popitem(last=False)
    return ticket


def authorized(headers):
    return (UID.isdecimal() and int(UID) > 0 and headers.get("x-trim-userid") == UID
            and headers.get("x-trim-isadmin", "").lower() == "true")


def websocket_key(headers):
    key = headers.get("sec-websocket-key", "")
    if (not ORIGIN.startswith("https://") or headers.get("origin") != ORIGIN
            or headers.get("upgrade", "").lower() != "websocket"
            or headers.get("sec-websocket-version") != "13"
            or not re.fullmatch(r"[a-zA-Z0-9+/]{22}==", key)):
        return None
    protocols = [p.strip() for p in headers.get("sec-websocket-protocol", "").split(",")]
    if len(protocols) != 2 or protocols[0] != "binary" or not protocols[1].startswith("cola."):
        return None
    if TICKETS.pop(protocols[1][5:], 0) <= time.monotonic():
        return None
    return key


def route(raw):
    lines = raw.decode("latin1").split("\r\n")
    method, target, version = lines[0].split(" ")
    if method != "GET" or version not in ("HTTP/1.0", "HTTP/1.1") or not target.startswith("/"):
        raise ValueError
    path = target.partition("?")[0]
    if path != ENTRY and not path.startswith(ENTRY + "/"):
        raise ValueError
    headers = {}
    for line in lines[1:]:
        if not line:
            continue
        name, sep, value = line.partition(":")
        name = name.lower()
        if not sep or not re.fullmatch("[a-z0-9-]+", name):
            raise ValueError
        if name in ("cookie", "authorization", "referer"):
            continue
        if name in headers:
            raise ValueError
        headers[name] = value.strip()
    if "transfer-encoding" in headers or headers.get("content-length", "0") != "0":
        raise ValueError
    return path[len(ENTRY):], headers


def asset(path):
    if path in ("", "/", "/viewer.js", "/style.css"):
        name = path[1:] or "index.html"
        source = Path(__file__).parent / name
        mime = {"index.html": "text/html", "viewer.js": "text/javascript", "style.css": "text/css"}[name]
        return mime, source.read_bytes()
    if re.fullmatch(r"/(core|vendor)/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+[.]js", path):
        source = (NOVNC / path[1:]).resolve()
        if source.is_relative_to(NOVNC) and source.is_file():
            return "text/javascript", source.read_bytes()
    return None


async def respond(writer, code, body=b"", mime="text/plain"):
    csp = ("default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
           "img-src 'self' data: blob:; connect-src 'self' " + ORIGIN.replace("https:", "wss:") +
           "; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
    headers = (f"HTTP/1.1 {code}\r\nContent-Type: {mime}; charset=utf-8\r\n"
               f"Content-Length: {len(body)}\r\nConnection: close\r\nCache-Control: no-store\r\n"
               f"Content-Security-Policy: {csp}\r\nX-Content-Type-Options: nosniff\r\n"
               "Referrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n\r\n")
    writer.write(headers.encode() + body)
    await writer.drain()


async def status():
    reader, writer = await asyncio.open_unix_connection(str(DISPLAY))
    try:
        writer.write(b"STATUS\n")
        await writer.drain()
        state = await reader.readline()
        if state not in (b"LOGIN\n", b"READY\n"):
            raise OSError
        return state == b"READY\n"
    finally:
        writer.close()


async def show(reader, writer, key):
    incoming, dest = await asyncio.open_unix_connection(str(DISPLAY))
    tasks = []
    try:
        dest.write(b"SHOW " + key.encode("ascii") + b"\n")
        await dest.drain()
        start = await asyncio.wait_for(incoming.readuntil(b"\r\n\r\n"), 20)
        if not start.startswith(b"HTTP/1.1 101 "):
            raise OSError
        writer.write(start)
        await writer.drain()

        async def copy(src, out):
            while chunk := await src.read(65536):
                out.write(chunk)
                await out.drain()

        tasks = [asyncio.create_task(copy(reader, dest)), asyncio.create_task(copy(incoming, writer))]
        await asyncio.wait(tasks, timeout=603, return_when=asyncio.FIRST_COMPLETED)
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        dest.close()


async def handle(reader, writer):
    try:
        # Only the local fnOS web gateway runs as host UID 0. Never trust
        # client-supplied identities on a public TCP interface.
        sock = writer.get_extra_info("socket")
        _, uid, _ = struct.unpack("3i", sock.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
        if uid != 0:
            return
        path, headers = route(await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), 6))
        if not authorized(headers):
            return await respond(writer, "403 Forbidden", "请使用机主的飞牛管理员账号。".encode())
        if path == "/display":
            key = websocket_key(headers)
            if not key:
                return await respond(writer, "403 Forbidden")
            return await show(reader, writer, key)
        if path == "/status":
            if headers.get("x-cola-viewer") != "1":
                return await respond(writer, "403 Forbidden")
            ready = await asyncio.wait_for(status(), 3)
            data = dict(ready=ready, ticket="" if ready else issue(), origin=ORIGIN)
            return await respond(writer, "200 OK", json.dumps(data).encode(), "application/json")
        resource = asset(path)
        if resource:
            return await respond(writer, "200 OK", resource[1], resource[0])
        return await respond(writer, "404 Not Found")
    except (ValueError, asyncio.LimitOverrunError):
        await respond(writer, "400 Bad Request")
    except (OSError, asyncio.IncompleteReadError):
        if not writer.is_closing():
            try:
                await respond(writer, "503 Service Unavailable")
            except OSError:
                pass
    finally:
        writer.close()


async def main():
    url = urlsplit(ORIGIN)
    if url.scheme != "https" or not url.hostname or not re.fullmatch(r"https://[a-zA-Z0-9.:-]+", ORIGIN):
        raise ValueError("Missing local fnOS HTTPS origin")
    os.umask(0o077)
    if SOCKET.is_socket():
        SOCKET.unlink()
    server = await asyncio.start_unix_server(handle, path=str(SOCKET), start_serving=False, limit=24576)
    os.chmod(SOCKET, 0o600)
    # Drop the bind-time privileges before processing a single request.
    os.setgroups([])
    os.setgid(1001)
    os.setuid(int(UID))
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
