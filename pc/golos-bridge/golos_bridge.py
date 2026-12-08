#!/usr/bin/env python3
"""GOLOS K37: golos-bridge, the paired gate between the GOLOS phone app and Ollama on the owner's computer.

Ollama has no sign-in: listening on the Wi-Fi it would answer anyone on that network. So Ollama listens on
127.0.0.1 only, and this one-file proxy (Python standard library only, no packages) is what the phone reaches:

  * HTTPS with a self-signed certificate made here at setup (pure Python RSA, no openssl needed). The phone pins
    the certificate's SHA-256 when it pairs, so nobody on the Wi-Fi can read or change the traffic.
  * A pairing code (100 bits, shown as XXXX-XXXX-XXXX-XXXX-XXXX) made at setup and stored in the user's profile
    (%APPDATA%\\GOLOS-PC on Windows, ~/.config/golos-pc elsewhere), never in the repository. Every request but
    pairing must carry it ("Authorization: Bearer <code>"); a wrong or missing code gets 401.
  * Pairing without sending the code: the phone sends a random nonce, the bridge answers
    HMAC-SHA256(code, "golos-pair-v1|<nonce>|<certificate sha256>"). Only a bridge that knows the code can answer, and
    the answer names the certificate the phone saw, so a stand-in in the middle is caught.
  * Only callers from loopback or private addresses (the home network), only the few Ollama routes the app uses,
    forwarded to Ollama on 127.0.0.1. Request bodies are never logged.

    python golos_bridge.py init [--model qwen3:8b] [--port 11500]   make the code and the certificate (once)
    python golos_bridge.py show                                      print the computer's address and the code
    python golos_bridge.py serve                                     run the bridge (the window stays open)
    python golos_bridge.py new-code                                  a new code: every paired phone must pair again

--config-dir DIR keeps the files elsewhere (tests, CI). Exit codes: 0 ok, 2 not set up, 3 bad arguments.
"""
import argparse
import base64
import datetime as dt
import hashlib
import hmac
import http.client
import ipaddress
import json
import os
import secrets
import socket
import ssl
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

# Windows: through a pipe (PowerShell's Out-Host) Python writes in the console's legacy code page (cp1252/«charmap»),
# and one «→» or Cyrillic letter stops the bridge (error 3). Always UTF-8, never a crash over a character.
for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(encoding="utf-8", errors="replace")
    except (AttributeError, ValueError):
        pass

VERSION = "1"
DEFAULT_PORT = 11500
DEFAULT_MODEL = "qwen3:8b"
DEFAULT_OLLAMA = "http://127.0.0.1:11434"
PAIR_LABEL = b"golos-pair-v1|"
# No I, O, 0, 1: the code is read off a screen and typed on a phone.
ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
CODE_LEN = 20
MAX_BODY = 48 * 1024 * 1024  # screenshots ride in chat requests
UPSTREAM_TIMEOUT = 30 * 60   # a long answer on a slow computer
FAIL_LIMIT, FAIL_WINDOW, FAIL_BLOCK = 20, 60.0, 60.0

# (method, path) the app uses; everything else is 404.
ROUTES = {
    ("GET", "/v1/models"),
    ("POST", "/v1/chat/completions"),
    ("GET", "/api/version"),
    ("GET", "/api/tags"),
    ("POST", "/api/show"),
}


# ----------------------------------------------------------------------------------------------------------------
# files

def config_dir(override=None):
    if override:
        return override
    if os.name == "nt":
        return os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "GOLOS-PC")
    return os.path.join(os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config"), "golos-pc")


def _write_private(path, data):
    """Owner-only on POSIX; on Windows the profile folder is the user's own already."""
    if isinstance(data, str):
        data = data.encode("utf-8")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)


def load_config(d):
    path = os.path.join(d, "config.json")
    if not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8") as f:
        cfg = json.load(f)
    cfg.setdefault("port", DEFAULT_PORT)
    cfg.setdefault("model", DEFAULT_MODEL)
    cfg.setdefault("ollama", DEFAULT_OLLAMA)
    return cfg


def save_config(d, cfg):
    os.makedirs(d, exist_ok=True)
    _write_private(os.path.join(d, "config.json"), json.dumps(cfg, ensure_ascii=False, indent=2))


def new_code():
    return "".join(secrets.choice(ALPHABET) for _ in range(CODE_LEN))


def canonical_code(raw):
    """The code as typed (any case, spaces, dashes) -> 20 letters of [ALPHABET], or None."""
    c = "".join(ch for ch in (raw or "").upper() if ch not in " -\t")
    return c if len(c) == CODE_LEN and all(ch in ALPHABET for ch in c) else None


def shown_code(code):
    return "-".join(code[i:i + 4] for i in range(0, len(code), 4))


def check_ollama_url(url):
    """Only Ollama on this computer's loopback: the bridge never forwards the phone's data anywhere else."""
    u = urlsplit(url)
    if u.scheme != "http" or not u.hostname:
        raise ValueError("ollama must be an http:// address")
    host = u.hostname
    try:
        loop = ipaddress.ip_address(host).is_loopback
    except ValueError:
        loop = host == "localhost"
    if not loop:
        raise ValueError("ollama must be on 127.0.0.1 (this computer only)")
    return host, u.port or 11434


# ----------------------------------------------------------------------------------------------------------------
# a self-signed certificate in pure Python (RSA-2048, sha256WithRSAEncryption)

_SMALL_PRIMES = [p for p in range(3, 2000) if all(p % q for q in range(2, int(p ** 0.5) + 1))]


def _probable_prime(n, rounds=40):
    if n < 2:
        return False
    for p in _SMALL_PRIMES:
        if n % p == 0:
            return n == p
    d, r = n - 1, 0
    while d % 2 == 0:
        d //= 2
        r += 1
    for _ in range(rounds):
        a = secrets.randbelow(n - 3) + 2
        x = pow(a, d, n)
        if x in (1, n - 1):
            continue
        for _ in range(r - 1):
            x = pow(x, 2, n)
            if x == n - 1:
                break
        else:
            return False
    return True


def _prime(bits):
    while True:
        c = secrets.randbits(bits) | (1 << (bits - 1)) | (1 << (bits - 2)) | 1
        if _probable_prime(c):
            return c


def rsa_key(bits=2048, e=65537):
    while True:
        p, q = _prime(bits // 2), _prime(bits // 2)
        if p == q:
            continue
        phi = (p - 1) * (q - 1)
        if phi % e == 0:
            continue
        n = p * q
        if n.bit_length() != bits:
            continue
        d = pow(e, -1, phi)
        return {"n": n, "e": e, "d": d, "p": p, "q": q}


def _len(n):
    if n < 0x80:
        return bytes([n])
    b = n.to_bytes((n.bit_length() + 7) // 8, "big")
    return bytes([0x80 | len(b)]) + b


def _tlv(tag, body):
    return bytes([tag]) + _len(len(body)) + body


def _int(v):
    b = v.to_bytes(max(1, (v.bit_length() + 8) // 8), "big")  # a leading zero keeps it positive
    return _tlv(0x02, b)


def _seq(*parts):
    return _tlv(0x30, b"".join(parts))


def _oid(dotted):
    nums = [int(x) for x in dotted.split(".")]
    out = bytes([40 * nums[0] + nums[1]])
    for n in nums[2:]:
        chunk = [n & 0x7F]
        n >>= 7
        while n:
            chunk.append(0x80 | (n & 0x7F))
            n >>= 7
        out += bytes(reversed(chunk))
    return _tlv(0x06, out)


def _time(t):
    if t.year < 2050:
        return _tlv(0x17, t.strftime("%y%m%d%H%M%SZ").encode())
    return _tlv(0x18, t.strftime("%Y%m%d%H%M%SZ").encode())


_SHA256_RSA = _seq(_oid("1.2.840.113549.1.1.11"), b"\x05\x00")
_SHA256_DIGEST_INFO = bytes.fromhex("3031300d060960864801650304020105000420")


def _sign(key, data):
    k = (key["n"].bit_length() + 7) // 8
    t = _SHA256_DIGEST_INFO + hashlib.sha256(data).digest()
    em = b"\x00\x01" + b"\xff" * (k - len(t) - 3) + b"\x00" + t
    return pow(int.from_bytes(em, "big"), key["d"], key["n"]).to_bytes(k, "big")


def self_signed(key, name="GOLOS PC", years=20):
    """DER of a self-signed X.509 v3 certificate for [key] (basicConstraints CA:FALSE)."""
    rdn = _seq(_tlv(0x31, _seq(_oid("2.5.4.3"), _tlv(0x0C, name.encode()))))
    now = dt.datetime.now(dt.timezone.utc).replace(microsecond=0) - dt.timedelta(days=1)
    spki = _seq(
        _seq(_oid("1.2.840.113549.1.1.1"), b"\x05\x00"),
        _tlv(0x03, b"\x00" + _seq(_int(key["n"]), _int(key["e"]))),
    )
    basic = _seq(_oid("2.5.29.19"), _tlv(0x01, b"\xff"), _tlv(0x04, _seq()))
    tbs = _seq(
        _tlv(0xA0, _int(2)),
        _int(secrets.randbits(63) | 1),
        _SHA256_RSA,
        rdn,
        _seq(_time(now), _time(now.replace(year=now.year + years))),
        rdn,
        spki,
        _tlv(0xA3, _seq(basic)),
    )
    return _seq(tbs, _SHA256_RSA, _tlv(0x03, b"\x00" + _sign(key, tbs)))


def _pem(label, der):
    b = base64.b64encode(der).decode()
    return f"-----BEGIN {label}-----\n" + "\n".join(b[i:i + 64] for i in range(0, len(b), 64)) + f"\n-----END {label}-----\n"


def key_pem(key):
    n, e, d, p, q = key["n"], key["e"], key["d"], key["p"], key["q"]
    der = _seq(_int(0), _int(n), _int(e), _int(d), _int(p), _int(q), _int(d % (p - 1)), _int(d % (q - 1)), _int(pow(q, -1, p)))
    return _pem("RSA PRIVATE KEY", der)


def cert_files(d):
    return os.path.join(d, "cert.pem"), os.path.join(d, "key.pem")


def make_certificate(d):
    key = rsa_key()
    der = self_signed(key)
    cert, keyf = cert_files(d)
    _write_private(keyf, key_pem(key))
    _write_private(cert, _pem("CERTIFICATE", der))
    return fingerprint(der)


def fingerprint(der):
    return hashlib.sha256(der).hexdigest()


def cert_fingerprint(d):
    with open(cert_files(d)[0], encoding="ascii") as f:
        return fingerprint(ssl.PEM_cert_to_DER_cert(f.read()))


def pair_proof(code, nonce, fp):
    return hmac.new(code.encode("ascii"), PAIR_LABEL + nonce.encode("ascii") + b"|" + fp.lower().encode("ascii"), hashlib.sha256).hexdigest()


# ----------------------------------------------------------------------------------------------------------------
# addresses

def allowed_client(ip):
    """Loopback or a private (home network) address; never a public one."""
    try:
        a = ipaddress.ip_address(ip)
    except ValueError:
        return False
    if isinstance(a, ipaddress.IPv6Address) and a.ipv4_mapped:
        a = a.ipv4_mapped
    if a.is_loopback or a.is_link_local:
        return True
    if isinstance(a, ipaddress.IPv4Address):
        return any(a in ipaddress.ip_network(n) for n in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
    return a in ipaddress.ip_network("fc00::/7")


def lan_addresses():
    found = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))  # no packet leaves: it only picks the outgoing interface
        found.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        found += socket.gethostbyname_ex(socket.gethostname())[2]
    except OSError:
        pass
    out = []
    for ip in found:
        if ip not in out and allowed_client(ip) and not ipaddress.ip_address(ip).is_loopback:
            out.append(ip)
    return out


# ----------------------------------------------------------------------------------------------------------------
# the server

class Bridge(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, addr, cfg, d, ctx=None, quiet=False):
        self.cfg, self.dir, self.quiet = cfg, d, quiet
        self.code = canonical_code(cfg["code"]) or ""
        self.upstream = check_ollama_url(cfg["ollama"])
        if ctx is None:
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            ctx.minimum_version = ssl.TLSVersion.TLSv1_2
            ctx.load_cert_chain(*cert_files(d))
        self.ctx = ctx
        self.fp = cert_fingerprint(d)
        self.fails = {}
        self.lock = threading.Lock()
        super().__init__(addr, Handler)

    def finish_request(self, request, client_address):
        # The TLS handshake runs in the connection's own thread: a slow caller holds up nobody else.
        request.settimeout(30)
        try:
            tls = self.ctx.wrap_socket(request, server_side=True)
        except (ssl.SSLError, OSError):
            return
        try:
            super().finish_request(tls, client_address)
        finally:
            try:
                tls.unwrap()  # close_notify: the TLS session ends cleanly for the phone
            except (ssl.SSLError, OSError, ValueError):
                pass
            try:
                tls.close()
            except OSError:
                pass

    def handle_error(self, request, client_address):
        if not self.quiet:
            print(f"{now()} {client_address[0]} connection error: {sys.exc_info()[1]!r}", flush=True)

    # wrong codes: a caller that keeps guessing is held off for a while
    def blocked(self, ip):
        with self.lock:
            until = self.fails.get(ip, (0, 0.0, 0.0))[2]
            return time.monotonic() < until

    def failed(self, ip):
        with self.lock:
            n, first, until = self.fails.get(ip, (0, time.monotonic(), 0.0))
            t = time.monotonic()
            if t - first > FAIL_WINDOW:
                n, first = 0, t
            n += 1
            if n >= FAIL_LIMIT:
                until, n, first = t + FAIL_BLOCK, 0, t
            self.fails[ip] = (n, first, until)


def now():
    return dt.datetime.now().strftime("%H:%M:%S")


class Handler(BaseHTTPRequestHandler):
    server_version = "golos-bridge/" + VERSION
    sys_version = ""
    # HTTP/1.1 framing (Content-Length, or chunks for a stream) and one request per connection ("Connection: close"):
    # every body ends on its own, never only by the connection closing.
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # the standard log line carries the path only; bodies are never logged
        if not self.server.quiet:
            print(f"{now()} {self.client_address[0]} {fmt % args}", flush=True)

    def do_GET(self):
        self.route("GET")

    def do_POST(self):
        self.route("POST")

    def do_PUT(self):
        self.route("PUT")

    def do_DELETE(self):
        self.route("DELETE")

    def reply(self, status, obj, extra=None):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.close_connection = True
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        # Read once, before any answer: a reply over an unread body would reset the connection.
        if self._body is None:
            try:
                n = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                n = -1
            if n < 0 or n > MAX_BODY:
                self.close_connection = True
                raise ValueError("body too large")
            self._body = self.rfile.read(n) if n else b""
        return self._body

    def authorized(self):
        auth = self.headers.get("Authorization") or ""
        given = canonical_code(auth[7:]) if auth.lower().startswith("bearer ") else None
        return bool(self.server.code) and given is not None and hmac.compare_digest(given, self.server.code)

    def route(self, method):
        self._body = None
        ip = self.client_address[0]
        if not allowed_client(ip):
            return self.reply(403, {"error": "only the home network may use GOLOS PC"})
        path = urlsplit(self.path).path
        try:
            self.body()
            if method == "POST" and path == "/golos/pair":
                return self.pair()
            if self.server.blocked(ip):
                return self.reply(429, {"error": "too many wrong codes, wait a minute"}, {"Retry-After": "60"})
            if not self.authorized():
                self.server.failed(ip)
                return self.reply(401, {"error": "wrong or missing pairing code"}, {"WWW-Authenticate": "Bearer"})
            if method == "GET" and path == "/golos/health":
                return self.health()
            if (method, path) in ROUTES:
                return self.forward(method, path)
            return self.reply(404, {"error": "not here"})
        except ValueError as e:
            return self.reply(400, {"error": str(e)})

    def pair(self):
        try:
            nonce = json.loads(self.body() or b"{}").get("nonce", "")
        except (ValueError, AttributeError):
            nonce = ""
        if not isinstance(nonce, str) or not (16 <= len(nonce) <= 128) or not nonce.isalnum():
            return self.reply(400, {"error": "nonce: 16-128 letters or digits"})
        return self.reply(200, {
            "golos": "pc", "bridge": VERSION, "proof": pair_proof(self.server.code, nonce, self.server.fp),
            "model": self.server.cfg.get("model", DEFAULT_MODEL),
        })

    def upstream_json(self, method, path, body=None):
        host, port = self.server.upstream
        c = http.client.HTTPConnection(host, port, timeout=10)
        try:
            c.request(method, path, body=body, headers={"Content-Type": "application/json"} if body else {})
            r = c.getresponse()
            return r.status, json.loads(r.read() or b"{}")
        finally:
            c.close()

    def health(self):
        out = {"ok": True, "golos": "pc", "bridge": VERSION, "model": self.server.cfg.get("model", DEFAULT_MODEL)}
        try:
            _, v = self.upstream_json("GET", "/api/version")
            out["ollama"] = v.get("version")
            _, tags = self.upstream_json("GET", "/api/tags")
            out["models"] = [m.get("name") for m in tags.get("models", []) if m.get("name")]
        except (OSError, ValueError, http.client.HTTPException):
            out["ok"], out["ollama"], out["models"] = False, None, []
            out["error"] = "Ollama is not running on this computer"
        return self.reply(200, out)

    def forward(self, method, path):
        data = self.body() if method == "POST" else None
        host, port = self.server.upstream
        c = http.client.HTTPConnection(host, port, timeout=UPSTREAM_TIMEOUT)
        try:
            try:
                headers = {"Content-Type": self.headers.get("Content-Type") or "application/json", "Accept": self.headers.get("Accept") or "*/*"}
                c.request(method, path, body=data, headers=headers)
                r = c.getresponse()
            except (OSError, http.client.HTTPException):
                return self.reply(502, {"error": "Ollama is not running on this computer"})
            self.send_response(r.status)
            self.send_header("Content-Type", r.getheader("Content-Type") or "application/json")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Transfer-Encoding", "chunked")
            self.send_header("Connection", "close")
            self.close_connection = True
            self.end_headers()
            while True:
                chunk = r.read1(65536) if hasattr(r, "read1") else r.read(4096)
                if not chunk:
                    break
                self.wfile.write(b"%x\r\n%s\r\n" % (len(chunk), chunk))
                self.wfile.flush()
            self.wfile.write(b"0\r\n\r\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, ssl.SSLError):
            pass  # the phone went away (stopped the task): the upstream call ends with the connection
        finally:
            c.close()


# ----------------------------------------------------------------------------------------------------------------
# commands

def cmd_init(d, args):
    cfg = load_config(d)
    if cfg and not args.force:
        changed = False
        if args.model and args.model != cfg.get("model"):
            cfg["model"], changed = args.model, True
        if args.port and args.port != cfg.get("port"):
            cfg["port"], changed = args.port, True
        if changed:
            save_config(d, cfg)
        if not os.path.isfile(cert_files(d)[0]):
            make_certificate(d)
        print("GOLOS PC: already set up" + (" (settings updated)" if changed else ""))
        return 0
    os.makedirs(d, exist_ok=True)
    cfg = {"code": new_code(), "port": args.port or DEFAULT_PORT, "model": args.model or DEFAULT_MODEL, "ollama": DEFAULT_OLLAMA}
    save_config(d, cfg)
    make_certificate(d)
    print("GOLOS PC: code and certificate created in " + d)
    return 0


def cmd_new_code(d, _args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    cfg["code"] = new_code()
    save_config(d, cfg)
    print("GOLOS PC: new pairing code. Pair the phone again.")
    return cmd_show(d, _args)


def not_set_up(d):
    print(f"GOLOS PC is not set up ({d}): run  golos_bridge.py init", file=sys.stderr)
    return 2


def pairing_text(cfg, addresses):
    port = cfg["port"]
    lines = ["", "=" * 58, "  ГОЛОС ПК — данные для телефона", "  (ГОЛОС → Настройки → AI → Мой компьютер)", "=" * 58]
    if addresses:
        for ip in addresses:
            lines.append(f"  Адрес компьютера:  {ip}:{port}")
    else:
        lines.append("  Адрес компьютера:  не найден — подключите компьютер к Wi-Fi")
    lines += [f"  Код спаривания:    {shown_code(canonical_code(cfg['code']) or cfg['code'])}",
              f"  Модель:            {cfg.get('model', DEFAULT_MODEL)}", "=" * 58,
              "  Код никому не показывайте. Новый код: golos-pc.bat new-code", ""]
    return "\n".join(lines)


def cmd_show(d, args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    if getattr(args, "json", False):
        print(json.dumps({"addresses": lan_addresses(), "port": cfg["port"], "code": shown_code(cfg["code"]),
                          "model": cfg.get("model"), "fingerprint": cert_fingerprint(d)}, ensure_ascii=False))
    else:
        print(pairing_text(cfg, lan_addresses()))
    return 0


def cmd_serve(d, args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    if not os.path.isfile(cert_files(d)[0]):
        make_certificate(d)
    bind = args.bind or "0.0.0.0"
    port = args.port or cfg["port"]
    srv = Bridge((bind, port), cfg, d, quiet=args.quiet)
    if not args.quiet:
        print(pairing_text(cfg, lan_addresses()))
        try:
            host, oport = srv.upstream
            c = http.client.HTTPConnection(host, oport, timeout=3)
            c.request("GET", "/api/version")
            print("  Ollama: " + json.loads(c.getresponse().read()).get("version", "?"))
        except (OSError, ValueError, http.client.HTTPException):
            print("  ВНИМАНИЕ: Ollama не отвечает на 127.0.0.1:11434 — запустите Ollama.")
        print(f"  Мост слушает {bind}:{port}. Не закрывайте это окно, пока пользуетесь ГОЛОС ПК.\n", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()
    return 0


def main(argv=None):
    p = argparse.ArgumentParser(description="GOLOS PC bridge: the phone's paired gate to Ollama on this computer")
    p.add_argument("--config-dir", default=None)
    sub = p.add_subparsers(dest="cmd")
    i = sub.add_parser("init")
    i.add_argument("--model", default=None)
    i.add_argument("--port", type=int, default=None)
    i.add_argument("--force", action="store_true", help="a new code and certificate (phones must pair again)")
    s = sub.add_parser("show")
    s.add_argument("--json", action="store_true")
    sv = sub.add_parser("serve")
    sv.add_argument("--bind", default=None)
    sv.add_argument("--port", type=int, default=None)
    sv.add_argument("--quiet", action="store_true")
    sub.add_parser("new-code")
    args = p.parse_args(argv)
    d = config_dir(args.config_dir)
    cmd = args.cmd or "serve"
    if cmd == "serve" and not hasattr(args, "bind"):
        args.bind, args.port, args.quiet = None, None, False
    try:
        return {"init": cmd_init, "show": cmd_show, "serve": cmd_serve, "new-code": cmd_new_code}[cmd](d, args)
    except ValueError as e:
        print(f"GOLOS PC: {e}", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
