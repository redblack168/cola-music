"""Exercise the Android wire format without network, credentials, or a running queue."""
import hashlib
import io
import ipaddress
import json
import threading
from http.client import HTTPResponse
from unittest import TestCase
from unittest.mock import Mock, patch

import catalog
from options import Picks, candidates
from test_mobile import sample


class Socket:
    def __init__(self, request):
        self.request = request
        self.output = bytearray()

    def makefile(self, *args):
        return io.BytesIO(self.request)

    def settimeout(self, *_):
        pass

    def sendall(self, data):
        self.output.extend(data)


class PhoneProtocol(TestCase):
    def setUp(self):
        self.queue = Mock()
        self.queue.submit.return_value = dict(id="fixture", state="queued", name="fixture.wav",
                                              progress=0, detail="", tracks=[])
        self.queue.list.return_value = [self.queue.submit.return_value]
        self.lookup = Mock()
        self.lookup.statuses.return_value = []
        self.lookup.search.return_value = dict(
            query="fixture", results=candidates("mteam", [{"name": "fixture FLAC", "id": 27}]),
            site_errors={"DIC Music": "sign-in required"})
        setup = patch.multiple(catalog, create=True, queue=self.queue, picks=Picks(),
                               sites=lambda: {"mteam": "test"}, searches=self.lookup,
                               lan=ipaddress.ip_network("127.0.0.0/8"),
                               writing=threading.BoundedSemaphore(1),
                               expected=hashlib.sha256(b"fixture").hexdigest())
        setup.start()
        self.addCleanup(setup.stop)

    def call(self, path, data=None, confirm=True, key="fixture", mime="application/json", origin=False):
        method = "GET" if data is None else "POST"
        lines = [f"{method} /api/v1/{path} HTTP/1.1", "Host: fixture", "Connection: Keep-Alive",
                 f"X-Bridge-Key: {key}",
                 f"Content-Type: {mime}", f"Content-Length: {len(data or b'')}"]
        if confirm:
            lines.append("X-Cola-Confirm: 1")
        if origin:
            lines.append("Origin: https://example.invalid")
        wire = Socket(("\r\n".join(lines) + "\r\n\r\n").encode() + (data or b""))
        catalog.Catalog(wire, ("127.0.0.1", 6789), None)
        response = HTTPResponse(Socket(bytes(wire.output)))
        response.begin()
        # OkHttp requires explicit retirement even on HTTP/1.0. Exercise
        # successful reads, confirmed writes and error responses alike.
        self.assertEqual(response.getheader("Connection"), "close")
        payload = response.read()
        self.assertEqual(int(response.getheader("Content-Length")), len(payload))
        return response.status, json.loads(payload)

    def test_bulk_confirmation_after_search_and_job_refresh(self):
        with patch("options.approved_metainfo", return_value=sample()):
            tokens = [self.call("search?q=fixture")[1]["results"][0]["selection_id"]
                      for _ in range(3)]
            for token in tokens:
                self.assertEqual(self.call("cola/jobs")[0], 200)
                data = json.dumps({"selection_id": token}).encode()
                self.assertEqual(self.call("cola/select", data)[0], 202)
            self.assertEqual(self.queue.submit.call_count, 3)

    def test_capabilities_selection_and_duplicate(self):
        status, caps = self.call("status")
        self.assertEqual(status, 200)
        self.assertTrue(caps["manual_import"] and caps["selected_download"])
        status, result = self.call("search?q=fixture")
        self.assertEqual(status, 200)
        self.assertIn("DIC Music", result["site_errors"])
        selection = result["results"][0]["selection_id"]
        self.assertNotIn("_release", str(result))
        body = json.dumps({"selection_id": selection}).encode()
        with patch("options.approved_metainfo", return_value=sample()) as resolve:
            code, accepted = self.call("cola/select", body, mime="application/json; charset=utf-8")
            self.assertEqual(code, 202)
            self.assertEqual(self.call("cola/jobs"), (200, [accepted]))
            self.assertEqual(self.call("cola/select", body)[0], 400)
            resolve.assert_called_once_with("mteam", "27", "test")
            self.queue.submit.assert_called_once_with(sample())

    def test_reject_invalid_auth_confirmation_origin_and_type(self):
        self.assertEqual(self.call("status", key="other")[0], 401)
        self.assertEqual(self.call("cola/select", b"{}", confirm=False)[0], 403)
        self.assertEqual(self.call("cola/select", b"{}", origin=True)[0], 403)
        self.assertEqual(self.call("cola/import", sample())[0], 415)
        self.assertEqual(self.call("cola/select", b"a"*513)[0], 413)
        self.queue.submit.assert_not_called()

    def test_five_providers_bulk_submit_and_index_offline(self):
        import feeds
        import transfer
        from test_providers import xml

        cfg = {"1ptba": "private1", "52pt": "private2", "dic": "session",
               "lunacd": "1|"+"a"*40, "pthive": "private3"}
        client = Mock()
        client.get.return_value = []
        jobs = transfer.Queue(client, "/test/Library B/Music", "from_b", "/test/library.sock",
                              ":memory:", 1024, "/test/incoming")
        self.addCleanup(jobs.db.close)
        search = catalog.CatalogSearch(catalog.lookup)
        self.addCleanup(search.pool.shutdown)

        def feed(site, key):
            url = "https://" + feeds.HOSTS[site] + "/download.php?id=23&amp;passkey=" + key
            return feeds.parse_feed(site, xml(site, url, "Fixture " + site + " FLAC",
                                               "410" if site=="pthive" else "408"), key)

        def metadata(req, **kwargs):
            hosts = {**feeds.HOSTS, "lunacd":"www.lunacd.cc"}
            site = next(site for site, host in hosts.items() if host in req.full_url)
            self.assertIsNone(req.get_header("Authorization"))
            return io.BytesIO(sample((site + ".flac").encode(),
                                     announce=("https://" + hosts[site] + "/announce").encode()))

        def dic(action, generation, **params):
            self.assertEqual(generation, cfg["dic"])
            if action == "browse":
                return [{"groupName": "Fixture", "torrents": [{"torrentId": 23, "format": "FLAC"}]}]
            self.assertEqual((action, params), ("select", {"id": "23"}))
            return sample(b"dic.flac")

        with (patch.multiple(catalog, sites=lambda: cfg, searches=search, queue=jobs),
              patch("feeds.cache", feeds.FeedCache()), patch("feeds.fetch", side_effect=feed),
              patch("nexus.build_opener") as api,
              patch("dic_client.request", side_effect=dic),
              patch("options.build_opener") as opener,
              patch("transfer.os.statvfs", return_value=Mock(f_bavail=2**36, f_frsize=1)),
              patch("transfer.os.path.lexists", return_value=False),
              patch("transfer.library.verify"),
              patch("transfer.library.indexed", side_effect=lambda files: [{"id": files[0][0]}])):
            api.return_value.open.return_value = io.BytesIO(json.dumps({"ret":0,"data":{"data":[{
                "id":23,"category":408,"name":"Fixture","small_descr":"FLAC",
                "download_url":"https://www.lunacd.cc/download.php?downhash=fixture.123456"
            }]}}).encode())
            opener.return_value.open.side_effect = metadata
            code, result = self.call("search?q=Fixture")
            self.assertEqual(code, 200)
            self.assertEqual(result["site_errors"], {})
            choices = [row for page in result["site_results"].values() for row in page]
            self.assertEqual({row["site_id"] for row in choices}, set(cfg))
            self.assertNotIn("downhash", str(result))
            self.assertNotIn("passkey", str(result))
            self.assertNotIn("session", str(result))
            opener.return_value.open.assert_not_called()
            client.add.assert_not_called()
            for row in choices:
                payload = json.dumps({"selection_id": row["selection_id"]}).encode()
                self.assertEqual(self.call("cola/select", payload, confirm=False)[0], 403)
                code, job = self.call("cola/select", payload)
                self.assertEqual((code, job["name"]), (202, row["site_id"]+".flac"))
            self.assertEqual(client.add.call_count, len(cfg))
            client.get.return_value = [
                dict(hash=transfer.parse(call.args[0])["hash"], save_path=jobs.root,
                     progress=1, state="stalledUP") for call in client.add.call_args_list]
            jobs.refresh()
            code, ready = self.call("cola/jobs")
            self.assertEqual(code, 200)
            self.assertEqual({j["tracks"][0]["id"] for j in ready if j["state"] == "ready"},
                             {site+".flac" for site in cfg})

    def test_import_and_unavailable_source(self):
        self.assertEqual(self.call("cola/import", sample(), mime="application/x-bittorrent")[0], 202)
        with patch.object(catalog, "queue", None):
            self.assertFalse(self.call("status")[1]["selected_download"])
            self.assertEqual(self.call("cola/select", b"{}")[0], 405)

    def test_source_tabs_keep_same_id_and_limit_each_site(self):
        keys={site:"test" for site in catalog.names}
        rows=[]
        for site in keys:
            for rid in range(1,14):
                row=candidates("mteam",[dict(name=f"Test {rid}",id=rid)])[0]
                row.update(site_id=site,site_name=catalog.names[site],seeders=5 if site=="mteam" else 1)
                rows.append(row)
        picks=Picks()
        payload=picks.present(dict(query="Test",results=rows+rows),keys,True)
        self.assertEqual(len(payload["results"]),3)
        self.assertEqual(payload["results"],payload["site_results"]["mteam"][:3])
        self.assertEqual({k:len(v) for k,v in payload["site_results"].items()},{s:10 for s in keys})
        self.assertEqual(len(picks.items),10*len(keys))
        self.assertNotIn("_release",json.dumps(payload))
        self.assertNotIn("_enclosure",json.dumps(payload))
        empty=picks.present(dict(query="Test",results=[]),keys,True)
        self.assertEqual(empty["site_results"],{s:[] for s in keys})

    def test_coupon_requires_boolean_confirmed_eligible_dic_selection(self):
        rows=candidates("dic",[dict(groupName="Fixture",torrents=[
            dict(torrentId="23",eligible=True),dict(torrentId="24",free=True,eligible=True)])])
        self.lookup.search.return_value=dict(query="fixture",results=rows,site_errors={})
        with (patch.object(catalog,"sites",return_value={"dic":"session"}),
              patch("dic_client.request",return_value=sample()) as api):
            results=self.call("search?q=fixture")[1]["site_results"]["dic"]
            self.assertEqual([r["will_use_coupon"] for r in results],[True,False])
            def body(index,value):
                return json.dumps(dict(selection_id=results[index]["selection_id"],use_coupon=value)).encode()
            self.assertEqual(self.call("cola/select",body(0,True),confirm=False)[0],403)
            self.assertEqual(self.call("cola/select",body(0,"true"))[0],400)
            self.assertEqual(self.call("cola/select",body(1,True))[0],400)
            api.assert_not_called()
            self.assertEqual(self.call("cola/select",body(0,True))[0],202)
            self.assertEqual(self.call("cola/select",body(0,True))[0],400)
            api.assert_called_once_with("select","session",id="23",use_coupon=True)
