"""Offline regressions for feed filtering, authentication boundaries and stage errors."""
import io
import json
import unittest
from unittest.mock import patch, Mock
from urllib.error import HTTPError
from urllib.parse import urlsplit, parse_qs
from pathlib import Path
import tempfile

import catalog
import dic_browser
import dic_client
import feeds
from options import Picks, ProviderFailure, approved_metainfo, candidates
from transfer import Qbit, Invalid
from test_mobile import sample


def xml(site, path, title="Fixture FLAC",category="408"):
    host=feeds.HOSTS[site]
    return (f'<rss><channel><item><title>{title}</title>'
            f'<category domain="https://{host}/torrents.php?cat={category}">Music</category>'
            f'<link>https://{host}/details.php?id=23</link>'
            f'<enclosure url="{path}" length="5" /></item></channel></rss>').encode()


class Feeds(unittest.TestCase):
    def test_both_sites_filter_and_keep_enclosures_private(self):
        for site,url in [
            ("1ptba","https://1ptba.com/download.php?downhash=private"),
            ("52pt","https://52pt.site/download.php?id=23&amp;passkey=private")
        ]:
            records=feeds.parse_feed(site,xml(site,url),"private")
            store=feeds.FeedCache()
            with patch("feeds.fetch",return_value=records) as fetch:
                self.assertEqual(store.search(site,"wrong title","private"),[])
                matches=store.search(site,"fixture flac","private")
                self.assertEqual(fetch.call_count,1)
                store.search(site,"fixture","new")
                self.assertEqual(fetch.call_count,2)
            picks=Picks()
            keys={site:"private"}
            show=picks.present(dict(query="fixture",results=matches),keys,True)
            self.assertNotIn("private",json.dumps(show))
            self.assertNotIn("download.php",json.dumps(show))
            self.assertNotIn("_enclosure",json.dumps(show))
            item=show["results"][0]
            self.assertEqual(item["site_name"],catalog.names[site])
            chosen,ref=picks.take(item["selection_id"],keys)
            with patch("options.build_opener") as api:
                api.return_value.open.return_value=io.BytesIO(sample())
                self.assertEqual(approved_metainfo(chosen,ref,"private"),sample())
                req=api.return_value.open.call_args.args[0]
                self.assertEqual(req.full_url,url.replace("&amp;","&"))
                self.assertEqual(req.headers,{"User-agent":catalog.USER_AGENT})

    def test_bad_feeds_never_give_a_selectable_url(self):
        good="https://52pt.site/download.php?id=23&amp;passkey=hidden"
        for url in ["https://untrusted.invalid/download.php?id=23&amp;passkey=hidden",
                    "http://52pt.site/download.php?id=23&amp;passkey=hidden",
                    good.replace("23","24"),good.replace("download","login"),
                    good.replace("52pt.site","52pt.site@example.org")]:
            with self.assertRaises(ValueError):
                feeds.parse_feed("52pt",xml("52pt",url),"hidden")
        for raw in [xml("52pt",good,"hidden"),xml("52pt",good,category="406"),
                    b"<!DOCTYPE rss>"+xml("52pt",good)]:
            with self.assertRaises(ValueError):
                feeds.parse_feed("52pt",raw,"hidden")
        with self.assertRaises(Invalid):
            approved_metainfo("52pt",feeds.Enclosure("23","https://bad.invalid"),"fixture")

    def test_mteam_has_one_form_value(self):
        with patch("options.build_opener") as api:
            api.return_value.open.side_effect=[
                io.BytesIO(b'{"code":"0","data":"https://api.m-team.cc/api/rss/dlv2?sign=private"}'),
                io.BytesIO(sample())]
            approved_metainfo("mteam","123","example")
            first,second=[item.args[0] for item in api.return_value.open.call_args_list]
            self.assertFalse(urlsplit(first.full_url).query)
            self.assertEqual(parse_qs(first.data.decode()),{"id":["123"]})
            self.assertNotIn("example",str(second.headers))

    def test_error_is_specific_and_redacted(self):
        with patch("options.build_opener") as api:
            api.return_value.open.side_effect=HTTPError("https://example.test/?passkey=private",
                                                        403,"private",{},io.BytesIO(b"private"))
            with self.assertRaises(ProviderFailure) as err:
                approved_metainfo("mteam","123","private")
            self.assertIn("403",str(err.exception))
            self.assertIn("M-Team",str(err.exception))
            self.assertNotIn("private",str(err.exception))

    def test_mteam_302_chain_rebuilds_get_without_credentials(self):
        with patch("options.build_opener") as client:
            first="https://api.m-team.cc/api/rss/dlv2?sign=private"
            client.return_value.open.side_effect=[
                io.BytesIO(json.dumps({"code":0,"data":first}).encode()),
                HTTPError(first,302,"",{"Location":"/files/fixture"},io.BytesIO()),
                HTTPError(first,307,"",{"Location":"https://dl.m-team.io/example"},io.BytesIO()),
                io.BytesIO(sample())]
            self.assertEqual(approved_metainfo("mteam","123","dummy"),sample())
            calls=client.return_value.open.call_args_list
            self.assertEqual(len(calls),4)
            for call in calls[1:]:
                req=call.args[0]
                self.assertEqual(req.get_method(),"GET")
                self.assertEqual(req.headers,{"User-agent":catalog.USER_AGENT})
            self.assertEqual(calls[2].args[0].full_url,"https://api.m-team.cc/files/fixture")

    def test_mteam_signed_file_host_only_as_final_redirect(self):
        from options import _mteam_link
        first="https://api.m-team.cc/api/rss/dlv2?sign=fixture"
        target="https://fr1.halomt.com/?app_id=1&sign=fixture"
        self.assertFalse(_mteam_link(target))
        self.assertFalse(_mteam_link(target,redirected_from="https://api.m-team.cc/other"))
        self.assertFalse(_mteam_link("https://fr1.halomt.com/",redirected_from=first))
        self.assertFalse(_mteam_link("https://fr1.halomt.com.invalid/?sign=foo",redirected_from=first))
        with patch("options.build_opener") as client:
            client.return_value.open.side_effect=[
                io.BytesIO(json.dumps({"code":0,"data":first}).encode()),
                HTTPError(first,302,"",{"Location":target},io.BytesIO()),io.BytesIO(sample())]
            self.assertEqual(approved_metainfo("mteam","123","dummy"),sample())
            last=client.return_value.open.call_args.args[0]
            self.assertEqual(last.full_url,target)
            self.assertEqual(last.headers,{"User-agent":catalog.USER_AGENT})

    def test_redirects_never_escape_provider_or_apply_to_authorization(self):
        first="https://api.m-team.cc/api/rss/dlv2?sign=private"
        for dest in ("http://api.m-team.cc/insecure","https://m-team.cc.invalid/","//localhost/",
                     "https://user@api.m-team.cc/insecure",first,"/login.php"):
            with patch("options.build_opener") as client:
                client.return_value.open.side_effect=[
                    io.BytesIO(json.dumps({"code":0,"data":first}).encode()),
                    HTTPError(first,302,"",{"Location":dest},io.BytesIO())]
                with self.assertRaises(ProviderFailure):
                    approved_metainfo("mteam","123","dummy")
                self.assertEqual(client.return_value.open.call_count,2)
        with patch("options.build_opener") as client:
            client.return_value.open.side_effect=HTTPError(first,302,"",{"Location":"/new"},io.BytesIO())
            with self.assertRaises(ProviderFailure):
                approved_metainfo("mteam","123","dummy")
            self.assertEqual(client.return_value.open.call_count,1)

    def test_qbit_reauthenticates_once_for_reads_only(self):
        client=Qbit(8080,"none")
        client.auth=Mock()
        client.raw=Mock(side_effect=[HTTPError("local",403,"expired",{},io.BytesIO()),b"[]"])
        self.assertEqual(client.get("torrents/info"),[])
        self.assertEqual(client.auth.call_count,2)
        self.assertEqual(client.raw.call_count,2)
        client.raw=Mock(side_effect=HTTPError("local",403,"expired",{},io.BytesIO()))
        with self.assertRaises(HTTPError):
            client.add(b"inert","/library","/incomplete")
        client.raw.assert_called_once()

    def test_browser_scoped_catalog_and_status(self):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)/"catalog.json"
            path.write_text(json.dumps({"mteam":"fixture","dic":"tracker-only","1ptba":"first","52pt":"last"}))
            with patch.object(catalog,"Path",return_value=path), patch.object(dic_client,"scope",return_value="") as scope:
                active=catalog.sites()
                self.assertNotIn("dic",active)
                rows=catalog.searches.statuses(active)
                self.assertEqual({x["id"] for x in rows},{"1ptba","52pt","dic","mteam","lunacd","pthive"})
                self.assertFalse(next(x["enabled"] for x in rows if x["id"]=="dic"))
                scope.return_value="new-session"
                self.assertEqual(catalog.sites()["dic"],"new-session")

    def test_dic_returns_only_whitelisted_metadata(self):
        result=dic_browser.groups([{"groupName":"Test FLAC","passkey":"private","torrents":[
            {"torrentId":"44","format":"FLAC","authkey":"private","cookie":"private"}]}])
        self.assertNotIn("private",json.dumps(result))
        with patch("dic_client.request",return_value=result) as api:
            rows=catalog.lookup("dic","fixture","session")
            self.assertEqual(rows[0]["_release"],"44")
            api.assert_called_once_with("browse","session",term="fixture")
        with patch("dic_client.request",return_value=sample()) as api:
            self.assertEqual(approved_metainfo("dic","44","session"),sample())
            api.assert_called_once_with("select","session",id="44")
