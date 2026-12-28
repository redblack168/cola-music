"""Temporary private NAS display, invoked via authenticated SSH, with no published ports."""
import asyncio
import fcntl
import json
import os
from pathlib import Path
import signal
import sys

SOCK = Path("/console/window.sock")
HOST = b"127.0.0.1:48765"


async def pump(reader,writer):
    while data := await reader.read(65536):
        writer.write(data)
        await writer.drain()


async def forward(reader,writer):
    dest=None
    tasks=[]
    try:
        raw=await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"),8)
        lines=raw.split(b"\r\n")
        if not lines[0].startswith(b"GET /"):
            return
        headers={}
        for line in lines[1:]:
            if not line:
                continue
            key,sep,value=line.partition(b":")
            if not sep or key.lower() in headers:
                return
            headers[key.lower()]=value.strip()
        if headers.get(b"host")!=HOST:
            return
        if headers.get(b"sec-fetch-site",b"none") not in (b"same-origin",b"none"):
            return
        if b"upgrade" in headers or b"origin" in headers:
            if headers.get(b"origin")!=b"http://"+HOST:
                return
        src,dest=await asyncio.open_connection("127.0.0.1",6080)
        dest.write(raw)
        await dest.drain()
        reply=await asyncio.wait_for(src.readuntil(b"\r\n\r\n"),8)
        writer.write(reply[:-2]+b"X-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\nCache-Control: no-store\r\n\r\n")
        await writer.drain()
        tasks=[asyncio.create_task(pump(reader,dest)),asyncio.create_task(pump(src,writer))]
        await asyncio.wait(tasks,return_when=asyncio.FIRST_COMPLETED)
    except (OSError,ValueError,asyncio.IncompleteReadError,asyncio.LimitOverrunError):
        pass
    finally:
        for task in tasks:
            task.cancel()
        if tasks:
            await asyncio.gather(*tasks,return_exceptions=True)
        if dest:
            dest.close()
        writer.close()


async def wait_port(port):
    for _ in range(80):
        try:
            _, writer=await asyncio.open_connection("127.0.0.1",port)
            writer.close()
            return
        except OSError:
            await asyncio.sleep(.15)
    raise RuntimeError("display unavailable")


async def main():
    os.umask(0o077)
    lock=open("/console/display.lock","a")
    try:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError:
        print("A login window is already in use.")
        return
    display=Path("/tmp/cola-display")
    ready=Path("/ipc/ready")
    if ready.exists():
        print("Already signed in on fnOS. No window is needed.")
        return
    if not display.exists():
        print("The NAS browser is starting. Please try again shortly.")
        return
    os.environ.update(json.loads(display.read_text()))
    loop=asyncio.get_running_loop()
    stop=asyncio.Event()
    for sig in (signal.SIGTERM,signal.SIGINT,signal.SIGHUP):
        loop.add_signal_handler(sig,stop.set)
    children=[]
    try:
        for port,cmd in (
            (5901,["x11vnc","-localhost","-listen","127.0.0.1","-no6","-rfbport","5901",
                   "-nopw","-nosel","-forever","-noxdamage","-quiet"]),
            (6080,["websockify","--web=/usr/share/novnc","127.0.0.1:6080","127.0.0.1:5901"])
        ):
            proc=await asyncio.create_subprocess_exec(*cmd,stdin=asyncio.subprocess.DEVNULL,
                 stdout=asyncio.subprocess.DEVNULL,stderr=asyncio.subprocess.DEVNULL)
            children.append(proc)
            await wait_port(port)
            if proc.returncode is not None:
                raise RuntimeError("unable to start private display")
        SOCK.unlink(missing_ok=True)
        async with await asyncio.start_unix_server(forward,path=str(SOCK)):
            os.chmod(SOCK,0o600)
            print("Cola DIC sign-in ready. This private window closes after sign-in or 10 minutes.")
            end=loop.time()+600
            while not stop.is_set() and loop.time()<end:
                if ready.exists():
                    print("DIC sign-in verified on fnOS. You can close the browser tab.")
                    break
                if any(c.returncode is not None for c in children):
                    break
                await asyncio.sleep(1)
    finally:
        SOCK.unlink(missing_ok=True)
        for c in reversed(children):
            if c.returncode is None:
                c.terminate()
                try:
                    await asyncio.wait_for(c.wait(),2)
                except asyncio.TimeoutError:
                    c.kill()
                    await c.wait()
        lock.close()


if __name__=="__main__":
    asyncio.run(main())
