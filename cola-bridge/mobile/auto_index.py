"""Optional fnOS fallback for verified jobs left waiting when Android is closed.

Run as the library owner on the host. No network API or user credentials.
Only Navidrome's own CLI writes to its library.
"""
import argparse
import fcntl
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
import time
from contextlib import closing


def readonly(path):
    return sqlite3.connect(path.resolve().as_uri()+"?mode=ro", uri=True, timeout=2)


def targets(record, library, folder, destination):
    """Do not accept paths from an unchecked job, symlink escapes or partial files."""
    root = Path(library)
    base = root / folder
    if (not re.fullmatch(r"[A-Za-z0-9_-]+",folder)
            or not base.samefile(destination) or not destination.is_dir()):
        raise ValueError("Unexpected library")
    base_real = destination.resolve(strict=True)
    files = json.loads(record)
    if not 1 <= len(files) <= 1024:
        raise ValueError("Invalid count")
    selected = set()
    for name, size in files:
        if (not isinstance(name,str) or type(size) is not int or size <= 0
                or re.search(r"[\\:\x00-\x1f]",name)
                or any(not p or p.startswith(".") for p in name.split("/"))):
            raise ValueError("Invalid path")
        file = base / name
        if (file.resolve(strict=True) != base_real / name
                or not file.is_file() or file.stat().st_size != size):
            raise ValueError("File changed")
        # Target the top-level album. A single file belongs to the configured root.
        first = name.split("/",1)[0]
        selected.add(folder+"/"+first if "/" in name else folder)
    if len(selected)!=1:
        raise ValueError("Unexpected album layout")
    return selected


def waiting(ledger):
    with closing(readonly(ledger)) as db:
        return dict(db.execute("SELECT id,audio FROM jobs WHERE state='indexing' ORDER BY created LIMIT 24"))


def scan(cfg, albums):
    if not albums:
        return
    with tempfile.TemporaryDirectory(prefix="cola-index-") as tmp:
        cmd=[str(cfg.binary),"scan","--configfile",str(cfg.data/"navidrome.toml")]
        for album in sorted(albums):
            cmd.extend(["--target","1:"+album])
        # Never force a scan across a whole library or a shared music root.
        if cfg.folder not in albums:
            cmd.append("--full")
        subprocess.run(cmd, cwd=cfg.data, stdin=subprocess.DEVNULL,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                       timeout=120, check=True, env=dict(os.environ,TMPDIR=tmp))


def run(cfg, pause=time.sleep):
    pending = waiting(cfg.ledger)
    if not pending:
        return
    # Leave time for the normal watcher or a phone-requested scan to finish.
    pause(18)
    current = waiting(cfg.ledger)
    if not current:
        return
    history = cfg.ledger.with_name("scan-attempts.json")
    past = json.loads(history.read_text()) if history.exists() else {}
    now = int(time.time())
    todo = set()
    with closing(readonly(cfg.data/"navidrome.db")) as db:
        root = db.execute("SELECT path FROM library WHERE id=1").fetchone()
        if not root or root[0] != str(cfg.library):
            raise ValueError("Unregistered music root")
        for job, record in pending.items():
            if current.get(job) != record or not re.fullmatch("[a-f0-9]{32}",job):
                continue
            attempts,last = past.get(job,[0,0])
            if attempts>=3 or now-last<300:
                continue
            try:
                albums=targets(record, cfg.library, cfg.folder, cfg.destination)
            except (OSError, ValueError, TypeError):
                continue
            if all(db.execute("SELECT 1 FROM media_file WHERE library_id=1 AND path=? AND size=? "
                              "AND missing=0 LIMIT 1",(cfg.folder+"/"+name,size)).fetchone()
                   for name,size in json.loads(record)):
                continue
            todo.update(albums)
            past[job]=[attempts+1,now]
    if todo:
        with tempfile.NamedTemporaryFile("w",dir=history.parent,delete=False) as tmp:
            json.dump({k:v for k,v in past.items() if k in current},tmp)
        os.replace(tmp.name,history)
        scan(cfg,todo)


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    for option in ("binary","data","ledger","library","destination"):
        parser.add_argument("--"+option,required=True,type=Path)
    parser.add_argument("--folder",required=True)
    cfg=parser.parse_args()
    os.umask(0o077)
    with cfg.ledger.with_name("auto-index.lock").open("a") as lock:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise SystemExit(0)
        run(cfg)
