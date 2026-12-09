#!/usr/bin/env python3
"""GOLOS K37: tests of golos-bridge without Ollama (a stand-in Ollama on 127.0.0.1) and without a phone.

    python3 -I pc/golos-bridge/test_golos_bridge.py
"""
import hashlib
import http.client
import json
import os
import re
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
            return self.send_json({"models": [{"name": "qwen3:8b"}, {"name": "qwen2.5:7b"}, {"name": "gpt-oss:120b-cloud"}]})
        if self.path == "/v1/models":
            return self.send_json({"data": [{"id": "qwen3:8b"}]})
        self.send_response(404)
        self.end_headers()

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        FakeOllama.seen.append(("POST", self.path, self.headers.get("Authorization"), body))
        if self.path == "/api/show":
            # K80: a cloud model that its name does not give away; Ollama's /api/show names its remote host.
            if json.loads(body or b"{}").get("model") == "remote-thing:latest":
                return self.send_json({"capabilities": ["completion", "tools"], "remote_host": "https://ollama.com:443", "remote_model": "remote-thing"})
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
        # K80: the cloud model on this Ollama is not offered to the phone, and the answer says so.
        self.assertEqual(h["models"], ["qwen3:8b", "qwen2.5:7b"])
        self.assertEqual(h["cloud_models_refused"], ["gpt-oss:120b-cloud"])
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
        # K80: "localhost" becomes the IP literal: no name lookup can point the bridge elsewhere.
        self.assertEqual(gb.check_ollama_url("http://localhost:11434"), ("127.0.0.1", 11434))
        self.assertEqual(gb.check_ollama_url("http://[::1]:11434"), ("::1", 11434))
        for bad in ("http://192.168.1.5:11434", "http://0.0.0.0:11434", "https://127.0.0.1", "http://example.com:11434",
                    "http://localhost.example.com:11434", "http://ollama.com:443", "http://10.0.0.2:11434"):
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

    # ---- K80: a trusted computer never becomes a hidden cloud

    def test_cloud_model_names(self):
        for name in ("gpt-oss:120b-cloud", "qwen3-coder:480b-cloud", "glm-4.6:cloud", "deepseek-v3.1:671b-cloud", "GPT-OSS:20B-CLOUD", "kimi-cloud"):
            self.assertTrue(gb.is_cloud_model_name(name), name)
        for name in ("qwen2.5:7b", "qwen3:8b", "cloudy:7b", "mycloud:latest", "llama3.2", "", None, 7):
            self.assertFalse(gb.is_cloud_model_name(name), name)
        self.assertTrue(gb.is_cloud_show({"remote_host": "https://ollama.com:443"}))
        self.assertFalse(gb.is_cloud_show({"capabilities": ["tools"]}))

    def test_a_cloud_model_is_refused_by_default_and_never_reaches_ollamas_chat(self):
        for model in ("gpt-oss:120b-cloud", "glm-4.6:cloud", "remote-thing:latest"):
            FakeOllama.seen.clear()
            status, data, _ = self.call("POST", "/v1/chat/completions", {"model": model, "messages": [{"role": "user", "content": "экран"}]}, code=self.code)
            self.assertEqual(status, 403, model)
            answer = json.loads(data)
            self.assertEqual(answer["cloud_model"], model)
            self.assertIn("облачная", answer["error"])
            self.assertIn("--allow-cloud-models", answer["error"])
            self.assertNotIn("/v1/chat/completions", [seen[1] for seen in FakeOllama.seen], model)
        # A local model still goes through.
        status, _, _ = self.call("POST", "/v1/chat/completions", {"model": "qwen2.5:7b", "messages": []}, code=self.code)
        self.assertEqual(status, 200)

    def test_cloud_models_only_with_the_explicit_flag(self):
        self.assertFalse(self.bridge.allow_cloud)
        cfg = dict(self.cfg, allow_cloud_models=True)
        b = gb.Bridge(("127.0.0.1", 0), cfg, self.dir, quiet=True)
        threading.Thread(target=b.serve_forever, daemon=True).start()
        port, self.port = self.port, b.server_address[1]
        try:
            status, _, _ = self.call("POST", "/v1/chat/completions", {"model": "gpt-oss:120b-cloud", "messages": []}, code=self.code)
            self.assertEqual(status, 200)
            h = json.loads(self.call("GET", "/golos/health", code=self.code)[1])
            self.assertIn("gpt-oss:120b-cloud", h["models"])
        finally:
            self.port = port
            b.shutdown()
        # Off unless the owner asks: a fresh config has no such key, and only serve --allow-cloud-models turns it on.
        self.assertNotIn("allow_cloud_models", gb.load_config(self.dir))
        src = open(gb.__file__, encoding="utf-8").read()
        self.assertIn('"--allow-cloud-models", action="store_true"', src)
        self.assertIn('cfg.get("allow_cloud_models", False)', src)

    def test_the_only_outgoing_connection_is_ollama_on_loopback(self):
        """Every connection made while the bridge serves health, models, show and chat goes to 127.0.0.1."""
        made = []
        real = socket.create_connection

        def spy(address, *a, **kw):
            made.append(address)
            return real(address, *a, **kw)

        socket.create_connection = spy
        try:
            self.call("GET", "/golos/health", code=self.code)
            self.call("GET", "/v1/models", code=self.code)
            self.call("POST", "/api/show", {"model": "qwen3:8b"}, code=self.code)
            self.call("POST", "/v1/chat/completions", {"model": "qwen3:8b", "messages": [{"role": "user", "content": "x"}]}, code=self.code)
            self.call("POST", "/v1/chat/completions", {"model": "gpt-oss:120b-cloud", "messages": []}, code=self.code)
        finally:
            socket.create_connection = real
        self.assertTrue(made)
        for host, port in made:
            self.assertTrue(gb.is_loopback_address(host), host)
            self.assertIn(port, (self.port, self.ollama_port))
        self.assertIn(("127.0.0.1", self.ollama_port), made)

    def test_the_source_opens_no_other_connection(self):
        """No HTTP client but http.client.HTTPConnection, and each one to the checked loopback upstream."""
        src = open(gb.__file__, encoding="utf-8").read()
        for banned in ("urllib.request", "urlopen", "HTTPSConnection", "import requests", "create_connection", "socket.connect(", "smtplib", "ftplib"):
            self.assertNotIn(banned, src, banned)
        calls = re.findall(r"HTTPConnection\(([^,]+),", src)
        self.assertTrue(calls)
        self.assertEqual(set(calls), {"host"})
        self.assertEqual(src.count("= self.server.upstream") + src.count("= srv.upstream"), len(calls))
        # The one UDP socket (finding the LAN address) sends nothing: connect on UDP only picks the interface.
        self.assertEqual(src.count("socket.socket("), 1)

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

    def test_the_page_goes_once_the_phone_that_scanned_it_is_in(self):
        self.bridge.paired.clear()  # earlier tests paired from this address too
        link = gb.pair_link(["127.0.0.1"], self.port, self.code, gb.cert_fingerprint(self.dir))
        path = gb.write_pair_page(self.dir, link, ["127.0.0.1"], self.port)
        status, _, _ = self.call("GET", "/golos/health", code=self.code)  # an old phone, not this pairing
        self.assertEqual(status, 200)
        self.assertTrue(os.path.exists(path))
        status, _, _ = self.call("POST", "/golos/pair", {"nonce": "a" * 32})
        self.assertEqual(status, 200)
        self.assertTrue(os.path.exists(path), "pairing alone proves nothing yet")
        status, _, _ = self.call("GET", "/golos/health", code=self.code)
        self.assertEqual(status, 200)
        self.assertFalse(os.path.exists(path))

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


# ----------------------------------------------------------------------------------------------------------------
# GOLOS K79: the pairing QR code. A small reader written here on its own (format bits by BCH distance, unmasking,
# the zigzag, de-interleaving, Reed-Solomon syndromes, the byte segment) reads back what qr_encode drew; published
# vectors pin the parts a shared mistake could hide (Reed-Solomon, format and version bits, alignment positions,
# capacities). At authoring time every code below was also read by zxing-cpp and OpenCV (not needed here).

def _gf_tables():
    exp, log, x = [0] * 512, [0] * 256, 1
    for i in range(255):
        exp[i], log[x] = x, i
        x <<= 1
        if x & 0x100:
            x ^= 0x11D
    for i in range(255, 512):
        exp[i] = exp[i - 255]
    return exp, log


_EXP, _LOG = _gf_tables()


def _format_word(ecl_bits, mask):
    data = ecl_bits << 3 | mask
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ ((rem >> 9) * 0x537)
    return (data << 10 | rem) ^ 0x5412


def _function_map(ver):
    """Which modules are not data, worked out from the standard's layout (not from golos_bridge's drawing)."""
    n = ver * 4 + 17
    f = [[False] * n for _ in range(n)]
    for y in range(n):
        for x in range(n):
            if (x < 9 and y < 9) or (x >= n - 8 and y < 9) or (x < 9 and y >= n - 8) or x == 6 or y == 6:
                f[y][x] = True
            if ver >= 7 and ((x >= n - 11 and y < 6) or (y >= n - 11 and x < 6)):
                f[y][x] = True
    if ver > 1:
        k = ver // 7 + 2
        step = 26 if ver == 32 else (ver * 4 + k * 2 + 1) // (k * 2 - 2) * 2
        pos = [6] + [n - 7 - i * step for i in range(k - 1)][::-1]
        for ax in pos:
            for ay in pos:
                if (ax < 9 and ay < 9) or (ax > n - 9 and ay < 9) or (ax < 9 and ay > n - 9):
                    continue
                for dy in range(-2, 3):
                    for dx in range(-2, 3):
                        f[ay + dy][ax + dx] = True
    return f


def qr_read(modules):
    n = len(modules)
    ver = (n - 17) // 4
    m = modules
    # The first copy, around the top-left finder: up column 8, then left along row 8 (modules[y][x]).
    word = sum(int(m[i][8]) << i for i in range(6)) | int(m[7][8]) << 6 | int(m[8][8]) << 7 | int(m[8][7]) << 8
    word |= sum(int(m[8][14 - i]) << i for i in range(9, 15))
    best = min(((bin(word ^ _format_word(e, k)).count("1"), e, k) for e in range(4) for k in range(8)))
    assert best[0] <= 3, "format bits unreadable"
    ecl = {1: "L", 0: "M", 3: "Q", 2: "H"}[best[1]]
    mask = best[2]
    masks = [lambda x, y: (x + y) % 2 == 0, lambda x, y: y % 2 == 0, lambda x, y: x % 3 == 0,
             lambda x, y: (x + y) % 3 == 0, lambda x, y: (x // 3 + y // 2) % 2 == 0,
             lambda x, y: (x * y) % 2 + (x * y) % 3 == 0, lambda x, y: ((x * y) % 2 + (x * y) % 3) % 2 == 0,
             lambda x, y: ((x + y) % 2 + (x * y) % 3) % 2 == 0]
    f = _function_map(ver)
    bits = []
    col, up = n - 1, True
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(n - 1, -1, -1) if up else range(n)
        for y in rows:
            for x in (col, col - 1):
                if not f[y][x]:
                    bits.append(int(m[y][x]) ^ int(masks[mask](x, y)))
        col -= 2
        up = not up
    total = len(bits) // 8
    words = [int("".join(map(str, bits[i * 8:i * 8 + 8])), 2) for i in range(total)]
    nblocks, ecc = gb._QR_BLOCKS[ecl][ver], gb._QR_ECC_PER_BLOCK[ecl][ver]
    short = total // nblocks
    nshort = nblocks - total % nblocks
    lens = [short - ecc + (0 if i < nshort else 1) for i in range(nblocks)]
    data_blocks = [[] for _ in range(nblocks)]
    k = 0
    for i in range(max(lens)):
        for j in range(nblocks):
            if i < lens[j]:
                data_blocks[j].append(words[k])
                k += 1
    ecc_blocks = [[] for _ in range(nblocks)]
    for i in range(ecc):
        for j in range(nblocks):
            ecc_blocks[j].append(words[k])
            k += 1
    data = []
    for d_, e_ in zip(data_blocks, ecc_blocks):
        cw = d_ + e_
        for r in range(ecc):  # every syndrome is zero for an intact block
            s_ = 0
            for c in cw:
                s_ = (_EXP[_LOG[s_] + r] if s_ else 0) ^ c
            assert s_ == 0, "Reed-Solomon check failed"
        data += d_
    bitstr = "".join(f"{b:08b}" for b in data)
    assert bitstr[:4] == "0100", "not a byte segment"
    cbits = 8 if ver <= 9 else 16
    count = int(bitstr[4:4 + cbits], 2)
    body = bitstr[4 + cbits:4 + cbits + 8 * count]
    return bytes(int(body[i:i + 8], 2) for i in range(0, len(body), 8)).decode("utf-8"), ver, ecl, mask


LINK_FP = "3f" * 32
KNOWN_MATRIX_SHA256 = "ba9daf770a25630069715d0a6740c6e20ed2efc9e41a459d4541f4a0c28f7b07"


class QrTest(unittest.TestCase):
    def test_reed_solomon_matches_the_published_example(self):
        # "HELLO WORLD" as 1-M (thonky.com QR tutorial, also ISO/IEC 18004 style): 16 data codewords -> 10 EC.
        data = [32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17]
        self.assertEqual(gb.rs_remainder(data, 10), [196, 35, 39, 119, 235, 215, 231, 226, 93, 23])

    def test_format_and_version_bits_match_the_standard_tables(self):
        q = gb.qr_encode("x", "M", version=7, mask=0)
        n = q.size
        # Format strings from the standard's table: M-0, L-0, L-4.
        self.assertEqual(format(_format_word(0, 0), "015b"), "101010000010010")
        self.assertEqual(format(_format_word(1, 0), "015b"), "111011111000100")
        self.assertEqual(format(_format_word(1, 4), "015b"), "110011000101111")
        m = q.modules
        word = sum(int(m[i][8]) << i for i in range(6)) | int(m[7][8]) << 6 | int(m[8][8]) << 7 | int(m[8][7]) << 8
        word |= sum(int(m[8][14 - i]) << i for i in range(9, 15))
        self.assertEqual(word, _format_word(0, 0))
        second = sum(int(m[8][n - 1 - i]) << i for i in range(8)) | sum(int(m[n - 15 + i][8]) << i for i in range(8, 15))
        self.assertEqual(second, word, "both copies of the format bits")
        # Version 7's information: 000111110010010100 (bit 0 in the corner block's first module).
        v = sum(int(q.modules[i // 3][n - 11 + i % 3]) << i for i in range(18))
        self.assertEqual(format(v, "018b"), "000111110010010100")
        self.assertTrue(q.modules[n - 8][8], "the dark module")

    def test_alignment_positions_and_capacities(self):
        self.assertEqual(gb.qr_alignment_positions(1), [])
        self.assertEqual(gb.qr_alignment_positions(2), [6, 18])
        self.assertEqual(gb.qr_alignment_positions(7), [6, 22, 38])
        self.assertEqual(gb.qr_alignment_positions(14), [6, 26, 46, 66])
        self.assertEqual(gb.qr_alignment_positions(32), [6, 34, 60, 86, 112, 138])
        self.assertEqual(gb.qr_alignment_positions(40), [6, 30, 58, 86, 114, 142, 170])
        # Byte-mode capacities (standard table): the longest text that fits each version.
        for ver, ecl, cap in ((1, "M", 14), (1, "L", 17), (7, "M", 122), (8, "M", 152), (9, "M", 180), (10, "M", 213),
                              (40, "L", 2953), (40, "M", 2331)):
            self.assertEqual(gb.qr_encode("a" * cap, ecl).version, ver, (ver, ecl))
            if ver < 40:
                self.assertEqual(gb.qr_encode("a" * (cap + 1), ecl).version, ver + 1, (ver, ecl))
        with self.assertRaises(ValueError):
            gb.qr_encode("a" * 2954, "L")

    def test_every_mask_and_size_reads_back(self):
        texts = ["hello", "Привет, ГОЛОС", "x" * 150, "y" * 400, "z" * 1000,
                 gb.pair_link(["192.168.0.108", "172.24.0.1"], 11500, "ABCDEFGHJKLMNPQRSTUV", LINK_FP)]
        for t in texts:
            for ecl in "LM":
                for mask in range(8):
                    q = gb.qr_encode(t, ecl, mask=mask)
                    self.assertEqual(qr_read(q.modules), (t, q.version, ecl, mask))
                q = gb.qr_encode(t, ecl)
                self.assertEqual(qr_read(q.modules)[0], t)
                self.assertIn(q.mask, range(8))

    def test_the_lowest_penalty_mask_is_chosen(self):
        t = gb.pair_link(["192.168.0.108"], 11500, "ABCDEFGHJKLMNPQRSTUV", LINK_FP)
        scores = [gb.qr_encode(t, "M", mask=k).penalty() for k in range(8)]
        self.assertEqual(gb.qr_encode(t, "M").mask, scores.index(min(scores)))

    def test_a_known_matrix_stays_the_same(self):
        # The link below as 8-M; this matrix was read by zxing-cpp 2.x and OpenCV when it was recorded.
        t = gb.pair_link(["192.168.0.108", "172.24.0.1"], 11500, "ABCD-EFGH-JKMN-PQRS-TUVW", "0f" * 32)
        q = gb.qr_encode(t, "M")
        bits = "".join("1" if c else "0" for row in q.modules for c in row)
        self.assertEqual((q.version, q.mask), (8, 2))
        self.assertEqual(hashlib.sha256(bits.encode()).hexdigest(), KNOWN_MATRIX_SHA256)

    def test_console_and_svg(self):
        q = gb.qr_encode("hello", "M")
        lines = gb.qr_text(q).split("\n")
        self.assertEqual(len(lines), (q.size + 8 + 1) // 2)
        self.assertTrue(all(len(line) == q.size + 8 for line in lines))
        self.assertTrue(set("".join(lines)) <= set("█▀▄ "))
        # Light modules are drawn: the quiet zone is all blocks, a finder's dark corner is not.
        self.assertEqual(lines[0], "█" * (q.size + 8))
        self.assertEqual(lines[2][4:11], " ▄▄▄▄▄ ")  # the finder's rows 0 and 1: dark, then light inside
        svg = gb.qr_svg(q)
        self.assertTrue(svg.startswith("<svg"))
        drawn = sum(int(run.split("h")[1].split("v")[0]) for run in svg.split('d="')[1].split('"')[0].split("M")[1:])
        self.assertEqual(drawn, sum(c for r in q.modules for c in r))


class PairLinkTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="golos-pc-qr-")

    def test_link_format(self):
        link = gb.pair_link(["192.168.0.108", "172.24.0.1"], 11500, "abcd-efgh-jkmn-pqrs-tuvw", LINK_FP.upper())
        self.assertEqual(link, "golos-pc://pair?a=192.168.0.108:11500&a=172.24.0.1:11500&c=ABCDEFGHJKMNPQRSTUVW"
                               "&fp=" + LINK_FP + "&v=1")
        self.assertEqual(gb.pair_link(["fd00::5"], 11500, "ABCDEFGHJKMNPQRSTUVW", LINK_FP).split("&")[0],
                         "golos-pc://pair?a=[fd00::5]:11500")
        self.assertTrue(all(ch.isalnum() or ch in ":/?&=.-[]" for ch in link))
        with self.assertRaises(ValueError):
            gb.pair_link(["192.168.0.108"], 11500, "short", LINK_FP)
        with self.assertRaises(ValueError):
            gb.pair_link(["192.168.0.108"], 11500, "ABCDEFGHJKMNPQRSTUVW", "zz" * 32)

    def test_the_page_carries_the_qr_and_a_warning_and_loads_nothing(self):
        link = gb.pair_link(["192.168.0.108"], 11500, "ABCDEFGHJKMNPQRSTUVW", LINK_FP)
        path = gb.write_pair_page(self.dir, link, ["192.168.0.108"], 11500)
        page = open(path, encoding="utf-8").read()
        self.assertIn("<svg", page)
        self.assertIn("Никому не показывайте", page)
        self.assertIn(link.replace("&", "&amp;"), page)
        self.assertIn("default-src 'none'", page)
        self.assertNotIn("http://", page.replace('xmlns="http://www.w3.org/2000/svg"', ""))
        self.assertNotIn("https://", page)
        if os.name != "nt":
            self.assertEqual(os.stat(path).st_mode & 0o077, 0)

    def test_the_page_is_removed_after_ten_minutes(self):
        path = gb.write_pair_page(self.dir, "golos-pc://pair?x", [], 11500)
        self.assertFalse(gb.remove_pair_page(self.dir, older_than=gb.PAIR_PAGE_TTL))
        self.assertTrue(os.path.exists(path))
        old = time.time() - gb.PAIR_PAGE_TTL - 5
        os.utime(path, (old, old))
        self.assertTrue(gb.remove_pair_page(self.dir, older_than=gb.PAIR_PAGE_TTL))
        self.assertFalse(os.path.exists(path))
        self.assertEqual(gb.PAIR_PAGE_TTL, 600)

    def test_qr_command_writes_the_page_without_opening_a_browser(self):
        args = type("A", (), {"force": False, "model": None, "port": None})()
        self.assertEqual(gb.cmd_init(self.dir, args), 0)
        qa = type("Q", (), {"no_open": True, "no_console": False})()
        self.assertEqual(gb.cmd_qr(self.dir, qa), 0)
        page = open(gb.pair_page_path(self.dir), encoding="utf-8").read()
        self.assertIn(gb.cert_fingerprint(self.dir), page)
        self.assertEqual(gb.cmd_new_code(self.dir, type("S", (), {"json": False})()), 0)
        self.assertFalse(os.path.exists(gb.pair_page_path(self.dir)), "a new code removes the page with the old one")


if __name__ == "__main__":
    unittest.main(verbosity=2)


def test_k83_pictures_are_dropped_for_a_text_only_model():
    req = {"model": "qwen2.5:7b", "messages": [
        {"role": "system", "content": "s"},
        {"role": "user", "content": [{"type": "text", "text": "screen as text"}, {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,AAAA"}}]},
        {"role": "user", "content": "plain", "images": ["AAAA"]},
    ]}
    assert gb.has_images(req)
    out = gb.strip_images(req)
    assert not gb.has_images(out)
    assert out["messages"][1]["content"] == "screen as text"
    assert out["messages"][2]["content"] == "plain" and "images" not in out["messages"][2]
    assert out["model"] == "qwen2.5:7b" and out["messages"][0] == {"role": "system", "content": "s"}
    assert not gb.has_images({"messages": [{"role": "user", "content": "hi"}]})
