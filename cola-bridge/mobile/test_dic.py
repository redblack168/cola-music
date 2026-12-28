"""No upstream DIC requests or real credentials are needed for these tests."""
import asyncio
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import AsyncMock, patch

import dic_browser
from test_mobile import sample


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
        self.response(200,b'{"status":"success","response":{"results":[{"groupName":"fixture",'
                          b'"session":"private","torrents":[{"torrentId":"23","passkey":"private"}]}]}}')
        results=await self.browser.execute(dict(op="browse",scope=scope,term="fixture"))
        self.assertNotIn(b"private",results)
        self.assertEqual(json.loads(results)[0]["torrents"][0]["torrentId"],"23")
        self.response(200,sample())
        for rid in ("23&extra=1","24","https://example.org"):
            with self.assertRaises(ValueError):
                await self.browser.execute(dict(op="select",id=rid,scope=scope))
        self.assertEqual(await self.browser.execute(dict(op="select",id="23",scope=scope)),sample())
        args=self.ctx.request.get.call_args
        self.assertEqual(args.args,("https://dicmusic.com/torrents.php",))
        self.assertEqual(args.kwargs["params"],dict(action="download",id="23"))
        self.assertEqual(args.kwargs["max_redirects"],0)
        with self.assertRaises(ValueError):
            await self.browser.execute(dict(op="select",id="23",scope=scope))
        self.browser.signed_out()
        self.assertFalse(self.mark.exists())
        self.response(200,b'{"status":"success"}')
        await self.browser.verify()
        self.assertNotEqual(self.mark.read_text(),scope)
        with self.assertRaises(dic_browser.LoginRequired):
            await self.browser.execute(dict(op="browse",scope=scope,term="old"))
