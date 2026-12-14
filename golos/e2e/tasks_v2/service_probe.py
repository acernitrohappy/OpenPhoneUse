#!/usr/bin/env python3
"""GOLOS K33: what happens to the GOLOS accessibility service next to UiAutomation clients (emulator only, adb root).

  service_probe.py <out dir> [--probe-apk org.golos.k33.probe is installed]

Scenarios (each with a short scripted task that needs the service: open Settings, scroll five times):
  a   GOLOS alone, no automation tool
  b1  `uiautomator dump` (the stands' screen dump, flags 0) during the task
  b2  a UiAutomation client WITHOUT FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES held 12 s during the task (as Maestro,
      Appium, UiAutomator tests connect by default)
  b3  the same client WITH FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
  c   recovery: after b2 ended, how long until the service is bound again, and a task right after
  d   contrast: the app process is killed while the service is bound (what Android shows as a malfunctioning service)
Each sample reads: dumpsys accessibility (Bound / Enabled / Crashed services), the app's pid, the debug hook's
"service connected", the K28 crash journal (files/crash/*.txt) and the crash log buffer. Each scenario gets one of:
  ok                the service stayed connected, the task ran
  suspended         the system unbound the service for a while (process alive, no crash, still enabled), then bound
                    it again: events stop and the run ends «Служба спец. возможностей отключена»
  crash             the app process died or wrote a crash (pid changed, FATAL in the crash buffer, a new K28 entry,
                    or the service is listed in "Crashed services")
  connection error  enabled, but not bound again 30 s after the client left (0 new connections)
Writes <out>/SERVICE-PROBE.md and service-probe.json.
"""
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), "agent"))
sys.path.insert(0, HERE)

import agent_e2e as e2e  # noqa: E402

PKG = e2e.PKG
SERVICE = f"{PKG}/com.phoneuse.service.PhoneUseAccessibilityService"
PROBE = "org.golos.k33.probe/.Probe"
TASK = {"name": "probe-scroll", "steps": [
    {"calls": [{"name": "open_app", "args": {"package": "com.android.settings", "fresh": True}}]},
    {"repeat": 5, "delay_ms": 1500, "calls": [{"name": "scroll", "args": {"direction": "down"}}]},
    {"calls": [{"name": "finish", "args": {"summary": "Пролистал настройки пять раз."}}]},
]}


def section(text, name):
    """dumpsys accessibility: the text after "<name>:{" up to the next "... services:{" or "Client list"."""
    i = text.find(name + ":{")
    if i < 0:
        return ""
    rest = text[i + len(name) + 2:]
    ends = [j for j in (rest.find(" services:{"), rest.find("Client list")) if j >= 0]
    return rest[:min(ends)] if ends else rest[:400]


def state():
    acc = e2e.sh("dumpsys accessibility")
    bound = section(acc, "Bound services")
    enabled = section(acc, "Enabled services")
    crashed = section(acc, "Crashed services")
    e2e.hook("status")
    time.sleep(0.6)
    st = e2e.events_of(e2e.journal(), "status")
    return {
        "t": round(time.time(), 1),
        "pid": e2e.sh(f"pidof {PKG}").strip(),
        "bound": "Lucirion Voice" in bound or "ГОЛОС" in bound or "GOLOS" in bound or "golosai" in bound,
        "enabled": "com.golosai.app" in enabled,
        "crashed": "golosai" in crashed or "Lucirion Voice" in crashed or "ГОЛОС" in crashed,
        "hook_service": bool(st and st[-1].get("service")),
        "crash_files": len([l for l in e2e.sh(f"ls /data/data/{PKG}/files/crash").split() if l.endswith(".txt")]),
        "fatal": e2e.adb("logcat", "-d", "-b", "crash").count(f"Process: {PKG}"),
    }


def start_task(out, sid):
    sc = e2e.Scenario(out, sid, sid)
    ok = sc.start(("script", json.dumps(TASK, ensure_ascii=False)), "Пролистай настройки пять раз")
    return sc, ok


def end_task(sc):
    sc.wait_end(60)
    sc.finish()
    return (e2e.run_end(sc.events) or {}).get("reply", "")


def classify(before, during, after, reply):
    if any(s["pid"] != before["pid"] for s in during + after) or any(s["crashed"] for s in during + after) \
            or after[-1]["crash_files"] > before["crash_files"] or after[-1]["fatal"] > before["fatal"]:
        return "crash"
    unbound = [s for s in during if not s["bound"] or not s["hook_service"]]
    if unbound and after[-1]["bound"] and after[-1]["hook_service"]:
        return "suspended"
    if not after[-1]["bound"] and after[-1]["enabled"]:
        return "connection error"
    if "отключена" in (reply or ""):
        return "suspended"
    return "ok"


def wait_back(limit=30):
    t0 = time.time()
    samples = []
    while time.time() - t0 < limit:
        s = state()
        samples.append(s)
        if s["bound"] and s["hook_service"]:
            return round(time.time() - t0, 1), samples
        time.sleep(0.5)
    return None, samples


def scenario(out, sid, client=None):
    before = state()
    sc, ok = start_task(out, f"probe-{sid}")
    during, proc = [], None
    time.sleep(3)
    if client == "dump":
        for _ in range(3):
            e2e.sh("uiautomator dump /data/local/tmp/k33-probe.xml", timeout=60)
            during.append(state())
    elif client in ("flag0", "keep"):
        keep = "1" if client == "keep" else "0"
        proc = subprocess.Popen(["adb", "shell", f"am instrument -w -e keep {keep} -e hold 12 {PROBE}"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        for _ in range(8):
            time.sleep(1)
            during.append(state())
    else:
        for _ in range(3):
            time.sleep(1)
            during.append(state())
    reply = end_task(sc) if ok else "(the task did not start)"
    probe_out = ""
    if proc:
        try:
            probe_out = proc.communicate(timeout=60)[0].replace("\r", "")
        except subprocess.TimeoutExpired:
            proc.kill()
    back, after = wait_back()
    res = {"id": sid, "client": client or "none", "reply": reply, "before": before, "during": during, "after": after[-3:],
           "back_after_s": back, "probe": " ".join(probe_out.split())[:300], "outcome": classify(before, during, after, reply)}
    print(f"   {sid}: {res['outcome']}; reply {reply!r}; back after {back} s; during bound="
          f"{[s['bound'] for s in during]} hook={[s['hook_service'] for s in during]}; probe {res['probe'][:160]}", flush=True)
    return res


def kill_scenario():
    before = state()
    pid = before["pid"].split(" ")[0]
    if pid:
        e2e.sh(f"kill -9 {pid}")
    time.sleep(4)
    mid = state()
    acc = e2e.sh("dumpsys accessibility")
    back, after = wait_back(20)
    res = {"id": "d", "client": "kill -9 of the app process", "before": before, "during": [mid], "after": after[-3:],
           "back_after_s": back, "crashed_section": " ".join(section(acc, "Crashed services").split())[:200],
           "outcome": "crash", "reply": ""}
    print(f"   d: crashed listed={mid['crashed']} enabled={mid['enabled']} bound={mid['bound']} back after {back} s "
          f"crashed section: {res['crashed_section']!r}", flush=True)
    return res


def recover():
    e2e.sh(f"am force-stop {PKG}")
    e2e.sh("settings put secure enabled_accessibility_services ''")
    time.sleep(3)
    e2e.sh(f"am start -W -n {PKG}/com.phoneuse.ui.MainActivity")
    time.sleep(2)
    e2e.sh(f"settings put secure enabled_accessibility_services {SERVICE}")
    e2e.sh("settings put secure accessibility_enabled 1")
    return wait_back(40)[0]


def main(argv):
    out = argv[1] if len(argv) > 1 else "probe-out"
    os.makedirs(out, exist_ok=True)
    usage = e2e.sh("uiautomator help") + "\n" + e2e.sh("uiautomator dump --help")
    print("uiautomator usage on this image:\n" + usage[:1500], flush=True)
    probe = "package:" in e2e.sh("pm path org.golos.k33.probe")
    e2e.sh(f"am start -n {PKG}/com.phoneuse.ui.MainActivity")
    print(f"recovered at start in {recover()} s; probe installed: {probe}", flush=True)
    results = [scenario(out, "a")]
    results.append(scenario(out, "b1", "dump"))
    if probe:
        r = scenario(out, "b2", "flag0")
        results.append(r)
        c = scenario(out, "c")  # right after b2: a new task once the service is back
        c["id"], c["client"] = "c", "after b2 ended"
        c["back_after_s"] = r["back_after_s"]
        results.append(c)
        results.append(scenario(out, "b3", "keep"))
    results.append(kill_scenario())
    print(f"recovered after d in {recover()} s", flush=True)
    titles = {"a": "ГОЛОС без внешних инструментов", "b1": "uiautomator dump во время задачи (флаг не задаётся)",
              "b2": "UiAutomation без FLAG_DONT_SUPPRESS (как Maestro/Appium по умолчанию), 12 с",
              "b3": "UiAutomation с FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, 12 с",
              "c": "восстановление после b2: новая задача", "d": "контраст: процесс ГОЛОС убит (kill -9)"}
    rows = ["## Служба спец. возможностей рядом с UiAutomation (K33, эмулятор API 34)", "",
            "| Сценарий | Во время: служба привязана / хук видит службу | Процесс тот же | «Crashed services» | Журнал K28 / FATAL | Ответ задачи | Служба снова через | Исход |",
            "|---|---|---|---|---|---|---|---|"]
    for r in results:
        d = r["during"]
        bound = "/".join("да" if s["bound"] else "нет" for s in d)
        hook = "/".join("да" if s["hook_service"] else "нет" for s in d)
        same = "да" if all(s["pid"] == r["before"]["pid"] for s in d + r["after"]) else "нет"
        crashed = "да" if any(s["crashed"] for s in d + r["after"]) else "нет"
        journal = f"{r['before']['crash_files']}→{r['after'][-1]['crash_files']} / {r['before']['fatal']}→{r['after'][-1]['fatal']}"
        rows.append(f"| {r['id']}. {titles.get(r['id'], r['id'])} | {bound} / {hook} | {same} | {crashed} | {journal} | "
                    f"{(r.get('reply') or '—')[:70]} | {r.get('back_after_s')} с | **{r['outcome']}** |")
    text = "\n".join(rows) + "\n"
    with open(os.path.join(out, "SERVICE-PROBE.md"), "w", encoding="utf-8") as f:
        f.write(text)
    with open(os.path.join(out, "service-probe.json"), "w", encoding="utf-8") as f:
        json.dump({"uiautomator_usage": usage, "results": results}, f, ensure_ascii=False, indent=1)
    print(text, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
