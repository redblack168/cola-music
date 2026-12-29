"""Synthetic account, catalog, feed and selection tests. No network access."""
import io
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Event
from unittest import TestCase
from unittest.mock import patch, Mock
from urllib.parse import parse_qs, urlsplit

import catalog
import feeds
import nexus
import options
import transfer
from test_mobile import sample
from test_providers import xml


KEY = "123|" + "a" * 40
RSS = "f" * 32
PROVIDER = "music.example.org"


def api_body(host):
    return {"id": 12, "name": "Test album", "category_info": {"id": 408, "name": "HQ Audio"},
            "small_descr": "Test artist", "size": 456, "seeders": 3,
            "sub_categories": {"codec": {"value": "FLAC"}, "processing": {"value": "96kHz"}},
            "download_url": "https://" + host + "/download.php?downhash=internalonly.123",
            "hash": "do-not-serialize"}


class ProviderConfig(TestCase):
    def test_slow_feed_does_not_delay_another_site_or_queue_twice(self):
        release = Event()
        store = feeds.FeedCache(budget=0.02)
        self.addCleanup(store.pool.shutdown)
        def slow(site,key):
            if site=="52pt":
                release.wait(timeout=2)
            return []
        with patch("feeds.fetch",side_effect=slow) as requests:
            try:
                for term in ("first","second"):
                    with self.assertRaises(catalog.FeedPending):
                        store.search("52pt",term,RSS)
                store.budget=0.5
                self.assertEqual(store.search("pthive","new",RSS),[])
            finally:
                release.set()
            self.assertEqual(store.search("52pt","third",RSS),[])
            self.assertEqual(requests.call_count,2)

    def test_feed_cooldown_is_per_account_and_expires(self):
        clock = [10]
        store = feeds.FeedCache(now=lambda:clock[0])
        self.addCleanup(store.pool.shutdown)
        with patch("feeds.fetch",side_effect=[TimeoutError("private"),[],TimeoutError(),[]]) as requests:
            for _ in range(2):
                with self.assertRaises(catalog.FeedOffline):
                    store.search("52pt","first",RSS)
            self.assertEqual(requests.call_count,1)
            self.assertEqual(store.search("52pt","second","b"*32),[])
            with self.assertRaises(catalog.FeedOffline):
                store.search("52pt","third",RSS)
            clock[0]+=61
            self.assertEqual(store.search("52pt","fourth",RSS),[])
            self.assertEqual(requests.call_count,4)

    def test_live_file_addition_rotation_and_removal(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "catalog.json"
            path.write_text(json.dumps({"lunacd.cc":KEY, "pthive.site":RSS, "mteam":"existing"}))
            owner = Path(folder) / (PROVIDER + ".txt")
            with patch.object(catalog, "Path", return_value=path), patch("dic_client.scope",return_value=""):
                base = catalog.sites()
                self.assertEqual(base, {"lunacd":KEY,"pthive":RSS,"mteam":"existing"})
                owner.write_text("\ufeff" + KEY + "\r\n")
                self.assertEqual(catalog.sites(), {**base, PROVIDER:KEY})
                owner.write_text(RSS)
                self.assertEqual(catalog.sites()[PROVIDER],RSS)
                owner.unlink()
                self.assertEqual(catalog.sites(),base)

    def test_exclude_invalid_and_nonregular_files(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            for name in ("localhost", "127.0.0.1", "x.internal", "a.lan", "a@b.com", "a.net:80",
                         "site.lan.", "my docs.cc", "a..org", "a" * 49 + ".cc"):
                (root / (name + ".txt")).write_text(RSS)
            (root/"other.net.txt").write_text(KEY+"\n"+RSS)
            (root/"one.net.txt").symlink_to(root/"localhost.txt")
            (root/"none.net.txt").write_bytes(b"\xff"*300)
            config = {}
            nexus.configure(config, {}, root)
            self.assertEqual(config,{})

    def test_untrusted_address_does_not_receive_requests(self):
        conn = nexus._PublicConnection(PROVIDER)
        with patch("http.client.HTTPSConnection.connect"):
            for ip in ("192.168.0.2", "::1", "169.254.169.254", "::ffff:127.0.0.1"):
                sock = conn.sock = Mock()
                sock.getpeername.return_value = (ip,443)
                with self.assertRaises(OSError):
                    conn.connect()
                sock.close.assert_called_once()

    def test_search_limit_title_and_private_fields(self):
        for site,host in (("lunacd","www.lunacd.cc"), (PROVIDER,PROVIDER)):
            row = api_body(host)
            resp = {"ret":0,"data":{"data":[row, {**row,"name":KEY},
                    {**row,"name":"https://private.invalid/secret"},
                    {**row,"download_url":row["download_url"].replace(host,"other.invalid")}]}}
            with patch("nexus.build_opener") as upstream:
                upstream.return_value.open.return_value = io.BytesIO(json.dumps(resp).encode())
                found = catalog.lookup(site,"测试 & audio",KEY)
                req = upstream.return_value.open.call_args.args[0]
                url = urlsplit(req.full_url)
                self.assertEqual((url.netloc,url.path),(host,"/api/v1/torrents"))
                self.assertEqual(parse_qs(url.query)["filter[title]"],["测试 & audio"])
                self.assertNotIn(KEY,req.full_url)
                self.assertEqual(req.get_header("Authorization"),"Bearer "+KEY)
                self.assertFalse(req.headers.get("Authorization"))
            self.assertEqual(len(found),1)
            picks = options.Picks()
            plan = picks.present(dict(results=found,query="test"),{site:KEY},True)
            row = plan["site_results"][site][0]
            self.assertEqual((row["quality_badge"],row["seeders"],row["size_bytes"]),("FLAC",3,456))
            for value in ("internalonly","downhash","do-not-serialize",KEY,"download_url","_enclosure"):
                self.assertNotIn(value,json.dumps(plan))
            with self.assertRaises(transfer.Invalid):
                picks.take(row["selection_id"],{site:RSS})

    def test_pthive_audio_and_origin(self):
        good = "https://pthive.site/download.php?downhash=example"
        for category in ("410","412","414"):
            self.assertEqual(len(feeds.parse_feed("pthive",xml("pthive",good,category=category),RSS)),1)
        with self.assertRaises(ValueError):
            feeds.parse_feed("pthive",xml("pthive",good,category="411"),RSS)
        for bad in ("https://evil.example.org", "http://pthive.site","https://pthive.site.example.org"):
            self.assertFalse(feeds.valid_link("pthive",feeds.Enclosure("23",bad+"/download.php?downhash=a")))

    def test_custom_rss_and_tracker_scope(self):
        content = xml("52pt","https://52pt.site/download.php?downhash=a","music FLAC").replace(
            b"52pt.site", PROVIDER.encode())
        with patch("feeds.build_opener") as upstream:
            upstream.return_value.open.return_value = io.BytesIO(content)
            matches = feeds.FeedCache().search(PROVIDER,"music",RSS)
        self.assertEqual(len(matches),1)
        self.assertEqual(matches[0]["site_id"],PROVIDER)
        buf=sample(announce=("https://tracker."+PROVIDER+"/announce").encode())
        self.assertEqual(transfer.parse(buf,provider=PROVIDER)["name"],"fixture.wav")
        for host in (None,"other.example.org"):
            with self.assertRaises(transfer.Invalid):
                transfer.parse(buf,provider=host)
