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
  * GOLOS K80, "a trusted personal computer": the phone may send this computer its screens without a card, so the
    bridge must not become a hidden cloud. Its only outgoing connection is Ollama on loopback (an IP literal, no name
    lookup), and Ollama's cloud models (ollama.com runs them: "gpt-oss:120b-cloud", "glm-4.6:cloud", any model
    whose /api/show names a remote host) are refused unless the owner starts the bridge with --allow-cloud-models.

    python golos_bridge.py init [--model qwen3:8b] [--port 11500]   make the code and the certificate (once)
    python golos_bridge.py show                                      print the computer's address and the code
    python golos_bridge.py serve [--allow-cloud-models]              run the bridge (the window stays open)
    python golos_bridge.py new-code                                  a new code: every paired phone must pair again
    python golos_bridge.py qr [--no-open]                            K79: the pairing QR (console + pair.html in the browser)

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
import re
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
    """Only Ollama on this computer's loopback: the bridge never forwards the phone's data anywhere else.

    K80: the answer is always an IP literal ("localhost" becomes 127.0.0.1), so no name lookup (a hosts file, a DNS
    server) can point the bridge at another machine."""
    u = urlsplit(url)
    if u.scheme != "http" or not u.hostname:
        raise ValueError("ollama must be an http:// address")
    host = u.hostname
    if host.lower() == "localhost":
        host = "127.0.0.1"
    try:
        loop = ipaddress.ip_address(host).is_loopback
    except ValueError:
        loop = False
    if not loop:
        raise ValueError("ollama must be on 127.0.0.1 (this computer only)")
    return host, u.port or 11434


def is_loopback_address(host):
    """K80: whether [host] is a loopback IP literal (the only kind of address the bridge connects to)."""
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


# K80: Ollama's cloud models run on ollama.com, not here: "gpt-oss:120b-cloud", "qwen3-coder:480b-cloud", "glm-4.6:cloud".
_CLOUD_NAME = re.compile(r"(?:^|[:\-])cloud$")


def is_cloud_model_name(name):
    """Whether the model's name marks one of Ollama's cloud models (its tag is "cloud" or ends in "-cloud")."""
    if not isinstance(name, str):
        return False
    n = name.strip().lower()
    base, _, tag = n.partition(":")
    return bool(_CLOUD_NAME.search(tag)) or bool(_CLOUD_NAME.search(base))


def is_cloud_show(info):
    """Whether Ollama's /api/show answer describes a model run elsewhere (it names a remote host or model)."""
    return isinstance(info, dict) and bool(info.get("remote_host") or info.get("remote_model"))


def has_images(req):
    """K83: whether an OpenAI-style chat request carries a picture (an image_url part, or Ollama's own "images")."""
    for m in req.get("messages") or []:
        if not isinstance(m, dict):
            continue
        if m.get("images"):
            return True
        content = m.get("content")
        if isinstance(content, list) and any(isinstance(p, dict) and p.get("type") in ("image_url", "image") for p in content):
            return True
    return False


def strip_images(req):
    """K83: the request without its pictures: each message keeps its text parts (joined), nothing else changes."""
    out = dict(req)
    msgs = []
    for m in req.get("messages") or []:
        if not isinstance(m, dict):
            msgs.append(m)
            continue
        m = dict(m)
        m.pop("images", None)
        content = m.get("content")
        if isinstance(content, list):
            texts = [p.get("text", "") for p in content if isinstance(p, dict) and p.get("type") == "text"]
            m["content"] = "\n".join(t for t in texts if t)
        msgs.append(m)
    out["messages"] = msgs
    return out


def cloud_refusal(model):
    return (f"Lucirion Voice PC: модель «{model}» — облачная (её выполняет не этот компьютер, а ollama.com). "
            "Мост не отправляет данные телефона в облако. Выберите локальную модель (например, ollama pull qwen2.5:7b) "
            "или, если вы осознанно этого хотите, запустите мост с флагом --allow-cloud-models.")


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
# GOLOS K79: a QR code in pure Python (ISO/IEC 18004: byte mode, error correction L or M, versions 1-40, the mask
# with the lowest penalty), so the phone scans the pairing link instead of the owner typing 20 letters.

_QR_ECL = {"L": 1, "M": 0}  # the two format bits of each level
_QR_ECC_PER_BLOCK = {
    "L": [-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30,
          30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
    "M": [-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28,
          28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28],
}
_QR_BLOCKS = {
    "L": [-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18,
          19, 19, 20, 21, 22, 24, 25],
    "M": [-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31,
          33, 35, 37, 38, 40, 43, 45, 47, 49],
}


def _qr_raw_modules(ver):
    """Modules left for data and error correction once the function patterns are drawn."""
    n = (16 * ver + 128) * ver + 64
    if ver >= 2:
        align = ver // 7 + 2
        n -= (25 * align - 10) * align - 55
        if ver >= 7:
            n -= 36
    return n


def _qr_data_codewords(ver, ecl):
    return _qr_raw_modules(ver) // 8 - _QR_ECC_PER_BLOCK[ecl][ver] * _QR_BLOCKS[ecl][ver]


def _gf_mul(x, y):
    """Multiplication in GF(2^8) modulo x^8 + x^4 + x^3 + x^2 + 1."""
    z = 0
    for i in reversed(range(8)):
        z = (z << 1) ^ ((z >> 7) * 0x11D)
        z ^= ((y >> i) & 1) * x
    return z


def _rs_divisor(degree):
    out = [0] * (degree - 1) + [1]
    root = 1
    for _ in range(degree):
        for j in range(degree):
            out[j] = _gf_mul(out[j], root)
            if j + 1 < degree:
                out[j] ^= out[j + 1]
        root = _gf_mul(root, 0x02)
    return out


def rs_remainder(data, degree):
    """The [degree] Reed-Solomon error correction codewords of [data] (as QR codes use them)."""
    div = _rs_divisor(degree)
    out = [0] * degree
    for b in data:
        factor = b ^ out.pop(0)
        out.append(0)
        for i, coef in enumerate(div):
            out[i] ^= _gf_mul(coef, factor)
    return out


def qr_alignment_positions(ver):
    if ver == 1:
        return []
    size = ver * 4 + 17
    align = ver // 7 + 2
    step = (ver * 8 + align * 3 + 5) // (align * 4 - 4) * 2
    return [6] + sorted(size - 7 - i * step for i in range(align - 1))


def _qr_codewords(data, ver, ecl):
    """Byte-mode segment, terminator, padding, then error correction and interleaving."""
    bits = []

    def put(value, n):
        bits.extend((value >> i) & 1 for i in reversed(range(n)))

    put(0b0100, 4)
    put(len(data), 8 if ver <= 9 else 16)
    for b in data:
        put(b, 8)
    capacity = _qr_data_codewords(ver, ecl) * 8
    put(0, min(4, capacity - len(bits)))
    put(0, -len(bits) % 8)
    pad = 0xEC
    while len(bits) < capacity:
        put(pad, 8)
        pad ^= 0xEC ^ 0x11
    words = [int("".join(map(str, bits[i:i + 8])), 2) for i in range(0, len(bits), 8)]

    nblocks, ecc_len = _QR_BLOCKS[ecl][ver], _QR_ECC_PER_BLOCK[ecl][ver]
    raw = _qr_raw_modules(ver) // 8
    nshort = nblocks - raw % nblocks
    short_len = raw // nblocks
    blocks, k = [], 0
    for i in range(nblocks):
        dat = words[k:k + short_len - ecc_len + (0 if i < nshort else 1)]
        k += len(dat)
        ecc = rs_remainder(dat, ecc_len)
        if i < nshort:
            dat = dat + [0]
        blocks.append(dat + ecc)
    out = []
    for i in range(len(blocks[0])):
        for j, blk in enumerate(blocks):
            if i != short_len - ecc_len or j >= nshort:
                out.append(blk[i])
    return out


_QR_MASKS = [
    lambda x, y: (x + y) % 2 == 0,
    lambda x, y: y % 2 == 0,
    lambda x, y: x % 3 == 0,
    lambda x, y: (x + y) % 3 == 0,
    lambda x, y: (x // 3 + y // 2) % 2 == 0,
    lambda x, y: x * y % 2 + x * y % 3 == 0,
    lambda x, y: (x * y % 2 + x * y % 3) % 2 == 0,
    lambda x, y: ((x + y) % 2 + x * y % 3) % 2 == 0,
]


class QrCode:
    """modules[y][x] is True for a dark module. qr_encode() makes one."""

    def __init__(self, ver, ecl):
        self.version, self.ecl, self.size = ver, ecl, ver * 4 + 17
        n = self.size
        self.modules = [[False] * n for _ in range(n)]
        self.function = [[False] * n for _ in range(n)]
        self.mask = None

    def _set(self, x, y, dark):
        self.modules[y][x] = bool(dark)
        self.function[y][x] = True

    def _draw_function_patterns(self):
        n = self.size
        for i in range(n):
            self._set(6, i, i % 2 == 0)
            self._set(i, 6, i % 2 == 0)
        for cx, cy in ((3, 3), (n - 4, 3), (3, n - 4)):
            for dy in range(-4, 5):
                for dx in range(-4, 5):
                    x, y = cx + dx, cy + dy
                    if 0 <= x < n and 0 <= y < n:
                        dist = max(abs(dx), abs(dy))
                        self._set(x, y, dist not in (2, 4))
        pos = qr_alignment_positions(self.version)
        last = len(pos) - 1
        for i, ax in enumerate(pos):
            for j, ay in enumerate(pos):
                if (i, j) in ((0, 0), (0, last), (last, 0)):
                    continue
                for dy in range(-2, 3):
                    for dx in range(-2, 3):
                        self._set(ax + dx, ay + dy, max(abs(dx), abs(dy)) != 1)
        self._draw_format(0)
        if self.version >= 7:
            rem = self.version
            for _ in range(12):
                rem = (rem << 1) ^ ((rem >> 11) * 0x1F25)
            bits = self.version << 12 | rem
            for i in range(18):
                bit = (bits >> i) & 1
                a, b = n - 11 + i % 3, i // 3
                self._set(a, b, bit)
                self._set(b, a, bit)

    def _draw_format(self, mask):
        data = _QR_ECL[self.ecl] << 3 | mask
        rem = data
        for _ in range(10):
            rem = (rem << 1) ^ ((rem >> 9) * 0x537)
        bits = (data << 10 | rem) ^ 0x5412
        n = self.size
        bit = lambda i: (bits >> i) & 1  # noqa: E731
        for i in range(6):
            self._set(8, i, bit(i))
        self._set(8, 7, bit(6))
        self._set(8, 8, bit(7))
        self._set(7, 8, bit(8))
        for i in range(9, 15):
            self._set(14 - i, 8, bit(i))
        for i in range(8):
            self._set(n - 1 - i, 8, bit(i))
        for i in range(8, 15):
            self._set(8, n - 15 + i, bit(i))
        self._set(8, n - 8, True)  # the dark module

    def _draw_codewords(self, words):
        n, i, total = self.size, 0, len(words) * 8
        right = n - 1
        while right >= 1:
            if right == 6:
                right = 5
            for vert in range(n):
                for j in range(2):
                    x = right - j
                    upward = ((right + 1) & 2) == 0
                    y = n - 1 - vert if upward else vert
                    if not self.function[y][x] and i < total:
                        self.modules[y][x] = bool((words[i >> 3] >> (7 - (i & 7))) & 1)
                        i += 1
            right -= 2

    def _apply_mask(self, mask):
        f = _QR_MASKS[mask]
        for y in range(self.size):
            for x in range(self.size):
                if not self.function[y][x] and f(x, y):
                    self.modules[y][x] = not self.modules[y][x]

    def penalty(self):
        n, m, score = self.size, self.modules, 0

        def runs(line):
            s, color, length, history = 0, False, 0, [0] * 7

            def add(run):
                if history[0] == 0:
                    run += n  # the light border before the first run
                history.insert(0, run)
                del history[7:]

            def finder_like():
                k = history[1]
                core = k > 0 and history[2] == history[4] == history[5] == k and history[3] == k * 3
                return (core and history[0] >= k * 4 and history[6] >= k) + (core and history[6] >= k * 4 and history[0] >= k)

            for c in line:
                if c == color:
                    length += 1
                    if length == 5:
                        s += 3
                    elif length > 5:
                        s += 1
                else:
                    add(length)
                    if not color:
                        s += finder_like() * 40
                    color, length = c, 1
            if color:
                add(length)
                length = 0
            add(length + n)
            return s + finder_like() * 40

        for y in range(n):
            score += runs(m[y])
        for x in range(n):
            score += runs([m[y][x] for y in range(n)])
        for y in range(n - 1):
            for x in range(n - 1):
                if m[y][x] == m[y][x + 1] == m[y + 1][x] == m[y + 1][x + 1]:
                    score += 3
        dark = sum(c for row in m for c in row)
        total = n * n
        score += ((abs(dark * 20 - total * 10) + total - 1) // total - 1) * 10
        return score


def qr_encode(text, ecl="M", version=None, mask=None):
    """[text] (UTF-8 bytes) as a QR code: the smallest version that holds it, unless [version] is given."""
    if ecl not in _QR_ECL:
        raise ValueError("error correction: L or M")
    data = text.encode("utf-8") if isinstance(text, str) else bytes(text)
    fits = lambda v: 4 + (8 if v <= 9 else 16) + 8 * len(data) <= _qr_data_codewords(v, ecl) * 8  # noqa: E731
    if version is None:
        version = next((v for v in range(1, 41) if fits(v)), None)
        if version is None:
            raise ValueError("too long for a QR code")
    elif not (1 <= version <= 40 and fits(version)):
        raise ValueError(f"does not fit version {version}")
    qr = QrCode(version, ecl)
    qr._draw_function_patterns()
    qr._draw_codewords(_qr_codewords(data, version, ecl))
    if mask is None:
        best = None
        for k in range(8):
            qr._apply_mask(k)
            qr._draw_format(k)
            p = qr.penalty()
            if best is None or p < best[0]:
                best = (p, k)
            qr._apply_mask(k)  # XOR again: undone
        mask = best[1]
    qr._apply_mask(mask)
    qr._draw_format(mask)
    qr.mask = mask
    return qr


def qr_text(qr, border=4):
    """The code for a console: two rows per line with ▀ ▄ █. Light modules are drawn (a console is dark), so the
    dark modules are the console's own background; the phone also reads it inverted."""
    n = qr.size
    dark = lambda x, y: 0 <= x < n and 0 <= y < n and qr.modules[y][x]  # noqa: E731
    lines = []
    for y in range(-border, n + border, 2):
        row = []
        for x in range(-border, n + border):
            top, bottom = not dark(x, y), not dark(x, y + 1) if y + 1 < n + border else False
            row.append("█" if top and bottom else "▀" if top else "▄" if bottom else " ")
        lines.append("".join(row))
    return "\n".join(lines)


def qr_svg(qr, border=4, scale=8):
    n = qr.size + 2 * border
    runs = []
    for y, row in enumerate(qr.modules):
        x = 0
        while x < qr.size:
            if row[x]:
                start = x
                while x < qr.size and row[x]:
                    x += 1
                runs.append(f"M{start + border},{y + border}h{x - start}v1h-{x - start}z")
            else:
                x += 1
    path = "".join(runs)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n} {n}" width="{n * scale}" height="{n * scale}" '
            f'shape-rendering="crispEdges"><rect width="{n}" height="{n}" fill="#fff"/><path d="{path}" fill="#000"/></svg>')


# ----------------------------------------------------------------------------------------------------------------
# GOLOS K79: the pairing link the QR code carries. The phone fills the address and the code from it and checks that
# the computer shows the certificate named here (a stand-in on the Wi-Fi shows another one).

PAIR_SCHEME = "golos-pc"
PAIR_LINK_VERSION = "1"
PAIR_PAGE = "pair.html"
PAIR_PAGE_TTL = 10 * 60  # seconds: the page with the code is deleted after this, or once a phone has paired


def pair_link(addresses, port, code, fp):
    """golos-pc://pair?a=IP:PORT&a=...&c=<20 letters>&fp=<sha256 hex>&v=1 (only ASCII that needs no escaping)."""
    c = canonical_code(code)
    if not c:
        raise ValueError("not a pairing code")
    fp = (fp or "").lower()
    if len(fp) != 64 or any(ch not in "0123456789abcdef" for ch in fp):
        raise ValueError("not a certificate sha256")
    parts = [f"a={ip}:{int(port)}" if ":" not in ip else f"a=[{ip}]:{int(port)}" for ip in addresses]
    return f"{PAIR_SCHEME}://pair?" + "&".join(parts + [f"c={c}", f"fp={fp}", f"v={PAIR_LINK_VERSION}"])


def pair_page_path(d):
    return os.path.join(d, PAIR_PAGE)


def _html(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def pair_page(link, addresses, port, made=None):
    """The page with the QR code: no scripts from elsewhere, nothing loaded; it hides itself after PAIR_PAGE_TTL."""
    made = time.time() if made is None else made
    until = int((made + PAIR_PAGE_TTL) * 1000)
    shown = ", ".join(f"{ip}:{port}" for ip in addresses) or "не найден — подключите компьютер к Wi-Fi"
    return f"""<!DOCTYPE html>
<html lang="ru"><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:">
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex">
<title>Lucirion Voice PC — спаривание</title>
<style>
body{{font-family:Segoe UI,Arial,sans-serif;background:#f4f4f4;color:#111;margin:0;padding:24px;text-align:center}}
.card{{background:#fff;max-width:560px;margin:0 auto;padding:24px;border-radius:16px;box-shadow:0 2px 12px #0002}}
.warn{{color:#a00;font-weight:600}} .qr svg{{width:100%;max-width:420px;height:auto}}
code{{display:block;word-break:break-all;background:#eee;padding:10px;border-radius:8px;font-size:13px;text-align:left}}
button{{font-size:16px;padding:10px 18px;margin:8px;border-radius:10px;border:1px solid #888;background:#fff;cursor:pointer}}
</style></head><body><div class="card" id="card">
<h1>Lucirion Voice PC</h1>
<p>На телефоне: Lucirion Voice → Настройки → AI → «Мой компьютер» → <b>Сканировать QR</b>.</p>
<div class="qr">{qr_svg(qr_encode(link, "M"))}</div>
<p>Адрес компьютера: {_html(shown)}</p>
<p class="warn">Никому не показывайте этот QR-код и ссылку: в них код спаривания.<br>
Страница удалится сама после спаривания или через 10 минут.</p>
<details><summary>Без камеры: ссылка для телефона</summary>
<p>Перешлите её себе (например, в «Избранное» Telegram) и нажмите на телефоне,
или вставьте в Lucirion Voice → «Мой компьютер» → «Вставить строку спаривания».</p>
<code id="link">{_html(link)}</code>
<button id="copy" type="button">Копировать ссылку</button></details>
</div>
<script>
var until={until};
function gone(){{document.getElementById("card").innerHTML="<h1>Lucirion Voice PC</h1><p>Срок QR-кода истёк. Новый: <b>golos-pc.bat qr</b></p>";}}
if(Date.now()>until){{gone();}}else{{setTimeout(gone,until-Date.now());}}
var b=document.getElementById("copy");
if(b){{b.onclick=function(){{var t=document.getElementById("link").textContent;
if(navigator.clipboard){{navigator.clipboard.writeText(t).then(function(){{b.textContent="Скопировано";}});}}}};}}
</script></body></html>
"""


def write_pair_page(d, link, addresses, port):
    path = pair_page_path(d)
    _write_private(path, pair_page(link, addresses, port))
    return path


def remove_pair_page(d, older_than=None):
    """Deletes pair.html (only if older than [older_than] seconds, when given). True if it was there and is gone."""
    path = pair_page_path(d)
    try:
        if older_than is not None and time.time() - os.path.getmtime(path) < older_than:
            return False
        os.remove(path)
        return True
    except OSError:
        return False


def pair_page_made(d):
    try:
        return os.path.getmtime(pair_page_path(d))
    except OSError:
        return None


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
        # K80: Ollama's cloud models only with the owner's explicit flag (serve --allow-cloud-models).
        self.allow_cloud = bool(cfg.get("allow_cloud_models", False))
        self.cloud_seen = {}  # model -> whether /api/show called it remote
        self.vision_seen = {}  # K83: model -> whether /api/show lists "vision"
        if ctx is None:
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            ctx.minimum_version = ssl.TLSVersion.TLSv1_2
            ctx.load_cert_chain(*cert_files(d))
        self.ctx = ctx
        self.fp = cert_fingerprint(d)
        self.fails = {}
        self.lock = threading.Lock()
        self.paired = {}  # K79: caller -> when it last asked /golos/pair (the page with the code goes once it is in)
        super().__init__(addr, Handler)

    def pairing_asked(self, ip):
        with self.lock:
            self.paired[ip] = time.time()

    def came_in(self, ip):
        """An authorized request: if this caller paired after pair.html was made, the page has done its job."""
        made = pair_page_made(self.dir)
        with self.lock:
            asked = self.paired.pop(ip, None)
        if made is not None and asked is not None and asked >= made and remove_pair_page(self.dir):
            if not self.quiet:
                print(f"{now()} Телефон спарился: страница с QR-кодом удалена.", flush=True)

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
            return self.reply(403, {"error": "only the home network may use Lucirion Voice PC"})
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
            self.server.came_in(ip)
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
        self.server.pairing_asked(self.client_address[0])
        return self.reply(200, {
            "golos": "pc", "bridge": VERSION, "proof": pair_proof(self.server.code, nonce, self.server.fp),
            "model": self.server.cfg.get("model", DEFAULT_MODEL),
        })

    def upstream_json(self, method, path, body=None):
        host, port = self.server.upstream
        if not is_loopback_address(host):
            raise OSError("the bridge talks to Ollama on loopback only")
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
            names = [m.get("name") for m in tags.get("models", []) if m.get("name")]
            # K80: cloud models are not offered to the phone unless the owner allowed them.
            cloud = [n for n in names if is_cloud_model_name(n)]
            out["models"] = names if self.server.allow_cloud else [n for n in names if n not in cloud]
            if cloud and not self.server.allow_cloud:
                out["cloud_models_refused"] = cloud
        except (OSError, ValueError, http.client.HTTPException):
            out["ok"], out["ollama"], out["models"] = False, None, []
            out["error"] = "Ollama is not running on this computer"
        return self.reply(200, out)

    def cloud_model(self, data):
        """K80: the cloud model a chat request names, or None. By name, then by Ollama's own /api/show (cached)."""
        try:
            model = json.loads(data or b"{}").get("model")
        except (ValueError, AttributeError):
            return None
        if not isinstance(model, str) or not model:
            return None
        if is_cloud_model_name(model):
            return model
        with self.server.lock:
            known = self.server.cloud_seen.get(model)
        if known is None:
            try:
                status, info = self.upstream_json("POST", "/api/show", json.dumps({"model": model}).encode())
                known = status == 200 and is_cloud_show(info)
            except (OSError, ValueError, http.client.HTTPException):
                return None  # Ollama is down: the request itself gets the 502
            if status == 200:
                with self.server.lock:
                    self.server.cloud_seen[model] = known
        return model if known else None

    def sees_images(self, model):
        """K83: whether Ollama says [model] reads pictures (/api/show "capabilities" has "vision"); cached. Unknown: True."""
        with self.server.lock:
            known = self.server.vision_seen.get(model)
        if known is not None:
            return known
        try:
            status, info = self.upstream_json("POST", "/api/show", json.dumps({"model": model}).encode())
        except (OSError, ValueError, http.client.HTTPException):
            return True
        if status != 200 or not isinstance(info, dict):
            return True
        caps = info.get("capabilities")
        known = not isinstance(caps, list) or "vision" in caps
        with self.server.lock:
            self.server.vision_seen[model] = known
        return known

    def forward(self, method, path):
        data = self.body() if method == "POST" else None
        if path == "/v1/chat/completions" and not self.server.allow_cloud:
            cloud = self.cloud_model(data)
            if cloud:
                return self.reply(403, {"error": cloud_refusal(cloud), "cloud_model": cloud})
        if path == "/v1/chat/completions" and data:
            # K83: a text-only model (qwen2.5:7b) answers a picture of the screen with "model does not support
            # multimodal requests" and the whole step fails. The phone sends the screen as text too: keep that.
            try:
                req = json.loads(data)
                model = req.get("model") if isinstance(req, dict) else None
                if isinstance(model, str) and model and has_images(req) and not self.sees_images(model):
                    data = json.dumps(strip_images(req)).encode()
            except (ValueError, AttributeError):
                pass
        host, port = self.server.upstream
        if not is_loopback_address(host):
            raise OSError("the bridge talks to Ollama on loopback only")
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
        print("Lucirion Voice PC: already set up" + (" (settings updated)" if changed else ""))
        return 0
    os.makedirs(d, exist_ok=True)
    remove_pair_page(d)
    cfg = {"code": new_code(), "port": args.port or DEFAULT_PORT, "model": args.model or DEFAULT_MODEL, "ollama": DEFAULT_OLLAMA}
    save_config(d, cfg)
    make_certificate(d)
    print("Lucirion Voice PC: code and certificate created in " + d)
    return 0


def cmd_new_code(d, _args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    cfg["code"] = new_code()
    save_config(d, cfg)
    remove_pair_page(d)  # K79: the old page carries the old code
    print("Lucirion Voice PC: new pairing code. Pair the phone again.")
    return cmd_show(d, _args)


def not_set_up(d):
    print(f"Lucirion Voice PC is not set up ({d}): run  golos_bridge.py init", file=sys.stderr)
    return 2


def pairing_text(cfg, addresses):
    port = cfg["port"]
    lines = ["", "=" * 58, "  Lucirion Voice PC — данные для телефона", "  (Lucirion Voice → Настройки → AI → Мой компьютер)", "=" * 58]
    if addresses:
        for ip in addresses:
            lines.append(f"  Адрес компьютера:  {ip}:{port}")
    else:
        lines.append("  Адрес компьютера:  не найден — подключите компьютер к Wi-Fi")
    lines += [f"  Код спаривания:    {shown_code(canonical_code(cfg['code']) or cfg['code'])}",
              f"  Модель:            {cfg.get('model', DEFAULT_MODEL)}", "=" * 58,
              "  Код никому не показывайте. Новый код: golos-pc.bat new-code",
              "  Без переписывания: на телефоне «Сканировать QR»; QR в браузере: golos-pc.bat qr", ""]
    return "\n".join(lines)


def cmd_show(d, args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    if getattr(args, "json", False):
        addresses, fp = lan_addresses(), cert_fingerprint(d)
        print(json.dumps({"addresses": addresses, "port": cfg["port"], "code": shown_code(cfg["code"]),
                          "model": cfg.get("model"), "fingerprint": fp,
                          "link": pair_link(addresses, cfg["port"], cfg["code"], fp)}, ensure_ascii=False))
    else:
        print(pairing_text(cfg, lan_addresses()))
    return 0


def qr_block(cfg, d, addresses):
    """The pairing QR for the console, with its warning."""
    link = pair_link(addresses, cfg["port"], cfg["code"], cert_fingerprint(d))
    return "\n".join(["", "  QR-код для телефона (Lucirion Voice → «Мой компьютер» → «Сканировать QR»):", "",
                      qr_text(qr_encode(link, "M")), "",
                      "  Никому не показывайте этот QR-код: в нём код спаривания.",
                      "  Не читается с экрана? golos-pc.bat qr — тот же QR в браузере.", ""])


def open_page(path):
    try:
        if os.name == "nt":
            os.startfile(path)  # the default browser
        else:
            import webbrowser
            webbrowser.open("file://" + os.path.abspath(path))
        return True
    except (OSError, AttributeError):
        return False


def cmd_qr(d, args):
    """K79: the pairing QR in the console and as %APPDATA%\\GOLOS-PC\\pair.html (opened in the browser)."""
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    addresses = lan_addresses()
    if not addresses:
        print("Lucirion Voice PC: адрес компьютера не найден — подключите компьютер к Wi-Fi.", file=sys.stderr)
    link = pair_link(addresses, cfg["port"], cfg["code"], cert_fingerprint(d))
    if not args.no_console:
        print(qr_block(cfg, d, addresses))
    path = write_pair_page(d, link, addresses, cfg["port"])
    print(f"  Страница с QR-кодом: {path}")
    print("  Она удалится сама после спаривания или через 10 минут (пока открыто окно Lucirion Voice PC).", flush=True)
    if not args.no_open and not open_page(path):
        print("  Откройте её в браузере вручную.")
    return 0


def sweep_pair_page(d, stop, every=30.0):
    """The page with the code lives at most PAIR_PAGE_TTL, whether or not a phone paired."""
    while not stop.wait(every):
        remove_pair_page(d, older_than=PAIR_PAGE_TTL)


def cmd_serve(d, args):
    cfg = load_config(d)
    if not cfg:
        return not_set_up(d)
    if not os.path.isfile(cert_files(d)[0]):
        make_certificate(d)
    bind = args.bind or "0.0.0.0"
    port = args.port or cfg["port"]
    if getattr(args, "allow_cloud_models", False):
        cfg = dict(cfg, allow_cloud_models=True)
    srv = Bridge((bind, port), cfg, d, quiet=args.quiet)
    remove_pair_page(d, older_than=PAIR_PAGE_TTL)
    stop = threading.Event()
    threading.Thread(target=sweep_pair_page, args=(d, stop), daemon=True).start()
    if not args.quiet:
        addresses = lan_addresses()
        print(pairing_text(cfg, addresses))
        print(qr_block(cfg, d, addresses))
        try:
            host, oport = srv.upstream
            c = http.client.HTTPConnection(host, oport, timeout=3)
            c.request("GET", "/api/version")
            print("  Ollama: " + json.loads(c.getresponse().read()).get("version", "?"))
            if is_cloud_model_name(cfg.get("model")) and not srv.allow_cloud:
                print("  ВНИМАНИЕ: " + cloud_refusal(cfg.get("model")))
            if srv.allow_cloud:
                print("  ВНИМАНИЕ: облачные модели Ollama разрешены (--allow-cloud-models): данные телефона могут уйти на ollama.com.")
        except (OSError, ValueError, http.client.HTTPException):
            print("  ВНИМАНИЕ: Ollama не отвечает на 127.0.0.1:11434 — запустите Ollama.")
        print(f"  Мост слушает {bind}:{port}. Не закрывайте это окно, пока пользуетесь Lucirion Voice PC.\n", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        stop.set()
        srv.server_close()
    return 0


def main(argv=None):
    p = argparse.ArgumentParser(description="Lucirion Voice PC bridge: the phone's paired gate to Ollama on this computer")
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
    sv.add_argument("--allow-cloud-models", action="store_true",
                    help="K80: also Ollama's cloud models (they run on ollama.com, not on this computer); off by default")
    sub.add_parser("new-code")
    q = sub.add_parser("qr", help="the pairing QR code (console and pair.html in the browser)")
    q.add_argument("--no-open", action="store_true", help="do not open the browser")
    q.add_argument("--no-console", action="store_true", help="no QR in the console")
    args = p.parse_args(argv)
    d = config_dir(args.config_dir)
    cmd = args.cmd or "serve"
    if cmd == "serve" and not hasattr(args, "bind"):
        args.bind, args.port, args.quiet, args.allow_cloud_models = None, None, False, False
    try:
        return {"init": cmd_init, "show": cmd_show, "serve": cmd_serve, "new-code": cmd_new_code, "qr": cmd_qr}[cmd](d, args)
    except ValueError as e:
        print(f"Lucirion Voice PC: {e}", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
