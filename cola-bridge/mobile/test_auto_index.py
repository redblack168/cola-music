import json
from pathlib import Path
from types import SimpleNamespace
import sqlite3
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

import auto_index


class ScanFallback(TestCase):
    def setUp(self):
        directory=TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root=Path(directory.name)
        self.cfg=SimpleNamespace(data=self.root,ledger=self.root/"jobs.sqlite",folder="libraryB",
                                 library=self.root/"library",destination=self.root/"storage",
                                 binary=self.root/"navidrome")
        self.cfg.library.mkdir()
        self.cfg.destination.mkdir()
        (self.cfg.library/self.cfg.folder).symlink_to(self.cfg.destination)
        (self.cfg.destination/"Album").mkdir()
        self.file=self.cfg.destination/"Album"/"test.flac"
        self.file.write_bytes(b"fixture")
        self.record=json.dumps([["Album/test.flac",7]])
        self.ledger=sqlite3.connect(self.cfg.ledger)
        self.addCleanup(self.ledger.close)
        self.ledger.execute("CREATE TABLE jobs(id TEXT,audio TEXT,state TEXT,created INTEGER)")
        self.db=sqlite3.connect(self.root/"navidrome.db")
        self.addCleanup(self.db.close)
        self.db.execute("CREATE TABLE library(id INTEGER,path TEXT)")
        self.db.execute("CREATE TABLE media_file(library_id INTEGER,path TEXT,size INTEGER,missing INTEGER)")
        self.db.execute("INSERT INTO library VALUES (1,?)",(str(self.cfg.library),))
        self.db.commit()

    def pending(self):
        self.ledger.execute("INSERT INTO jobs VALUES(?,?,'indexing',100)",("a"*32,self.record))
        self.ledger.commit()

    @patch("auto_index.subprocess.run")
    def test_targeted_only_and_rate_limited(self,cli):
        auto_index.run(self.cfg,lambda _:self.fail("idle"))
        self.pending()
        auto_index.run(self.cfg,lambda _:None)
        auto_index.run(self.cfg,lambda _:None)
        cli.assert_called_once()
        args=cli.call_args.args[0]
        self.assertEqual(args[args.index("--target")+1],"1:libraryB/Album")
        self.assertIn("--full",args)
        self.assertIn("TMPDIR",cli.call_args.kwargs["env"])

    @patch("auto_index.scan")
    def test_phone_scan_finishes_during_grace_period(self,cli):
        self.pending()
        def finish(_):
            self.db.execute("INSERT INTO media_file VALUES (1,'libraryB/Album/test.flac',7,0)")
            self.db.commit()
        auto_index.run(self.cfg,finish)
        cli.assert_not_called()

    @patch("auto_index.scan")
    def test_skip_changed_file_and_link(self,cli):
        self.pending()
        self.file.write_bytes(b"short")
        auto_index.run(self.cfg,lambda _:None)
        self.file.rename(self.root/"moved")
        self.file.symlink_to(self.root/"moved")
        auto_index.run(self.cfg,lambda _:None)
        cli.assert_not_called()

    @patch("auto_index.subprocess.run")
    def test_root_never_forces_full_scan(self,cli):
        auto_index.scan(self.cfg,{"libraryB"})
        self.assertNotIn("--full",cli.call_args.args[0])
