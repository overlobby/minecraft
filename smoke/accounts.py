"""Stands in for Minecraft's account servers, so tests need no accounts. Names that start with "bad"
are never confirmed."""

import json
import threading
import urllib.parse
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def account_id(name):
    """Looks like a real one: version 4, always the same for a name."""
    raw = bytearray(uuid.uuid5(uuid.NAMESPACE_DNS, name).bytes)
    raw[6] = raw[6] & 0x0F | 0x40
    return str(uuid.UUID(bytes=bytes(raw)))


class Accounts:
    def __init__(self):
        joined = {}
        outer = self

        class Handler(BaseHTTPRequestHandler):
            def answer(self, code, body=None):
                data = json.dumps(body).encode() if body is not None else b""
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                url = urllib.parse.urlparse(self.path)
                query = dict(urllib.parse.parse_qsl(url.query))
                if url.path == "/discovery":
                    return self.answer(200, outer.discovery())
                if url.path.endswith("/hasJoined"):
                    name = query["username"]
                    if joined.get(query["serverId"]) == uuid.UUID(account_id(name)).hex and not name.startswith("bad"):
                        return self.answer(200, {"id": uuid.UUID(account_id(name)).hex, "name": name, "properties": []})
                    return self.answer(204)
                if "/minecraft/profile/" in url.path:
                    # Nobody has a skin. 1.18.2 reads any other answer as a player without a name.
                    return self.answer(204)
                return self.answer(404, {})

            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                if self.path.endswith("/join"):
                    asked = json.loads(body)
                    joined[asked["serverId"]] = asked["selectedProfile"].replace("-", "")
                    return self.answer(204)
                return self.answer(404, {})

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_port}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def discovery(self):
        uri = lambda path: {"uri": self.url + path}
        return {"environment": "smoke", "product": "minecraft", "discovery": {
            # 26.3 ends when one of these isn't there.
            "player": {"endpoints": {}}, "profiles": {"endpoints": {}}, "telemetry": {"endpoints": {}},
            "authentication": {"endpoints": {"getPublicKeys": uri("/publickeys")}},
            "session": {"endpoints": {
                "getProfileById": uri("/session/minecraft/profile/{profileId}"),
                "verify": uri("/session/minecraft/hasJoined"), "join": uri("/session/minecraft/join")}}}}

    def properties(self):
        """For every version: newer ones ask one address for the others."""
        hosts = {f"minecraft.api.{part}.host": self.url for part in ("auth", "account", "session", "services", "profiles")}
        return hosts | {"minecraft.api.discovery.host": self.url + "/discovery"}
