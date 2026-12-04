#!/usr/bin/env python3
"""GOLOS K37: tests of golos-bridge without Ollama (a stand-in Ollama on 127.0.0.1) and without a phone.

    python3 -I pc/golos-bridge/test_golos_bridge.py
"""
import hashlib
import http.client
import json
import os
import socket
import ssl
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import golos_bridge as gb  # noqa: E402


class FakeOllama(BaseHTTPRequestHandler):
    """Ollama's few routes the app uses; the chat answer streams in three pieces with pauses."""
    protocol_version = "HTTP/1.1"
    seen = []

    def log_message(self, *a):
        pass

    def send_json(self, obj):
        b = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        FakeOllama.seen.append(("GET", self.path, self.headers.get("Authorization")))
        if self.path == "/api/version":
            return self.send_json({"version": "0.13.0-test"})
        if self.path == "/api/tags":
            return self.send_json({"models": [{"name": "qwen3:8b"}, {"name": "qwen2.5:7b"}]})
        if self.path == "/v1/models":
            return self.send_json({"data": [{"id": "qwen3:8b"}]})
        self.send_response(404)
        self.end_headers()

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        FakeOllama.seen.append(("POST", self.path, self.headers.get("Authorization"), body))
        if self.path == "/api/show":
            return self.send_json({"capabilities": ["completion", "tools"]})
        if self.path == "/v1/chat/completions":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            for piece in (b'data: {"choices":[{"delta":{"content":"\xd0\x9f\xd1\x80"}}]}\n\n', b'data: {"choices":[{"delta":{"content":"ok"}}]}\n\n', b"data: [DONE]\n\n"):
                self.wfile.write(b"%x\r\n%s\r\n" % (len(piece), piece))
                self.wfile.flush()
                time.sleep(0.05)
            self.wfile.write(b"0\r\n\r\n")
            return
        self.send_response(404)
        self.end_headers()


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


class BridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp(prefix="golos-pc-test-")
        cls.ollama = ThreadingHTTPServer(("127.0.0.1", 0), FakeOllama)
        cls.ollama_port = cls.ollama.server_address[1]
        threading.Thread(target=cls.ollama.serve_forever, daemon=True).start()
        args = type("A", (), {"force": False, "model": "qwen3:8b", "port": None})()
        assert gb.cmd_init(cls.dir, args) == 0
        cfg = gb.load_config(cls.dir)
        cfg["ollama"] = f"http://127.0.0.1:{cls.ollama_port}"
        gb.save_config(cls.dir, cfg)
        cls.cfg = cfg
        cls.code = cfg["code"]
        cls.bridge = gb.Bridge(("127.0.0.1", 0), cfg, cls.dir, quiet=True)
        cls.port = cls.bridge.server_address[1]
        threading.Thread(target=cls.bridge.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.bridge.shutdown()
        cls.ollama.shutdown()

    def setUp(self):
        FakeOllama.seen.clear()
        self.bridge.fails.clear()

    # an HTTPS client that trusts nothing and checks the certificate's fingerprint by hand, as the app does
    def call(self, method, path, body=None, code=None, raw_auth=None):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        c = http.client.HTTPSConnection("127.0.0.1", self.port, context=ctx, timeout=10)
        headers = {"Content-Type": "application/json"}
        if code:
            headers["Authorization"] = "Bearer " + code
        if raw_auth:
            headers["Authorization"] = raw_auth
        c.request(method, path, body=json.dumps(body).encode() if body is not None else None, headers=headers)
        der = c.sock.getpeercert(binary_form=True)
        r = c.getresponse()
        data = r.read()
        c.close()
        return r.status, data, hashlib.sha256(der).hexdigest()

    # ---- the code

    def test_code_is_100_bits_of_an_unambiguous_alphabet(self):
        self.assertEqual(len(self.code), 20)
        self.assertTrue(all(ch in gb.ALPHABET for ch in self.code))
        self.assertEqual(len(gb.ALPHABET), 32)
        for ch in "IO01":
            self.assertNotIn(ch, gb.ALPHABET)
        shown = gb.shown_code(self.code)
        self.assertEqual(shown.count("-"), 4)
        self.assertEqual(gb.canonical_code(shown.lower().replace("-", " ")), self.code)
        self.assertIsNone(gb.canonical_code("ABCD"))
        self.assertIsNone(gb.canonical_code("I" * 20))

    def test_the_code_and_the_key_live_in_the_profile_folder_owner_only(self):
        for name in ("config.json", "key.pem", "cert.pem"):
            path = os.path.join(self.dir, name)
            self.assertTrue(os.path.isfile(path))
            if os.name != "nt":
                self.assertEqual(os.stat(path).st_mode & 0o077, 0, name)
        self.assertTrue(gb.config_dir().endswith(("GOLOS-PC", "golos-pc")))

    # ---- K2: a wrong code -> 401

    def test_no_code_is_401_and_nothing_reaches_ollama(self):
        status, data, _ = self.call("POST", "/v1/chat/completions", {"model": "qwen3:8b", "messages": []})
        self.assertEqual(status, 401)
        self.assertEqual(FakeOllama.seen, [])

    def test_wrong_code_is_401(self):
        wrong = ("A" if self.code[0] != "A" else "B") + self.code[1:]
        for path, method in (("/v1/models", "GET"), ("/golos/health", "GET"), ("/v1/chat/completions", "POST")):
            status, _, _ = self.call(method, path, {} if method == "POST" else None, code=wrong)
            self.assertEqual(status, 401, path)
        status, _, _ = self.call("GET", "/v1/models", raw_auth="Basic " + self.code)
        self.assertEqual(status, 401)
        self.assertEqual(FakeOllama.seen, [])

    def test_right_code_reaches_ollama_and_the_code_is_not_passed_on(self):
        status, data, _ = self.call("GET", "/v1/models", code=gb.shown_code(self.code))
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(data)["data"][0]["id"], "qwen3:8b")
        self.assertEqual(FakeOllama.seen[-1][2], None, "the pairing code must not go on to Ollama")

    def test_chat_stream_is_forwarded_whole(self):
        status, data, _ = self.call("POST", "/v1/chat/completions", {"model": "qwen3:8b", "messages": [{"role": "user", "content": "Привет"}], "stream": True}, code=self.code)
        self.assertEqual(status, 200)
        self.assertIn("Пр".encode(), data)
        self.assertIn(b'"ok"', data)
        self.assertTrue(data.rstrip().endswith(b"data: [DONE]"))
        self.assertEqual(json.loads(FakeOllama.seen[-1][3])["messages"][0]["content"], "Привет")

    def test_only_the_apps_routes_are_open(self):
        for method, path in (("POST", "/api/pull"), ("DELETE", "/api/delete"), ("POST", "/api/create"), ("GET", "/"), ("POST", "/api/generate")):
            status, _, _ = self.call(method, path, {} if method != "GET" else None, code=self.code)
            self.assertEqual(status, 404, path)
        self.assertEqual(FakeOllama.seen, [])

    def test_health_names_ollama_and_its_models(self):
        status, data, _ = self.call("GET", "/golos/health", code=self.code)
        self.assertEqual(status, 200)
        h = json.loads(data)
        self.assertTrue(h["ok"])
        self.assertEqual(h["ollama"], "0.13.0-test")
        self.assertEqual(h["models"], ["qwen3:8b", "qwen2.5:7b"])
        self.assertEqual(h["model"], "qwen3:8b")

    def test_a_guesser_is_held_off(self):
        wrong = ("A" if self.code[0] != "A" else "B") + self.code[1:]
        for _ in range(gb.FAIL_LIMIT):
            self.assertEqual(self.call("GET", "/v1/models", code=wrong)[0], 401)
        self.assertEqual(self.call("GET", "/v1/models", code=self.code)[0], 429)

    # ---- pairing

    def test_pairing_proves_the_code_and_names_the_certificate_seen(self):
        nonce = "abc123" * 4
        status, data, fp = self.call("POST", "/golos/pair", {"nonce": nonce})
        self.assertEqual(status, 200)
        r = json.loads(data)
        self.assertEqual(fp, gb.cert_fingerprint(self.dir))
        self.assertEqual(r["proof"], gb.pair_proof(self.code, nonce, fp))
        self.assertNotIn(self.code, data.decode())
        # a stand-in with another certificate, or without the code, cannot give this proof
        self.assertNotEqual(r["proof"], gb.pair_proof(self.code, nonce, "0" * 64))
        self.assertNotEqual(r["proof"], gb.pair_proof(gb.new_code(), nonce, fp))

    def test_pairing_vector_matches_the_app(self):
        # The same vector is in the app's PcBrainTest (HMAC-SHA256 over "golos-pair-v1|<nonce>|<fingerprint>").
        vector = "94874c9f6c7a65b29103627d07b53ec1922e1c6367f16722cdaa6955f4ce80a2"
        self.assertEqual(gb.pair_proof("ABCDEFGHJKLMNPQRSTUV", "nonce0123456789abcdef", "ab" * 32), vector)
        self.assertEqual(gb.pair_proof("ABCDEFGHJKLMNPQRSTUV", "nonce0123456789abcdef", "AB" * 32), vector)

    def test_pairing_wants_a_proper_nonce(self):
        for bad in ({"nonce": "short"}, {"nonce": "x" * 200}, {"nonce": "a b c d e f g h i j"}, {}):
            self.assertEqual(self.call("POST", "/golos/pair", bad)[0], 400, bad)

    # ---- network

    def test_only_home_network_callers(self):
        for ip in ("127.0.0.1", "10.1.2.3", "172.16.0.9", "172.31.255.1", "192.168.1.20", "::1", "fe80::1", "fd12::3", "::ffff:192.168.0.5"):
            self.assertTrue(gb.allowed_client(ip), ip)
        for ip in ("8.8.8.8", "172.32.0.1", "100.64.0.1", "2001:4860::8888", "::ffff:8.8.8.8", "nonsense"):
            self.assertFalse(gb.allowed_client(ip), ip)

    def test_ollama_must_be_on_this_computer(self):
        self.assertEqual(gb.check_ollama_url("http://127.0.0.1:11434"), ("127.0.0.1", 11434))
        self.assertEqual(gb.check_ollama_url("http://localhost:11434")[0], "localhost")
        for bad in ("http://192.168.1.5:11434", "http://0.0.0.0:11434", "https://127.0.0.1", "http://example.com:11434"):
            with self.assertRaises(ValueError, msg=bad):
                gb.check_ollama_url(bad)

    def test_ollama_is_not_visible_from_the_network(self):
        """The stand-in Ollama, like the real one after setup (OLLAMA_HOST=127.0.0.1), takes no call to a LAN address."""
        lan = gb.lan_addresses()
        if not lan:
            self.skipTest("no LAN address on this machine")
        s = socket.socket()
        s.settimeout(2)
        try:
            with self.assertRaises(OSError):
                s.connect((lan[0], self.ollama_port))
        finally:
            s.close()

    def test_ollama_down_is_502_and_health_says_so(self):
        cfg = dict(self.cfg, ollama=f"http://127.0.0.1:{free_port()}")
        b = gb.Bridge(("127.0.0.1", 0), cfg, self.dir, quiet=True)
        threading.Thread(target=b.serve_forever, daemon=True).start()
        port, self.port = self.port, b.server_address[1]
        try:
            self.assertEqual(self.call("POST", "/v1/chat/completions", {"model": "x"}, code=self.code)[0], 502)
            status, data, _ = self.call("GET", "/golos/health", code=self.code)
            self.assertEqual(status, 200)
            self.assertFalse(json.loads(data)["ok"])
        finally:
            self.port = port
            b.shutdown()

    # ---- the certificate

    def test_certificate_is_a_valid_self_signed_rsa_2048(self):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.load_verify_locations(gb.cert_files(self.dir)[0])  # trusts exactly this certificate
        ctx.check_hostname = False
        with socket.create_connection(("127.0.0.1", self.port), timeout=10) as raw:
            with ctx.wrap_socket(raw) as tls:  # verify_mode CERT_REQUIRED: the signature must check out
                self.assertIn(tls.version(), ("TLSv1.2", "TLSv1.3"))
                cert = tls.getpeercert()
                self.assertEqual(dict(x[0] for x in cert["subject"])["commonName"], "GOLOS PC")


if __name__ == "__main__":
    unittest.main(verbosity=2)
