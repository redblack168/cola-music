"""fnOS gateway checks. No real account, browser or file access."""
import unittest
from unittest.mock import patch

from fnos_viewer import gateway


class GatewayTests(unittest.TestCase):
    def setUp(self):
        cfg = patch.multiple(gateway, UID="1234", ORIGIN="https://nas.example:5667")
        cfg.start()
        self.addCleanup(cfg.stop)
        self.addCleanup(gateway.TICKETS.clear)

    def test_owner_admin_only_and_discard_nas_credentials(self):
        path, headers = gateway.route(
            b"GET /app/coladic/status HTTP/1.1\r\nCookie: private\r\n"
            b"Authorization: private\r\nX-Trim-Userid: 1234\r\nX-Trim-Isadmin: true\r\n\r\n")
        self.assertEqual(path, "/status")
        self.assertNotIn("private", str(headers))
        self.assertTrue(gateway.authorized(headers))
        self.assertFalse(gateway.authorized({}))
        self.assertFalse(gateway.authorized({**headers, "x-trim-userid":"5678"}))
        self.assertFalse(gateway.authorized({**headers, "x-trim-isadmin":"false"}))

    def test_reject_duplicate_identity_or_wrong_route(self):
        for bad in [b"GET /app/coladic HTTP/1.1\r\nX-Trim-Userid: 5678\r\nx-trim-userid: 1234",
                    b"GET /app/coladic-fake HTTP/1.1", b"POST /app/coladic HTTP/1.1"]:
            with self.assertRaises(ValueError):
                gateway.route(bad + b"\r\n\r\n")
        for path in ("/core/../../config.js", "/vendor/%2e%2e/private.js", "/gateway.py"):
            self.assertIsNone(gateway.asset(path))

    def test_reject_foreign_origin_expiry_replay(self):
        headers = dict(origin=gateway.ORIGIN, upgrade="websocket")
        headers.update({"sec-websocket-key":"dGhlIHNhbXBsZSBub25jZQ==", "sec-websocket-version":"13",
                        "sec-websocket-protocol":"binary, cola." + gateway.issue()})
        self.assertIsNone(gateway.websocket_key(dict(headers,origin="https://not-nas.example")))
        self.assertEqual(gateway.websocket_key(headers), headers["sec-websocket-key"])
        self.assertIsNone(gateway.websocket_key(headers))
        with patch("fnos_viewer.gateway.time.monotonic", return_value=1):
            headers["sec-websocket-protocol"] = "binary, cola." + gateway.issue()
        with patch("fnos_viewer.gateway.time.monotonic", return_value=101):
            self.assertIsNone(gateway.websocket_key(headers))
