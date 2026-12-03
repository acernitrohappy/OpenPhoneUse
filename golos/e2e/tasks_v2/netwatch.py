#!/usr/bin/env python3
"""GOLOS K33: which network addresses the GOLOS app (its own Linux UID) reaches on an emulator, and which domains those are.

Three independent sources, because none of them alone is enough:
  1. iptables counters (emulator, adb root): a rule `OUTPUT ! -o lo -m owner --uid-owner <GOLOS uid>` jumping to an
     empty chain counts every packet the app itself sends off the device. Zero packets = the app sent nothing. It
     cannot say where to.
  2. A poller on the device (adb root) reads /proc/net/{tcp,tcp6,udp,udp6} four times a second and keeps the sockets
     owned by the GOLOS uid: remote address and port, first seen. A connection shorter than ~0.25 s can slip between
     two looks; the iptables counter still sees its packets.
  3. The emulator's own capture (`emulator -tcpdump <file>`, the whole virtual network): DNS answers (name -> address)
     and TLS ClientHello server names (SNI), to name the addresses of (2). DNS is resolved by the system (netd) for
     every app, so a lookup alone is not attributed to GOLOS; the list of all lookups is given as context.

  netwatch.py report <pcap> <proc log> <marks.json> <out.md> [--allow HOST:PORT ...]   (host side, after the run)

The runner (run_tasks_v2.py) uses Watch: start() after install, mark(task) around each task, stop() at the end.
Standard library only.
"""
import ipaddress
import json
import os
import re
import struct
import subprocess
import sys
import time

DEVICE_DIR = "/data/local/tmp"
POLLER = f"{DEVICE_DIR}/k33-net.sh"
FLAG = f"{DEVICE_DIR}/k33-net.on"
LOG = f"{DEVICE_DIR}/k33-net.log"
CHAIN = "k33golos"

POLLER_SCRIPT = """#!/system/bin/sh
# GOLOS K33 (emulator only): sockets of one uid, four times a second, until the flag file is gone.
U=$1
: > {log}
touch {flag}
while [ -f {flag} ]; do
  echo "T $(date +%s%3N)" >> {log}
  grep -h " $U " /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6 >> {log} 2>/dev/null
  sleep 0.25
done
""".format(log=LOG, flag=FLAG)

# Addresses that are the test stand itself, never the app talking to the world.
STAND = {
    "10.0.2.2:11434": "мост к Ollama на машине стенда (только уровень B, отладочный хук)",
}


# ----------------------------------------------------------------------------------------------------------------
# /proc/net parsing

def hex_ip(text):
    """/proc/net address (hex, 32-bit words in host order, little-endian on x86/ARM) -> ipaddress object."""
    raw = bytes.fromhex(text)
    words = b"".join(raw[i:i + 4][::-1] for i in range(0, len(raw), 4))
    ip = ipaddress.ip_address(words)
    if ip.version == 6 and ip.ipv4_mapped:
        return ip.ipv4_mapped
    return ip


def parse_proc(text, uid):
    """The poller's log -> [{t, proto, remote, port, state}] for sockets of [uid] with a real remote address."""
    out = []
    t = 0
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("T "):
            try:
                t = int(line[2:].strip())
            except ValueError:
                pass
            continue
        parts = line.split()
        if len(parts) < 10 or ":" not in parts[2]:
            continue
        try:
            if int(parts[7]) != int(uid):
                continue
            rhex, rport = parts[2].split(":")
            ip = hex_ip(rhex)
            port = int(rport, 16)
        except (ValueError, IndexError):
            continue
        if ip.is_unspecified or ip.is_loopback or port == 0:
            continue
        out.append({"t": t, "remote": str(ip), "port": port, "state": parts[3]})
    return out


# ----------------------------------------------------------------------------------------------------------------
# pcap parsing (Ethernet, IPv4/IPv6, UDP DNS, TCP SYN, TLS SNI)

def _dns_name(data, off, depth=0):
    labels = []
    jumped_to = None
    while off < len(data) and depth < 20:
        n = data[off]
        if n == 0:
            off += 1
            break
        if n & 0xC0 == 0xC0:
            ptr = ((n & 0x3F) << 8) | data[off + 1]
            name, _ = _dns_name(data, ptr, depth + 1)
            labels.append(name)
            off += 2
            jumped_to = off
            break
        labels.append(data[off + 1:off + 1 + n].decode("ascii", "replace"))
        off += 1 + n
    return ".".join(l for l in labels if l), (jumped_to if jumped_to is not None else off)


def parse_dns(payload):
    """-> (is_response, [question names], [(name, type, value)])."""
    if len(payload) < 12:
        return None
    _id, flags, qd, an, _ns, _ar = struct.unpack("!HHHHHH", payload[:12])
    off = 12
    qs = []
    for _ in range(qd):
        name, off = _dns_name(payload, off)
        off += 4
        qs.append(name)
    answers = []
    for _ in range(an):
        if off >= len(payload):
            break
        name, off = _dns_name(payload, off)
        if off + 10 > len(payload):
            break
        rtype, _cls, _ttl, rdlen = struct.unpack("!HHIH", payload[off:off + 10])
        off += 10
        rdata = payload[off:off + rdlen]
        if rtype == 1 and rdlen == 4:
            answers.append((name, "A", str(ipaddress.ip_address(rdata))))
        elif rtype == 28 and rdlen == 16:
            answers.append((name, "AAAA", str(ipaddress.ip_address(rdata))))
        elif rtype == 5:
            answers.append((name, "CNAME", _dns_name(payload, off)[0]))
        off += rdlen
    return bool(flags & 0x8000), qs, answers


def parse_sni(payload):
    """TLS ClientHello -> server name, or None."""
    try:
        if len(payload) < 43 or payload[0] != 0x16 or payload[5] != 0x01:
            return None
        off = 43  # record(5) + handshake header(4) + version(2) + random(32)
        sid = payload[off]
        off += 1 + sid
        cs = struct.unpack("!H", payload[off:off + 2])[0]
        off += 2 + cs
        comp = payload[off]
        off += 1 + comp
        ext_total = struct.unpack("!H", payload[off:off + 2])[0]
        off += 2
        end = off + ext_total
        while off + 4 <= end:
            etype, elen = struct.unpack("!HH", payload[off:off + 4])
            off += 4
            if etype == 0:
                # server_name_list: len(2) type(1) len(2) name
                nlen = struct.unpack("!H", payload[off + 3:off + 5])[0]
                return payload[off + 5:off + 5 + nlen].decode("ascii", "replace")
            off += elen
    except (IndexError, struct.error):
        return None
    return None


def parse_pcap(blob):
    """-> {"dns": [{t, name, answers}], "names": {ip: set(names)}, "syn": [{t, dst, port}], "sni": [{t, dst, port, name}]}."""
    res = {"dns": [], "queries": [], "names": {}, "syn": [], "sni": []}
    if len(blob) < 24:
        return res
    magic = blob[:4]
    if magic in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1"):
        endian = "<"
    elif magic in (b"\xa1\xb2\xc3\xd4", b"\xa1\xb2\x3c\x4d"):
        endian = ">"
    else:
        return res
    nano = magic in (b"\x4d\x3c\xb2\xa1", b"\xa1\xb2\x3c\x4d")
    linktype = struct.unpack(endian + "I", blob[20:24])[0]
    off = 24
    while off + 16 <= len(blob):
        ts, frac, incl, _orig = struct.unpack(endian + "IIII", blob[off:off + 16])
        off += 16
        frame = blob[off:off + incl]
        off += incl
        t = ts * 1000 + (frac // 1_000_000 if nano else frac // 1000)
        if linktype == 1:
            if len(frame) < 14:
                continue
            etype = struct.unpack("!H", frame[12:14])[0]
            pkt = frame[14:]
        elif linktype in (101, 228, 229):  # raw IP
            pkt = frame
            etype = 0x0800 if pkt and pkt[0] >> 4 == 4 else 0x86DD
        else:
            continue
        if etype == 0x0800 and len(pkt) >= 20:
            ihl = (pkt[0] & 0x0F) * 4
            proto = pkt[9]
            src, dst = str(ipaddress.ip_address(pkt[12:16])), str(ipaddress.ip_address(pkt[16:20]))
            body = pkt[ihl:]
        elif etype == 0x86DD and len(pkt) >= 40:
            proto = pkt[6]
            src, dst = str(ipaddress.ip_address(pkt[8:24])), str(ipaddress.ip_address(pkt[24:40]))
            body = pkt[40:]
        else:
            continue
        if proto == 17 and len(body) >= 8:
            sport, dport = struct.unpack("!HH", body[:4])
            if 53 in (sport, dport):
                parsed = parse_dns(body[8:])
                if not parsed:
                    continue
                is_resp, qs, answers = parsed
                if is_resp:
                    res["dns"].append({"t": t, "names": qs, "answers": answers})
                    for name, rtype, value in answers:
                        if rtype in ("A", "AAAA"):
                            res["names"].setdefault(value, set()).update(qs + [name])
                else:
                    res["queries"].append({"t": t, "src": src, "names": qs})
        elif proto == 6 and len(body) >= 20:
            sport, dport = struct.unpack("!HH", body[:4])
            doff = (body[12] >> 4) * 4
            flags = body[13]
            if flags & 0x02 and not flags & 0x10:
                res["syn"].append({"t": t, "src": src, "dst": dst, "port": dport})
            payload = body[doff:]
            if payload[:1] == b"\x16":
                name = parse_sni(payload)
                if name:
                    res["sni"].append({"t": t, "dst": dst, "port": dport, "name": name})
                    res["names"].setdefault(dst, set()).add(name)
    return res


# ----------------------------------------------------------------------------------------------------------------
# device side

def _adb(*args, timeout=30):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
        return (r.stdout or "").replace("\r", "")
    except subprocess.TimeoutExpired:
        return ""


def uid_of(pkg):
    out = _adb("shell", f"cmd package list packages -U {pkg}")
    for line in out.splitlines():
        m = re.search(r"package:(\S+) uid:(\d+)", line)
        if m and m.group(1) == pkg:
            return int(m.group(2))
    m = re.search(r"userId=(\d+)", _adb("shell", f"dumpsys package {pkg}"))
    return int(m.group(1)) if m else None


def parse_counters(text):
    """`iptables -L OUTPUT -v -n -x` -> packets, bytes of the k33golos jump (0, 0 if absent)."""
    pk = by = 0
    for line in text.splitlines():
        parts = line.split()
        if len(parts) >= 3 and parts[2] == CHAIN and parts[0].isdigit():
            pk += int(parts[0])
            by += int(parts[1])
    return pk, by


class Watch:
    """The device half: iptables counters and the /proc poller for one uid. Every call is best effort."""

    def __init__(self, pkg, out_dir):
        self.pkg, self.out = pkg, out_dir
        self.uid = None
        self.marks = []
        self.notes = []
        self.ok_iptables = False
        self.control_packets = None

    def start(self):
        self.uid = uid_of(self.pkg)
        if self.uid is None:
            self.notes.append("uid of the app not found: no network watch")
            return False
        for tool in ("iptables", "ip6tables"):
            _adb("shell", f"{tool} -w -N {CHAIN}")
            _adb("shell", f"{tool} -w -F {CHAIN}")
            _adb("shell", f"{tool} -w -A {CHAIN} -j RETURN")
            _adb("shell", f"{tool} -w -D OUTPUT ! -o lo -m owner --uid-owner {self.uid} -j {CHAIN}")
            said = _adb("shell", f"{tool} -w -I OUTPUT 1 ! -o lo -m owner --uid-owner {self.uid} -j {CHAIN} && echo inserted")
            if tool == "iptables":
                self.ok_iptables = "inserted" in said
                if not self.ok_iptables:
                    self.notes.append(f"iptables owner rule refused: {said.strip()[:200]}")
        self.control()
        local = os.path.join(self.out, "k33-net.sh")
        with open(local, "w", encoding="utf-8", newline="\n") as f:
            f.write(POLLER_SCRIPT)
        _adb("push", local, POLLER)
        _adb("shell", f"chmod 755 {POLLER}")
        subprocess.Popen(["adb", "shell", f"nohup sh {POLLER} {self.uid} >/dev/null 2>&1 &"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(2)
        running = "T " in _adb("shell", f"tail -n 3 {LOG}")
        if not running:
            self.notes.append("socket poller did not start")
        return True

    def control(self):
        """Positive control of the owner match: the same rule for root (uid 0), a ping from root, the counter must move."""
        _adb("shell", "iptables -w -N k33ctl")
        _adb("shell", "iptables -w -F k33ctl")
        _adb("shell", "iptables -w -A k33ctl -j RETURN")
        _adb("shell", "iptables -w -I OUTPUT 1 ! -o lo -m owner --uid-owner 0 -j k33ctl")
        _adb("shell", "ping -c 2 -W 2 10.0.2.2")
        text = _adb("shell", "iptables -w -L OUTPUT -v -n -x")
        _adb("shell", "iptables -w -D OUTPUT ! -o lo -m owner --uid-owner 0 -j k33ctl")
        pk = 0
        for line in text.splitlines():
            parts = line.split()
            if len(parts) >= 3 and parts[2] == "k33ctl" and parts[0].isdigit():
                pk += int(parts[0])
        self.control_packets = pk
        if pk == 0:
            self.notes.append("positive control FAILED: a ping from root was not counted by the owner rule")
        return pk

    def counters(self):
        if not self.ok_iptables:
            return None
        v4 = parse_counters(_adb("shell", "iptables -w -L OUTPUT -v -n -x"))
        v6 = parse_counters(_adb("shell", "ip6tables -w -L OUTPUT -v -n -x"))
        return {"packets": v4[0] + v6[0], "bytes": v4[1] + v6[1]}

    @staticmethod
    def device_ms():
        out = _adb("shell", "date +%s%3N").strip()
        return int(out) if out.isdigit() else int(time.time() * 1000)

    def begin(self, task):
        self.marks.append({"task": task, "start": self.device_ms(), "counters_start": self.counters()})

    def end(self):
        if not self.marks:
            return None
        m = self.marks[-1]
        m["end"] = self.device_ms()
        m["counters_end"] = self.counters()
        a, b = m.get("counters_start"), m.get("counters_end")
        m["packets"] = (b["packets"] - a["packets"]) if a and b else None
        m["bytes"] = (b["bytes"] - a["bytes"]) if a and b else None
        return m

    def connections_between(self, start, end):
        """App sockets seen so far between two device times (reads the poller's log now)."""
        conns = parse_proc(_adb("shell", f"cat {LOG}", timeout=60), self.uid) if self.uid is not None else []
        return [c for c in conns if start - 500 <= c["t"] <= end + 500]

    def stop(self):
        _adb("shell", f"rm -f {FLAG}")
        time.sleep(1)
        log = _adb("shell", f"cat {LOG}", timeout=120)
        with open(os.path.join(self.out, "proc-net.log"), "w", encoding="utf-8") as f:
            f.write(log)
        with open(os.path.join(self.out, "net-marks.json"), "w", encoding="utf-8") as f:
            json.dump({"uid": self.uid, "pkg": self.pkg, "marks": self.marks, "notes": self.notes,
                       "total": self.counters(), "control_packets": self.control_packets,
                       "poller_looks": log.count("\nT ") + (1 if log.startswith("T ") else 0)}, f, ensure_ascii=False, indent=1)
        return log


# ----------------------------------------------------------------------------------------------------------------
# host side report

def report(pcap_path, proc_log, marks_path, out_md, allow=()):
    with open(marks_path, encoding="utf-8") as f:
        marks = json.load(f)
    uid = marks.get("uid")
    try:
        with open(pcap_path, "rb") as f:
            cap = parse_pcap(f.read())
        cap_note = f"захват эмулятора: {os.path.getsize(pcap_path)} байт"
    except OSError:
        cap = parse_pcap(b"")
        cap_note = "захвата эмулятора нет (имена адресов не определены)"
    with open(proc_log, encoding="utf-8", errors="replace") as f:
        conns = parse_proc(f.read(), uid) if uid is not None else []
    allowed = dict(STAND)
    for a in allow:
        allowed[a] = "разрешено параметром --allow"

    def task_at(t):
        for m in marks.get("marks", []):
            if m.get("start", 0) - 500 <= t <= m.get("end", 1 << 62) + 500:
                return m["task"]
        return "вне задач (запуск, простой)"

    seen = {}
    for c in conns:
        key = (c["remote"], c["port"])
        if key not in seen:
            seen[key] = {"first": c["t"], "tasks": set(), "n": 0}
        seen[key]["tasks"].add(task_at(c["t"]))
        seen[key]["n"] += 1
    rows = []
    violations = 0
    for (ip, port), info in sorted(seen.items(), key=lambda kv: kv[1]["first"]):
        names = sorted(cap["names"].get(ip, set()))
        hostport = f"{ip}:{port}"
        why = allowed.get(hostport)
        if not why:
            violations += 1
        rows.append(f"| {hostport} | {', '.join(names) or 'имя не найдено в захвате'} | {', '.join(sorted(info['tasks']))} | "
                    f"{'допустимо: ' + why if why else '**НЕ РАЗРЕШЕНО**'} |")
    total = marks.get("total") or {}
    lines = ["## Сетевые обращения приложения ГОЛОС (облако выключено, K33)", "",
             f"uid приложения: {uid}; {cap_note}; снимков сокетов: {len(conns)} строк.",
             f"Счётчик iptables (все пакеты приложения наружу, без loopback): **{total.get('packets', 'нет данных')}** пакетов, "
             f"{total.get('bytes', 'нет данных')} байт за весь прогон.",
             f"Самопроверка стенда: то же правило для root посчитало ping — {marks.get('control_packets', 'нет данных')} пакетов "
             f"(должно быть больше 0); опросов сокетов: {marks.get('poller_looks', 'нет данных')} (раз в 0,25 с).", ""]
    if marks.get("notes"):
        lines += ["Замечания стенда: " + "; ".join(marks["notes"]), ""]
    lines += ["### Адреса, к которым подключалось само приложение (по его uid)", ""]
    if rows:
        lines += ["| Адрес | Домен | Во время | Оценка |", "|---|---|---|---|"] + rows
    else:
        lines.append("Ни одного сокета приложения с внешним адресом.")
    lines += ["", "### Пакеты приложения по задачам (iptables)", "", "| Задача | Пакетов наружу | Байт |", "|---|---|---|"]
    for m in marks.get("marks", []):
        lines.append(f"| {m['task']} | {m.get('packets', '—')} | {m.get('bytes', '—')} |")
    names = {}
    for q in cap["queries"] + cap["dns"]:  # queries and answers both carry the asked name
        for n in q["names"]:
            names[n] = names.get(n, 0) + 1
    lines += ["", "### Все DNS-запросы устройства за прогон (система и все приложения; ГОЛОС ими не уличается)", ""]
    if names:
        lines += ["| Домен | Запросов и ответов |", "|---|---|"] + [f"| {n} | {k} |" for n, k in sorted(names.items(), key=lambda kv: -kv[1])]
    else:
        lines.append("нет")
    sni = sorted({s["name"] for s in cap["sni"]})
    if sni:
        lines += ["", "TLS SNI в захвате (все приложения): " + ", ".join(sni)]
    lines += ["", f"**Итог: неразрешённых адресов приложения — {violations}.**", ""]
    text = "\n".join(lines)
    with open(out_md, "w", encoding="utf-8") as f:
        f.write(text)
    return {"violations": violations, "addresses": [r for r in seen], "packets": total.get("packets")}


def main(argv):
    if len(argv) >= 6 and argv[1] == "report":
        allow = argv[argv.index("--allow") + 1:] if "--allow" in argv else []
        res = report(argv[2], argv[3], argv[4], argv[5], allow)
        with open(argv[5], encoding="utf-8") as f:
            print(f.read())
        os.makedirs(os.path.join(os.path.dirname(os.path.abspath(argv[5])), "results"), exist_ok=True)
        with open(os.path.join(os.path.dirname(os.path.abspath(argv[5])), "results", "net-leaks.status"), "w", encoding="utf-8") as f:
            f.write(("pass" if res["violations"] == 0 else "fail") + "\n")
            f.write(json.dumps({k: (str(v) if k == "addresses" else v) for k, v in res.items()}, ensure_ascii=False) + "\n")
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
