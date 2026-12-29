"""Local client for the single-account DIC Music browser on the NAS."""
import json
from pathlib import Path
import socket

from catalog import SiteLoginRequired

DIRECTORY=Path("/dic")


class CouponUnavailable(Exception):
    pass


def balance():
    try:
        value = (DIRECTORY / "balance").read_text().strip()
        if value.isascii() and value.isdigit() and len(value) <= 9:
            return int(value)
    except OSError:
        pass
    return None


def scope():
    try:
        if (DIRECTORY/"catalog.sock").is_socket():
            return (DIRECTORY/"ready").read_text().strip()
    except OSError:
        pass
    return ""


def request(action, generation, **values):
    limit = 4*1024*1024
    with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as sock:
        sock.settimeout(4 if action=="browse" else 16)
        sock.connect(str(DIRECTORY/"catalog.sock"))
        sock.sendall(json.dumps(dict(op=action,scope=generation,**values)).encode()+b"\n")
        with sock.makefile("rb") as stream:
            status=stream.readline(32)
            if status==b"LOGIN\n":
                raise SiteLoginRequired()
            if status==b"COUPON\n":
                raise CouponUnavailable()
            if status!=b"OK\n":
                raise ValueError("DIC request unavailable")
            data=stream.read(limit+1)
            if not data or len(data)>limit:
                raise ValueError("DIC response size")
            return json.loads(data) if action=="browse" else data
