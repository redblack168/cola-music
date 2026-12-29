"""No upstream DIC requests or real credentials are needed for these tests."""
import asyncio
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import AsyncMock, patch

import dic_browser
from test_mobile import sample


def page(balance=12, offer=True):
    url="torrents.php?action=download&amp;id=23&amp;authkey=private&amp;torrent_pass=hidden"
    fl=f'<a href="{url}&amp;usetoken=1" title="使用令牌免费">FL</a>' if offer else ""
    return (f'<li id="fl_tokens"><a>令牌</a>: <span><a>{balance}</a></span></li>'
            f'<a href="{url}">DL</a>{fl}').encode()


class BrowserTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.mark = Path(temp.name)/"ready"
        patcher = patch.object(dic_browser,"MARK",self.mark)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.ctx = AsyncMock()
        self.browser = dic_browser.Browser(self.ctx)

    def response(self,status,data):
        result=AsyncMock()
        result.status=status
        result.headers={}
        result.body.return_value=data
        self.ctx.request.get.return_value=result
        return result

    async def test_no_login_no_queries_and_no_marker(self):
        result=self.response(302,b"")
        await self.browser.verify()
        result.dispose.assert_awaited_once()
        self.assertFalse(self.mark.exists())
        with self.assertRaises(dic_browser.LoginRequired):
            await self.browser.execute({"op":"browse","term":"fixture"})
        self.ctx.request.get.assert_awaited_once()

    async def test_session_bound_release_and_logout(self):
        self.response(200,b'{"status":"success","response":{"username":"private"}}')
        await self.browser.verify()
        scope=self.mark.read_text()
        self.assertNotIn("private",scope)
        self.response(200,b'{"status":"success","response":{"results":[{"groupName":"fixture","groupId":9,'
                          b'"session":"private","torrents":[{"torrentId":"23","passkey":"private"}]}]}}')
        results=await self.browser.execute(dict(op="browse",scope=scope,term="fixture"))
        self.assertNotIn(b"private",results)
        self.assertEqual(json.loads(results)[0]["torrents"][0]["torrentId"],"23")
        offers=self.response(200,page())
        metainfo=self.response(200,sample())
        self.ctx.request.get.side_effect=[offers,metainfo]
        for rid in ("23&extra=1","24","https://example.org"):
            with self.assertRaises(ValueError):
                await self.browser.execute(dict(op="select",id=rid,scope=scope))
        self.assertEqual(await self.browser.execute(dict(op="select",id="23",scope=scope)),sample())
        args=self.ctx.request.get.call_args
        self.assertEqual(args.args,("https://dicmusic.com/torrents.php",))
        self.assertEqual(args.kwargs["params"],dict(action="download",id="23",authkey="private",torrent_pass="hidden"))
        self.assertEqual(args.kwargs["max_redirects"],0)
        with self.assertRaises(ValueError):
            await self.browser.execute(dict(op="select",id="23",scope=scope))
        self.ctx.request.get.side_effect=None
        self.browser.signed_out()
        self.assertFalse(self.mark.exists())
        self.response(200,b'{"status":"success"}')
        await self.browser.verify()
        self.assertNotEqual(self.mark.read_text(),scope)
        with self.assertRaises(dic_browser.LoginRequired):
            await self.browser.execute(dict(op="browse",scope=scope,term="old"))

    def test_free_flags_override_site_offer(self):
        for flag in ("isFreeleech","isNeutralLeech","isPersonalFreeleech","freeTorrent"):
            rows=dic_browser.groups([dict(groupName="mock",torrents=[
                {"torrentId":23, "canUseToken":True, flag:True},
                {"torrentId":24, "canUseToken":True, flag:False},
                {"torrentId":25, "canUseToken":"false"}])])
            members=rows[0]["torrents"]
            self.assertEqual([(m["free"],m["eligible"]) for m in members],
                             [(True,False),(False,True),(False,False)])

    def test_reject_untrusted_and_ambiguous_links(self):
        clean=page().decode()
        for source in [clean.replace('href="torrents','href="https://other.invalid/torrents'),
                       clean.replace("id=23","id=99"),clean.replace("usetoken=1","usetoken=0"),
                       clean.replace("usetoken=1","usetoken=1&amp;id=23"),
                       clean.replace("usetoken=1","usetoken=1&amp;extra=true"),
                       clean.replace('action=download','action=delete')]:
            parsed=dic_browser.Offers("23")
            parsed.feed(source)
            self.assertNotIn(True,parsed.links)
        parsed=dic_browser.Offers("23")
        parsed.feed(page("2,315").decode())
        self.assertEqual(parsed.balance,2315)
        self.assertEqual(set(parsed.links),{True,False})

    def test_split_balance(self):
        for label, expected in (("26+21",47),("2,000 + 1",2001),("0+0",0),
                                ("2+",None),("1/2",None),("1+2+3",None),("-1",None)):
            parsed=dic_browser.Offers()
            parsed.feed(page(label).decode())
            self.assertEqual(parsed.balance,expected)

    async def test_confirmed_eligible_coupon_has_no_normal_fallback(self):
        self.mark.write_text("session")
        self.browser.issued["23"]=(float("inf"),"9",True)
        select=dict(op="select",id="23",scope="session",use_coupon=True)
        with patch.object(self.browser,"request",new_callable=AsyncMock) as get:
            get.side_effect=[page(),sample()]
            self.assertEqual(await self.browser.execute(select),sample())
            self.assertEqual(get.await_args_list[0].args[1],{"id":"9"})
            self.assertEqual(get.await_args_list[1].args[1]["usetoken"],"1")
            self.assertEqual(get.await_count,2)
            self.browser.issued["23"]=(float("inf"),"9",True)
            with self.assertRaises(dic_browser.CouponUnavailable):
                await self.browser.execute(select)
            self.assertEqual(get.await_count,2)

    async def test_missing_offer_or_zero_balance_stops_before_download(self):
        self.mark.write_text("session")
        for eligible, html, expected in ((False,page(),0),(True,page(0),1),(True,page(offer=False),1),
                                          (True,b"<html>login</html>",1)):
            self.browser.issued["23"]=(float("inf"),"9",eligible)
            with patch.object(self.browser,"request",new_callable=AsyncMock,return_value=html) as get:
                with self.assertRaises(dic_browser.CouponUnavailable):
                    await self.browser.execute(dict(op="select",id="23",scope="session",use_coupon=True))
                self.assertEqual(get.await_count,expected)

    async def test_no_retry_or_downgrade_on_ambiguous_response(self):
        self.mark.write_text("session")
        self.browser.issued["23"]=(float("inf"),"9",True)
        with patch.object(self.browser,"request",new_callable=AsyncMock) as get:
            get.side_effect=[page(),TimeoutError()]
            with self.assertRaises(TimeoutError):
                await self.browser.execute(dict(op="select",id="23",scope="session",use_coupon=True))
            self.assertEqual(get.await_count,2)
            self.assertEqual(get.await_args_list[-1].args[1]["usetoken"],"1")
