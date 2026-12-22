"""Stands in for GitHub's release API in test-update.ps1. Usage: fake_github.py <folder> <port>"""
import http.server
import json
import os
import shutil
import sys

folder, port = sys.argv[1], int(sys.argv[2])
base = f"http://127.0.0.1:{port}"
ASSETS = ["nectar-windows.msi", "nectar-windows.json", "nectar-windows.json.sig"]


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        name = os.path.basename(self.path)
        if self.path == "/repos/errordlien/nectar/releases/tags/nightly":
            body = json.dumps({
                "html_url": base,
                "assets": [{"name": a, "url": f"{base}/asset/{a}"} for a in ASSETS],
            }).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path.startswith("/asset/") and name in ASSETS:
            # GitHub redirects downloads to its storage host.
            self.send_response(302)
            self.send_header("Location", f"{base}/storage/{name}")
            self.end_headers()
        elif self.path.startswith("/storage/") and name in ASSETS:
            path = os.path.join(folder, name)
            self.send_response(200)
            self.send_header("Content-Length", str(os.path.getsize(path)))
            self.end_headers()
            with open(path, "rb") as f:
                shutil.copyfileobj(f, self.wfile)
        else:
            self.send_error(404)


http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
