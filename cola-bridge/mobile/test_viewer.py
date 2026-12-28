"""Offline tests for the single-use DIC sign-in display."""
import base64
import json
from pathlib import Path
import tempfile
import unittest

from dic_console import first_response, display_request, viewer_page


class ViewerTests(unittest.TestCase):
    def test_single_page_resolves_dependencies_and_uses_local_display(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "core").mkdir()
            (root / "vendor").mkdir()
            (root / "core/rfb.js").write_text("import Thing from '../vendor/test.js';")
            (root / "vendor/test.js").write_text("export default 'ok';")
            page = viewer_page(root)
        imports = json.loads(page.split(b'type="importmap">')[1].split(b"</script>")[0])["imports"]
        self.assertEqual(set(imports), {"novnc/core/rfb.js", "novnc/vendor/test.js"})
        entry = base64.b64decode(imports["novnc/core/rfb.js"].split(",")[1])
        self.assertIn(b"'novnc/vendor/test.js'", entry)
        headers, body = first_response(page).split(b"\r\n\r\n", 1)
        self.assertIn(b"Content-Length: %d" % len(body), headers)
        self.assertIn(b"X-Frame-Options: DENY", headers)
        self.assertIn(b"connect-src ws://127.0.0.1:48765;", headers)
        self.assertIn(b"Cache-Control: no-store", headers)

    def test_only_session_websocket_and_no_arbitrary_headers(self):
        ticket = b"a" * 48
        req = (b"GET /" + ticket + b"/display HTTP/1.1\r\nHost: 127.0.0.1:48765\r\n"
               b"Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n"
               b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
               b"Origin: http://127.0.0.1:48765\r\nCookie: private\r\n\r\n")
        actual = display_request(req, ticket)
        self.assertTrue(actual.startswith(b"GET /websockify HTTP/1.1\r\n"))
        self.assertNotIn(b"private", actual)
        self.assertNotIn(ticket, actual)
        for bad in (req.replace(ticket,b"old"), req.replace(b"GET ", b"POST "),
                    req.replace(b"Host: 127.", b"Host: 123."),
                    req.replace(b"http://127.", b"http://10."),
                    req.replace(b"Cookie:", b"Origin:"),
                    req.replace(b"/display",b"/other"),
                    req.replace(b"Upgrade:",b"Other:"),
                    req.replace(b"private",b"x"*8192)):
            self.assertIsNone(display_request(bad, ticket))
