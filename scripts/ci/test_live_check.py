# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

"""Tests for live-check.sh against a made-up local site. Run: python3 -I -m unittest discover -s scripts/ci -p 'test_*.py'"""

import functools
import http.server
import os
import pathlib
import shutil
import subprocess
import tempfile
import threading
import unittest

SCRIPT = pathlib.Path(__file__).with_name("live-check.sh")
HOME = '<html><div class="grid" id="services-grid"><div class="price">₩45,000~</div></div>{extra}</html>'


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


@unittest.skipUnless(shutil.which("bash") and shutil.which("curl"), "needs bash and curl")
class LiveCheck(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, True)
        handler = functools.partial(Quiet, directory=str(self.root))
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.site(pages=12)

    def write(self, path, text):
        f = self.root / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(text, encoding="utf-8")

    def site(self, pages, home_extra="", health='{"ok":true,"version":"9.9.9"}'):
        self.write("health", health)
        self.write("index.html", HOME.format(extra=home_extra))
        self.write("app/index.html", "app")
        self.write("en/index.html", "en")
        self.write("robots.txt", f"User-agent: *\nAllow: /\nSitemap: {self.base}/sitemap.xml\n")
        locs = "".join(f"<url><loc>{self.base}/c/svc{i}</loc></url>" for i in range(pages))
        self.write("sitemap.xml", f"<urlset><url><loc>{self.base}/</loc></url>{locs}</urlset>")
        self.write("c/svc0", "page")

    def run_check(self):
        env = {k: v for k, v in os.environ.items() if k != "GITHUB_ACTIONS"}
        r = subprocess.run([shutil.which("bash"), SCRIPT.as_posix(), self.base], capture_output=True, text=True, encoding="utf-8", env=env, timeout=60)
        return r.returncode, r.stdout

    def test_a_healthy_site_passes(self):
        code, out = self.run_check()
        self.assertEqual(code, 0, out)
        self.assertIn("version 9.9.9", out)
        self.assertIn("/c/svc0 answers", out)
        self.assertIn("skip TLS check", out)

    def test_a_forbidden_promise_on_the_home_page_fails(self):
        self.site(pages=12, home_extra="<p>결제 후 추가 금액이 발생하지 않습니다</p>")
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn("forbidden text", out)

    def test_a_short_sitemap_fails(self):
        self.site(pages=8)
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn("lists 9 pages (needs 10)", out)

    def test_health_without_a_version_fails(self):
        self.site(pages=12, health='{"ok":true}')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn("/health has no", out)

    def test_a_missing_page_fails(self):
        (self.root / "c" / "svc0").unlink()
        shutil.rmtree(self.root / "en")
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn("/en/ answered 404", out)
        self.assertIn("/c/svc0 answered 404", out)


if __name__ == "__main__":
    unittest.main()
