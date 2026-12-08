import os
import re
import shutil
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

RELEASES = Path(os.environ.get("RELEASES_DIR", "/releases"))
APK_ROUTE = re.compile(r"/launcher/apk/([a-f0-9]{64}\.apk)\Z")


class ReleasesHandler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(20)

    def do_GET(self):
        self.serve_release(send_body=True)

    def do_HEAD(self):
        self.serve_release(send_body=False)

    def serve_release(self, send_body):
        if self.path == "/launcher/latest.json":
            path = RELEASES / "latest.json"
            content_type = "application/json"
            cache = "no-store"
        elif match := APK_ROUTE.fullmatch(self.path):
            path = RELEASES / "apk" / match[1]
            content_type = "application/vnd.android.package-archive"
            cache = "public, max-age=31536000, immutable"
        else:
            self.send_error(404)
            return
        try:
            content = path.open("rb")
        except FileNotFoundError:
            if self.path == "/launcher/latest.json":
                self.send_response(204)
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
            else:
                self.send_error(404)
            return
        with content:
            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(os.fstat(content.fileno()).st_size))
            self.send_header("Cache-Control", cache)
            self.end_headers()
            if send_body:
                shutil.copyfileobj(content, self.wfile)


if __name__ == "__main__":
    port = int(os.environ.get("PORT", "8080"))
    ThreadingHTTPServer(("0.0.0.0", port), ReleasesHandler).serve_forever()
