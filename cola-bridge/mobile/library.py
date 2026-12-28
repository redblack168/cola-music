"""Verify completed audio and look it up using the read-only library index."""
import json
import os
from pathlib import Path
import socket
import sqlite3
import stat
from contextlib import ExitStack

SOCKET = "/lookup/library.sock"


def verify(relative, size, music="/music"):
    """Check each path segment without following symlinks or opening devices."""
    parts = relative.split("/")
    if not parts or any(p.startswith(".") or "\\" in p or not p for p in parts):
        raise ValueError("invalid path")
    with ExitStack() as stack:
        parent = None
        for part in [music, *parts[:-1]]:
            parent = os.open(part, os.O_RDONLY | os.O_NOFOLLOW | os.O_DIRECTORY, dir_fd=parent)
            stack.callback(os.close, parent)
        entry = os.stat(parts[-1], dir_fd=parent, follow_symlinks=False)
        if not stat.S_ISREG(entry.st_mode) or entry.st_size != size:
            raise ValueError("unexpected file")


def query_index(db_path, alias, files):
    uri = Path(db_path).resolve().as_uri() + "?mode=ro"
    db = sqlite3.connect(uri, uri=True, timeout=2)
    try:
        db.execute("PRAGMA query_only=on")
        tracks = []
        for path, size in files:
            found = db.execute("""SELECT id,title,artist FROM media_file
                WHERE library_id=1 AND path=? AND size=? AND missing=0 LIMIT 2""",
                               (alias+"/"+path,size)).fetchall()
            if len(found)==1:
                sid,title,artist = found[0]
                tracks.append(dict(id=sid,title=title or Path(path).stem,artist=artist or ""))
        return tracks
    finally:
        db.close()


def indexed(files):
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as conn:
        conn.settimeout(8)
        conn.connect(SOCKET)
        conn.sendall(json.dumps(files).encode()+b"\n")
        with conn.makefile("rb") as response:
            return json.loads(response.readline(4194304))


def serve():
    alias = os.environ["LIBRARY_ALIAS"]
    db = "/index/navidrome.db"
    query_index(db,alias,[])
    Path(SOCKET).unlink(missing_ok=True)
    with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as server:
        server.bind(SOCKET)
        os.chmod(SOCKET,0o660)
        server.listen(4)
        while True:
            conn,_ = server.accept()
            with conn:
                try:
                    conn.settimeout(5)
                    with conn.makefile("rb") as f:
                        files=json.loads(f.readline(2000000))
                    if len(files)>1024:
                        continue
                    conn.sendall(json.dumps(query_index(db,alias,files)).encode()+b"\n")
                except (ValueError, TypeError, sqlite3.Error, OSError):
                    continue


if __name__ == "__main__":
    serve()
