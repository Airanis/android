"""Stand-ins for local mode's tests: a model that calls the tools a message asks for, and an MCP server behind a sign-in.
Standalone (the desktop app's test): python3 outside.py <port of the model> <port of the MCP server> [no-cors]"""
import base64, hashlib, json, sys, threading, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CODE = ('const rows = files["runs.csv"].trim().split("\\n").slice(1).map((l) => l.split(","));\n'
        'const total = rows.reduce((s, r) => s + Number(r[1]), 0);\n'
        'show({type: "chart", title: "Runs", data: {kind: "bar", labels: rows.map((r) => r[0]), series: [{name: "km", values: rows.map((r) => Number(r[1]))}]}});\n'
        'let net = "open"; try { await fetch("https://example.org/"); } catch { net = "closed"; }\n'
        'console.log("network", net, typeof document, typeof localStorage);\nreturn total;')


class Handler(BaseHTTPRequestHandler):
    protocol_version, cors = "HTTP/1.1", True

    def log_message(self, *_): pass

    def give(self, status, body=b"", kind="application/json", **headers):
        body = body if isinstance(body, bytes) else (body if isinstance(body, str) else json.dumps(body)).encode()
        self.send_response(status)
        if self.cors:
            for k, v in (("Allow-Origin", "*"), ("Allow-Headers", "*, authorization"), ("Allow-Methods", "GET, POST, DELETE"), ("Expose-Headers", "*")): self.send_header(f"Access-Control-{k}", v)
        for k, v in headers.items(): self.send_header(k.replace("_", "-"), v)
        self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)

    def body(self): return self.rfile.read(int(self.headers.get("content-length") or 0))
    def do_OPTIONS(self): self.give(204)


class Model(Handler):
    asked = []

    def do_GET(self): self.give(200, {"data": [{"id": "stand-in"}]})

    def do_POST(self):
        b = json.loads(self.body()); self.asked.append(b)
        last, said = b["messages"][-1], next(m["content"] for m in reversed(b["messages"]) if m["role"] == "user")
        names = [t["function"]["name"] for t in b.get("tools", [])]
        call = None
        if names and last["role"] == "user":
            if "how many km" in said: call = ("run_code", {"code": CODE})
            if "endless" in said: call = ("run_code", {"code": "for (;;) {}"})
            if "garden" in said: call = (next(n for n in names if n.endswith("__water")), {"who": "EMAIL_1" if "EMAIL_1" in said else "nobody"})
        out = [{"tool_calls": [{"index": 0, "id": "c1", "function": {"name": call[0], "arguments": json.dumps(call[1])}}]}] if call else \
            [{"content": x} for x in ("Told: ", last["content"] if last["role"] == "tool" else f"answer {len(self.asked)}")]
        if not b.get("stream"): return self.give(200, {"choices": [{"message": {"content": "NONE"}}]})
        self.give(200, "".join(f"data: {json.dumps({'choices': [{'delta': d}]})}\n\n" for d in out) + "data: [DONE]\n\n", "text/event-stream")


class Garden(Handler):
    """Streams its answers, keeps a session, wants a token; each access token works for four calls, then is renewed."""
    codes, clients, state = {}, {}, {"token": "", "left": 0, "refresh": "r1", "calls": [], "renewed": 0, "session": "s-1"}

    def site(self): return f"http://127.0.0.1:{self.server.server_port}"

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path); q = dict(urllib.parse.parse_qsl(u.query))
        if u.path == "/.well-known/oauth-protected-resource/mcp": return self.give(200, {"resource": self.site() + "/mcp", "authorization_servers": [self.site() + "/id"], "scopes_supported": ["water"]})
        if u.path == "/.well-known/oauth-authorization-server/id":
            return self.give(200, {"issuer": self.site() + "/id", "authorization_endpoint": self.site() + "/authorize", "token_endpoint": self.site() + "/token", "registration_endpoint": self.site() + "/register", "code_challenge_methods_supported": ["S256"]})
        if u.path == "/authorize":
            assert q["redirect_uri"] in self.clients[q["client_id"]] and q["code_challenge_method"] == "S256" and q["resource"] == self.site() + "/mcp" and q["scope"] == "water"
            self.codes["the-code"] = q
            return self.give(302, b"", Location=q["redirect_uri"] + "?" + urllib.parse.urlencode({"code": "the-code", "state": q["state"], "iss": self.site() + "/id"}))
        self.give(404)

    def do_POST(self):
        raw, s = self.body(), self.state
        if self.path == "/register":
            self.clients["app-1"] = json.loads(raw)["redirect_uris"]
            return self.give(201, {"client_id": "app-1", "token_endpoint_auth_method": "none"})
        if self.path == "/token":
            q = dict(urllib.parse.parse_qsl(raw.decode()))
            if q["grant_type"] == "authorization_code":
                asked = self.codes.pop(q["code"])
                ok = base64.urlsafe_b64encode(hashlib.sha256(q["code_verifier"].encode()).digest()).decode().rstrip("=") == asked["code_challenge"] and q["redirect_uri"] == asked["redirect_uri"]
            else:
                ok = q["refresh_token"] == s["refresh"]; s["renewed"] += ok
            if not ok: return self.give(400, {"error": "invalid_grant"})
            s["refresh"] += "+"; s["token"] = f"t-{len(s['refresh'])}"; s["left"] = 4
            return self.give(200, {"access_token": s["token"], "refresh_token": s["refresh"], "token_type": "Bearer", "expires_in": 3600})
        if self.path != "/mcp": return self.give(404)
        if self.headers.get("authorization") != f"Bearer {s['token']}" or s["left"] <= 0:
            return self.give(401, b"", WWW_Authenticate=f'Bearer resource_metadata="{self.site()}/.well-known/oauth-protected-resource/mcp"')
        s["left"] -= 1
        m = json.loads(raw)
        if m["method"] != "initialize" and self.headers.get("mcp-session-id") != s["session"]: return self.give(404)
        if "id" not in m: return self.give(202)
        if m["method"] == "initialize": result, extra = {"protocolVersion": "2025-03-26", "capabilities": {"tools": {}}, "serverInfo": {"name": "garden", "title": "The garden"}}, {"Mcp_Session_Id": s["session"]}
        elif m["method"] == "tools/list": result, extra = {"tools": [{"name": "water", "description": "Waters the garden", "inputSchema": {"type": "object", "properties": {"who": {"type": "string"}}}}]}, {}
        else: s["calls"].append(m["params"]); result, extra = {"content": [{"type": "text", "text": f"Watered for {m['params']['arguments']['who']}"}]}, {}
        assert m["method"] == "initialize" or self.headers.get("mcp-protocol-version") == "2025-03-26"
        note = json.dumps({"jsonrpc": "2.0", "method": "notifications/progress", "params": {}})
        self.give(200, f"event: message\ndata: {note}\n\nevent: message\ndata: {json.dumps({'jsonrpc': '2.0', 'id': m['id'], 'result': result})}\n\n", "text/event-stream", **extra)


def serve(handler, port=0):
    s = ThreadingHTTPServer(("127.0.0.1", port), handler); s.daemon_threads = True
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return s


if __name__ == "__main__":
    Handler.cors = "no-cors" not in sys.argv
    serve(Model, int(sys.argv[1])); serve(Garden, int(sys.argv[2])); print("ready", flush=True)
    threading.Event().wait()
