"""A stand-in house for CVDrive on the emulator: the phone's three routes (claim,
hello, upload) as cv-core's drive_ha.py serves them, over cv-core's own DriveStore,
TripStore and Sink, with no Home Assistant. Stdlib only.

    python3 fake_house.py <cv-core checkout> <store dir> [port]

Prints a pairing link for the emulator (the PC is 10.0.2.2 there) and logs every call.
"""
import importlib
import json
import sys
import types
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlparse

CORE, STORE = Path(sys.argv[1]), Path(sys.argv[2])
PORT = int(sys.argv[3]) if len(sys.argv) > 3 else 8799
ROOT = CORE / "component" / "legacy" / "cartrips"
pkg = types.ModuleType("cvtrips")
pkg.__path__ = [str(ROOT)]
sys.modules["cvtrips"] = pkg
store_mod = importlib.import_module("cvtrips.store")
drive_mod = importlib.import_module("cvtrips.drive")

STORE.mkdir(parents=True, exist_ok=True)
drive = drive_mod.DriveStore(store_mod.TripStore(str(STORE)))
CHUNK = drive_mod.CHUNK
HOUSE = "Test house"


def log(*a):
    print(*a, flush=True)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def answer(self, body, status=200):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
        log(self.command, urlparse(self.path).path, status, json.dumps(body)[:300])

    def phone(self):
        key = self.headers.get("X-CVDrive-Key", "")
        return drive.phone_for(key) if key else None

    def chunks(self):
        """The body as it comes: chunked (gzip uploads) or by its length."""
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                if size == 0:
                    self.rfile.readline()
                    return
                yield self.rfile.read(size)
                self.rfile.readline()
        left = int(self.headers.get("Content-Length") or 0)
        while left > 0:
            part = self.rfile.read(min(CHUNK, left))
            if not part:
                return
            left -= len(part)
            yield part

    def do_GET(self):
        if urlparse(self.path).path != "/api/cvtrips/drive/hello":
            return self.answer({"error": "no such route"}, 404)
        phone = self.phone()
        if phone is None:
            return self.answer({"error": "This phone is not known here"}, 401)
        self.answer({"ok": True, "house": HOUSE, "phone": phone.get("name", ""), "gzip": True,
                     "max_bytes": drive_mod.MAX_TRIP_BYTES})

    def do_POST(self):
        url = urlparse(self.path)
        if url.path == "/api/cvtrips/drive/claim":
            body = json.loads(b"".join(self.chunks()) or b"{}")
            code = "".join(ch for ch in str(body.get("code") or "") if ch.isdigit())[:12]
            res = drive.claim(code, str(body.get("name") or ""))
            if "error" in res:
                return self.answer(res, 403)
            return self.answer({"key": res["key"], "phone": res["phone"], "house": HOUSE})
        if url.path != "/api/cvtrips/drive/upload":
            return self.answer({"error": "no such route"}, 404)
        phone = self.phone()
        if phone is None:
            return self.answer({"error": "This phone is not known here"}, 401)
        q = parse_qs(url.query)
        trip_id, sha = q.get("trip", [""])[0], q.get("sha256", [""])[0].lower()
        if not drive_mod.TRIP_ID.match(trip_id) or not drive_mod.SHA256.match(sha):
            return self.answer({"error": "bad trip id or checksum"}, 400)
        if drive.holds(trip_id, sha):
            for _ in self.chunks():
                pass
            return self.answer({"have": True, "sha256": sha})
        gz = self.headers.get("X-CVDrive-Encoding", "").strip().lower() == "gzip"
        sink = drive_mod.Sink(drive.incoming_path(), gz)
        try:
            for chunk in self.chunks():
                sink.feed(chunk)
            got = sink.finish()
        except (ValueError, zlib.error) as exc:
            sink.drop()
            return self.answer({"error": str(exc)}, 413 if "large" in str(exc) else 400)
        if got != sha:
            sink.drop()
            return self.answer({"error": "the file arrived damaged (checksum differs)"}, 400)
        res = drive.receive(phone, trip_id, sha, sink.path)
        if "error" in res:
            return self.answer(res, 422)
        log("  stored", trip_id, "gzip" if gz else "plain", "→", res["device"], "%.2f mi" % res["miles"], "new" if res["new"] else "again")
        self.answer({"stored": True, "sha256": sha, "device": res["device"], "new": res["new"]})


if __name__ == "__main__":
    got = drive.new_code("test-owner", "")
    house = "http://10.0.2.2:%d" % PORT
    log("LINK cvdrive://pair?house=%s&code=%s" % (quote(house, safe=""), got["code"]))
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
