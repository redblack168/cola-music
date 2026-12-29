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

    def test_catalog_domains_reload_and_ignore_old_text(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "catalog.json"
            original={"lunacd.cc":KEY, "pthive.site":RSS, "mteam":"existing"}
            path.write_text(json.dumps(original))
            (path.parent / (PROVIDER+".txt")).write_text(RSS)
            with patch.object(catalog,"Path",return_value=path),patch("dic_client.scope",return_value=""):
                base=catalog.sites()
                self.assertEqual(base,{"lunacd":KEY,"pthive":RSS,"mteam":"existing"})
                for key in (KEY,RSS):
                    path.write_text(json.dumps({**original,PROVIDER:key,"UHDDolby.com":RSS,
                                                "v6.nexushd.org":RSS}),encoding="utf-8-sig")
                    cfg=catalog.sites()
                    self.assertEqual(cfg,{**base,PROVIDER:key,"uhd":RSS,"nhd":RSS})
                    self.assertEqual(catalog.labels(cfg)["nhd"],"NHD")
                    self.assertEqual(catalog.labels(cfg)["uhd"],"UHD")
                path.write_text(json.dumps(original))
                self.assertEqual(catalog.sites(),base)
                self.assertNotIn("uhd",catalog.labels(base))

    def test_invalid_domains_and_short_distinct_labels(self):
        config={}
        bad=["localhost","127.0.0.1","x.internal","a.lan","a@b.com","a.net:80",
             "site.lan.","my docs.cc","a..org","a"*49+".cc"]
        nexus.configure(config,{**{name:RSS for name in bad},"other.net":KEY+chr(10)+RSS})
        self.assertEqual(config,{})
        nexus.configure(config,{site:RSS for site in ("www.longsite.org","longsite.cc","dic.net","uhddolby.com")})
        display=catalog.labels(config)
        self.assertTrue(all(len(v)<=6 and "." not in v for v in display.values()))
        self.assertEqual(len(display),len(set(display.values())))
        self.assertEqual(display["dic"],"DIC")

    def test_nhd_uses_v6_and_audio_category(self):
        import socket
        site="nhd"
        ref=feeds.Enclosure("23","https://v6.nexushd.org/download.php?downhash=fixture")
        content=xml("52pt",ref.url,"Test FLAC",category="108").replace(b"52pt.site",b"v6.nexushd.org")
        with patch("feeds.build_opener") as upstream:
            upstream.return_value.open.return_value=io.BytesIO(content)
            self.assertEqual(len(feeds.fetch(site,RSS)),1)
            self.assertIsInstance(upstream.call_args.args[-1],nexus._V6Origin)
            req=upstream.return_value.open.call_args.args[0]
            self.assertEqual(urlsplit(req.full_url).hostname,"v6.nexushd.org")
            self.assertEqual(parse_qs(urlsplit(req.full_url).query)["cat108"],["1"])
        with self.assertRaises(ValueError):
            feeds.parse_feed(site,content.replace(b"cat=108",b"cat=101"),RSS)
        with patch("options.build_opener") as op:
            op.return_value.open.return_value=io.BytesIO(sample())
            options.approved_metainfo(site,ref,RSS)
            self.assertIsInstance(op.call_args.args[-1],nexus._V6Origin)
        for alt in ("www.nexushd.org","nexushd.org","v6.nexushd.org.other.net"):
            self.assertFalse(feeds.valid_link(site,feeds.Enclosure("23",ref.url.replace("v6.nexushd.org",alt))))
        with patch("socket.getaddrinfo",return_value=[]) as resolve,patch("socket.socket") as sock:
            with self.assertRaises(OSError):
                nexus._connect6((nexus.NHD_HOST,443),1)
            resolve.assert_called_once_with(nexus.NHD_HOST,443,socket.AF_INET6,socket.SOCK_STREAM)
            sock.assert_not_called()

    def test_uhd_generated_link_uses_full_credential_and_never_follows_it(self):
        opaque="abcd1234x1700000000x99999x30x"+"a"*32
        link="http://www.uhddolby.com/torrentrss.php?myrss=1&linktype=dl&uid=99999&passkey="+opaque
        with patch("nexus.build_opener") as client:
            client.return_value.open.return_value=io.BytesIO(b'{"status":0,"data":[]}')
            self.assertEqual(catalog.lookup("uhd","test",link),[])
            client.return_value.open.assert_called_once()
            request=client.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url,"https://www.uhddolby.com/api/v1/torrent/search")
            self.assertEqual(request.get_header("X-api-key"),opaque)
            self.assertNotIn(opaque,request.data.decode())
            self.assertNotIn("uid",request.data.decode())

    def test_uhd_key_url_and_metadata_isolation(self):
        link="https://www.uhddolby.com/torrentrss.php?passkey="+RSS+"&linktype=dl"
        self.assertEqual(nexus.uhd_key(link),RSS)
        self.assertEqual(nexus.uhd_key(link.replace("https:","http:")),RSS)
        for bad in (link.replace("www.","www.invalid."),link.replace("https:","ftp:"),
                    link+"&passkey=other",link.replace("torrentrss","other")):
            with self.assertRaises(catalog.SiteLoginRequired):
                nexus.uhd_key(bad)
        row=dict(id=123,category=408,name="Test FLAC",seeders=5,downhash="synthetic-opaque-123",size=222)
        data={"status":0,"data":{"data":[row,{**row,"name":"Film 1080p FLAC"},{**row,"category":401}]}}
        with patch("nexus.build_opener") as api:
            api.return_value.open.return_value=io.BytesIO(json.dumps(data).encode())
            matches=catalog.lookup("uhd","Test",link)
            req=api.return_value.open.call_args.args[0]
            self.assertEqual(json.loads(req.data)["categories"],[408])
            self.assertEqual(req.full_url,"https://www.uhddolby.com/api/v1/torrent/search")
            self.assertEqual(req.get_header("X-api-key"),RSS)
            self.assertNotIn(RSS,req.full_url)
            self.assertEqual(len(matches),1)
        picks=options.Picks()
        payload=picks.present(dict(query="Test",results=matches),{"uhd":link},True)
        for field in (RSS,row["downhash"],"download.php","torrentrss"):
            self.assertNotIn(field,json.dumps(payload))
        self.assertEqual(payload["results"][0]["site_name"],"UHD")
        choice=picks.take(payload["results"][0]["selection_id"],{"uhd":link})
        with patch("options.build_opener") as api:
            api.return_value.open.return_value=io.BytesIO(sample())
            options.approved_metainfo(*choice,link)
            req=api.return_value.open.call_args.args[0]
            self.assertEqual(req.get_header("X-api-key"),RSS)
            self.assertEqual(urlsplit(req.full_url).hostname,"www.uhddolby.com")

    def test_expired_uhd_does_not_hide_tab_or_reject_changed_key(self):
        clock=[100]
        engine=catalog.CatalogSearch(catalog.lookup,now=lambda:clock[0])
        self.addCleanup(engine.pool.shutdown)
        with patch("nexus.build_opener") as op:
            op.return_value.open.side_effect=[io.BytesIO(b'{"status":30001}'),
                                                io.BytesIO(b'{"status":0,"data":[]}')]
            for key in (RSS,RSS,"a"*32):
                answer=engine.search("test",["uhd"],{"uhd":key})
                clock[0]+=5
                if key==RSS:
                    self.assertIn("已过期",answer["site_errors"]["UHD"])
                else:
                    self.assertEqual(answer["site_errors"],{})
            self.assertEqual(op.return_value.open.call_count,2)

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
