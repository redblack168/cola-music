from pathlib import Path
import sqlite3
import tempfile
from unittest import TestCase
from unittest.mock import Mock, patch
from options import candidates, Picks, approved_metainfo
from transfer import parse, Invalid, Queue, allowed_url


def encode(o):
    if isinstance(o, int):
        return b"i%d" % o+b"e"
    if isinstance(o, dict):
        return b"d"+b"".join(encode(k)+encode(v) for k,v in sorted(o.items()))+b"e"
    if isinstance(o, list):
        return b"l"+b"".join(map(encode,o))+b"e"
    return b"%d:" % len(o)+o


def sample(name=b"fixture.wav", private=1, **extra):
    info={b"name":name,b"private":private,b"piece length":16384,b"pieces":b"a"*20,b"length":5}
    return encode({b"announce":b"https://tracker.dicmusic.com/announce",b"info":info,
                   **{k.encode():v for k,v in extra.items()}})


class Contract(TestCase):
    def test_per_job_storage_overrides(self):
        from transfer import Qbit
        client = Qbit(8080, "fixture")
        client.auth = Mock()
        client.raw = Mock(return_value=b"Ok.")
        client.add(sample(), "/library/Music", "/existing/incoming")
        action, data, mime = client.raw.call_args.args
        self.assertEqual(action, "torrents/add")
        self.assertIn("multipart/form-data", mime)
        for name, value in [(b"savepath", b"/library/Music"), (b"autoTMM", b"false"),
                            (b"downloadPath", b"/existing/incoming"), (b"useDownloadPath", b"true")]:
            self.assertIn(b'name="' + name + b'"\r\n\r\n' + value + b'\r\n', data)

    def test_completed_file_verification(self):
        import library
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "album").mkdir()
            (root / "album" / "test.flac").write_bytes(b"test")
            (root / "link").symlink_to(root / "album")
            (root / "alias.flac").symlink_to(root / "album" / "test.flac")
            library.verify("album/test.flac", 4, folder)
            for path, size in [("album/test.flac", 3), ("link/test.flac", 4),
                               ("../test.flac", 4), ("alias.flac", 4), ("/test.flac", 4)]:
                with self.assertRaises((ValueError, OSError)):
                    library.verify(path, size, folder)

    def test_block_conflicting_album_and_existing_data(self):
        q = Mock()
        q.get.return_value = []
        jobs = Queue(q, "/library/Music", "music", "/db", ":memory:", 8192, "/test/incoming")
        self.addCleanup(jobs.db.close)
        with patch("transfer.os.statvfs", return_value=Mock(f_bavail=2**36,f_frsize=1)):
            with patch("transfer.os.path.lexists", return_value=True):
                with self.assertRaises(Invalid):
                    jobs.submit(sample())
            q.add.assert_not_called()
            jobs.submit(sample())
            with self.assertRaises(Invalid):
                jobs.submit(sample(b"FIXTURE.wav"))
            q.add.assert_called_once()

    def test_ranking_does_not_send_real_ids(self):
        rows=[{"id":i+100,"name":"Fixture "+title,"status":{"seeders":5}} for i,title in
              enumerate(("MP3","FLAC","WAV","24bit FLAC","AAC"))]
        found=candidates("mteam",rows)
        self.assertEqual(len(found),5)
        store=Picks()
        credentials={"mteam":"example"}
        result=store.present(dict(query="Fixture",results=found),credentials,True)["results"]
        self.assertEqual([x["quality_badge"] for x in result],["24-bit FLAC","FLAC","WAV","AAC","MP3"])
        self.assertNotIn("_release",str(result))
        token=result[0]["selection_id"]
        self.assertEqual(store.take(token,credentials),("mteam","103"))
        with self.assertRaises(Invalid):
            store.take(token,credentials)

    def test_dic_album_not_treated_as_individual_release(self):
        hit=candidates("dic",[{"groupName":"Fixture","groupId":100,"torrents":[{"torrentId":25,"format":"FLAC"}]}])[0]
        self.assertEqual(hit["_release"],"25")
        self.assertEqual(candidates("dic",[{"groupName":"Fixture","groupId":100}])[0]["_release"],"")

    def test_reject_ambiguous_input(self):
        for data in (sample(b"../bad.wav"),sample(b"a.exe"),sample(private=0),sample()+b"d",
                     sample(**{"url-list":b"http://untrusted.invalid"}), sample(b".hidden.mp3")):
            with self.assertRaises(Invalid):
                parse(data)

    def test_no_arbitrary_links(self):
        for url in ("https://m-team.cc@example.invalid/","http://m-team.cc/","https://m-team.cc.bad.invalid",
                    "https://127.0.0.1/", "https://example.invalid/"):
            self.assertFalse(allowed_url(url))

    def test_api_key_not_forwarded(self):
        import io
        with patch("options.build_opener") as opener:
            api=opener.return_value
            api.open.side_effect=[io.BytesIO(b'{"code":"0","data":"https://api.m-team.cc/mock"}'),io.BytesIO(sample())]
            content=approved_metainfo("mteam","123","dummy")
            self.assertEqual(parse(content)["name"],"fixture.wav")
            self.assertNotIn("dummy",str(api.open.call_args_list[1].args[0].headers))

    @patch("transfer.library.verify")
    def test_queue_recovery_and_index(self, verifier):
        with tempfile.TemporaryDirectory() as d:
            db=Path(d)/"fixture.db"
            with sqlite3.connect(db) as conn:
                conn.execute("create table media_file(id,title,artist,path,size,missing,library_id)")
            q=Mock()
            q.get.return_value=[]
            queue=Queue(q,"/test/Library B/Music","from_b",db,":memory:",1024,"/test/incoming")
            self.addCleanup(queue.db.close)
            with patch("transfer.os.statvfs",return_value=Mock(f_bavail=2**36,f_frsize=1)):
                a=queue.submit(sample())
                self.assertTrue(queue.wake.is_set())
                self.assertEqual(queue.poll_delay(),2)
                self.assertEqual(a,queue.submit(sample()))
            q.add.assert_called_once_with(sample(),"/test/Library B/Music","/test/incoming")
            self.assertNotIn("hash",a)
            q.get.return_value=[dict(hash=parse(sample())["hash"], save_path="/test/Library B/Music",
                                     progress=1.0,state="stalledUP")]
            queue.refresh()
            self.assertEqual(queue.list()[0]["state"],"indexing")
            self.assertEqual(queue.poll_delay(),2)
            self.assertIn("0/1",queue.list()[0]["detail"])
            with sqlite3.connect(db) as conn:
                conn.execute("insert into media_file values('id','Fixture','Test','from_b/fixture.wav',5,0,1)")
            queue.refresh()
            self.assertEqual(queue.list()[0]["tracks"][0]["id"],"id")
            self.assertEqual(queue.list()[0]["state"],"ready")
            self.assertEqual(queue.poll_delay(),30)
            verifier.assert_called_once_with("fixture.wav",5)
