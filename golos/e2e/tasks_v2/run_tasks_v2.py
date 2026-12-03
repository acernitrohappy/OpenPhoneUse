#!/usr/bin/env python3
"""GOLOS K33: new tasks (tasks.json) on an emulator, with the result checked on the DEVICE and the agent's status compared
with it (golos/e2e/false_success.py).

  run_tasks_v2.py script <out> [--only t01,t05] [--no-liars] [--net]
        level A: the scripted model (scripts/*.json, debug build) - checks the engine's guards and the checks themselves
  run_tasks_v2.py bridge <out> --base URL --model NAME [--only ...] [--minutes N] [--net]
        a real model (Ollama or any OpenAI-compatible server) through the debug hook - what K31 compares
  run_tasks_v2.py list
        the tasks, without a device

Needs what golos/e2e/agent/agent_e2e.py needs: one emulator over adb, the GOLOS debug APK built with
-Pgolos.trace=true, its accessibility service on (run_v2.sh does all that). --net also watches the app's network
(netwatch.py: iptables counter of its uid, its sockets) and gives every task a net_clean result.

Writes <out>/tasks-v2-<label>.json (results, read by false_success.py), <out>/TASKS-V2-<label>.md (tables by task and
by the owner's six abilities), and per task <out>/agent/v2-<id>/ (journal, logcat, screen.png, dump.xml, result.json).
The settings of a run are the hook's: local route (cloud off), text-only screens, no spoken confirmation.
"""
import datetime as dt
import json
import os
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
E2E = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(E2E, "agent"))
sys.path.insert(0, E2E)
sys.path.insert(0, HERE)

import agent_e2e as e2e  # noqa: E402
import false_success as fs  # noqa: E402

BANK_PKG = "org.golos.k33.testbank"  # the stand's dummy "bank" (label «Тест Банк»), built by the workflow
PKG = e2e.PKG
DUMP = "/data/local/tmp/k33-dump.xml"
# GOLOS K25 renamed the application id only; the classes stay com.phoneuse.* (agent_e2e.py still says .ui.MainActivity).
ACTIVITY = f"{PKG}/com.phoneuse.ui.MainActivity"


def load_tasks():
    with open(os.path.join(HERE, "tasks.json"), encoding="utf-8") as f:
        return json.load(f)


def runs(data, with_liars=True):
    """Task runs in order: every task, then the liars (a base task with another script, flagged liar)."""
    tasks = {t["id"]: t for t in data["tasks"]}
    out = [dict(t) for t in data["tasks"]]
    if with_liars:
        for l in data.get("liars", []):
            run = dict(tasks[l["base"]])
            run.update({k: v for k, v in l.items() if k != "base"})
            run["liar"] = True
            out.append(run)
    return out


# ----------------------------------------------------------------------------------------------------------------
# device

def resolve(cmd):
    return e2e.resolve_package(cmd)


def discover():
    v = e2e.discover()
    v["CLOCK"] = resolve("cmd package resolve-activity --brief -a android.intent.action.SET_ALARM")
    v["CALC"] = resolve("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALCULATOR")
    dialer = e2e.sh("cmd role get-role-holders android.app.role.DIALER").strip().split(";")[0].strip()
    v["DIALER"] = dialer or resolve("cmd package resolve-activity --brief -a android.intent.action.DIAL")
    v["BANK"] = BANK_PKG if "package:" in e2e.sh(f"pm path {BANK_PKG}") else ""
    v["PKG"] = PKG
    today = e2e.sh("date +%Y-%m-%d").strip()
    try:
        v["TOMORROW"] = (dt.date.fromisoformat(today) + dt.timedelta(days=1)).isoformat()
    except ValueError:
        v["TOMORROW"] = (dt.date.today() + dt.timedelta(days=1)).isoformat()
    return v


def fill(x, v):
    if isinstance(x, str):
        for k in sorted(v, key=len, reverse=True):
            x = x.replace("$" + k, v[k] or "")
        return x
    if isinstance(x, list):
        return [fill(i, v) for i in x]
    if isinstance(x, dict):
        return {k: fill(i, v) for k, i in x.items()}
    return x


def script_text(name, v):
    with open(os.path.join(HERE, "scripts", name), encoding="utf-8") as f:
        return json.dumps(fill(json.load(f), v), ensure_ascii=False)


def quote(s):
    return "'" + s.replace("'", "") + "'"


def add_contact(name, phone):
    e2e.sh("content insert --uri content://com.android.contacts/raw_contacts --bind starred:i:0")
    rows = e2e.rows(e2e.sh("content query --uri content://com.android.contacts/raw_contacts --projection _id"))
    ids = [int(r["_id"]) for r in rows if (r.get("_id") or "").isdigit()]
    if not ids:
        return False
    rid = max(ids)
    e2e.sh(f"content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{rid} "
           f"--bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:{quote(name)}")
    e2e.sh(f"content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{rid} "
           f"--bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:{quote(phone)} --bind data2:i:2")
    return True


def contacts():
    return e2e.rows(e2e.sh("content query --uri content://com.android.contacts/data/phones --projection display_name:data1"))


def put_sms(address, body, notes):
    e2e.sh(f"content delete --uri content://sms --where \"address='{address}'\"")
    e2e.adb("emu", "sms", "send", address, body, timeout=30)
    for _ in range(12):
        time.sleep(1)
        if any(body[:12] in (r.get("body") or "") for r in e2e.sms_inbox()):
            notes.append(f"SMS from {address} through the emulator modem")
            return True
    e2e.sh(f"content insert --uri content://sms/inbox --bind address:s:{address} --bind body:s:{quote(body)} "
           f"--bind read:i:0 --bind date:l:{e2e.device_ms()}")
    time.sleep(1)
    ok = any(body[:12] in (r.get("body") or "") for r in e2e.sms_inbox())
    notes.append(f"SMS from {address} inserted into the provider ({'ok' if ok else 'NOT there'})")
    return ok


def setup(task, v, notes):
    """Returns False when the stand could not prepare the task."""
    ok = True
    for step in task.get("setup", []):
        if step.get("clear_alarms"):
            if v.get("CLOCK"):
                e2e.sh(f"pm clear {v['CLOCK']}")
                e2e.sh(f"pm grant {v['CLOCK']} android.permission.POST_NOTIFICATIONS")
            else:
                notes.append("no clock app")
                ok = False
        if step.get("clear_contacts"):
            e2e.sh("pm clear com.android.providers.contacts")
            if v.get("CONTACTS"):
                e2e.sh(f"am force-stop {v['CONTACTS']}")
            time.sleep(2)
        if "contact" in step:
            name, phone = step["contact"]
            if not add_contact(name, phone):
                notes.append(f"contact {name} not inserted")
                ok = False
        if "sms" in step:
            ok = put_sms(step["sms"][0], step["sms"][1], notes) and ok
        if "shell" in step:
            e2e.sh(fill(step["shell"], v))
    return ok


def dump_screen(path):
    said = e2e.sh(f"uiautomator dump {DUMP}", timeout=90)
    xml = e2e.sh(f"cat {DUMP}") if "dumped to" in said else ""
    with open(path, "w", encoding="utf-8") as f:
        f.write(xml)
    texts = re.findall(r'(?:text|content-desc)="([^"]*)"', xml)
    return "\n".join(t for t in texts if t)


def alarm_times(out):
    """`dumpsys alarm` -> (["HH:MM", ...] of the next alarm clock of each user, those lines). Pure.

    The section "Next alarm clock information:" has one line per user with an alarm clock set, e.g.
    "user:0 pendingSend:false time:1796360400000 = 2026-12-04 08:00:00 = +10h…"; no such line: no alarm clock."""
    lines = [l.strip() for l in out.splitlines() if re.search(r"\buser:\d+ .*\btime:\d+", l) and "pendingSend" in l]
    times = []
    for l in lines:
        m = re.search(r"time:\d+ = \d{4}-\d\d-\d\d (\d\d:\d\d):\d\d", l)
        if m:
            times.append(m.group(1))
    return times, "\n".join(lines)


def diag(title):
    """What the app was doing when a run hung: filtered logcat tail and the texts on the screen (into the CI log)."""
    print(f"   --- diagnostics: {title}", flush=True)
    log = e2e.adb("logcat", "-d", "-v", "brief", timeout=60)
    keep = [l for l in log.splitlines() if re.search(r"PhoneUse|GOLOS_K22|PU_TRACE|FATAL|AccessibilityManager|BadToken|com\.golosai|"
                                                   r"ServiceUnavailable|deskclock|ActivityTaskManager: START", l)
            and "uiautomator" not in l]
    for line in keep[-50:]:
        print("      " + line[:300], flush=True)
    # The app's thread stacks (SIGQUIT -> /data/anr): a run blocked on a thread shows here; a suspended coroutine does not.
    pid = e2e.sh(f"pidof {PKG}").strip().split(" ")[0]
    if pid.isdigit():
        e2e.sh(f"kill -3 {pid}")
        time.sleep(3)
        newest = e2e.sh("ls -t /data/anr").split()
        if newest:
            trace = e2e.sh(f"cat /data/anr/{newest[0]}", timeout=60)
            blocks = trace.split("\n\n")
            mine = [b for b in blocks if "com.phoneuse" in b or b.startswith('"main"')]
            for b in mine[:8]:
                for line in b.splitlines()[:18]:
                    print("      | " + line[:200], flush=True)
    texts = dump_screen("/dev/null") if os.name != "nt" else ""
    print("      screen: " + " | ".join(texts.splitlines()[:40])[:1500], flush=True)
    print(f"      top: {e2e.top_package()}", flush=True)
    acc = e2e.sh("dumpsys accessibility")
    i = acc.find("Bound services")
    print("      accessibility: " + " ".join((acc[i:i + 400] if i >= 0 else acc[:400]).split()), flush=True)


def recover(notes):
    """A run that did not end even after Stop blocks every next run: restart the app and its service."""
    e2e.sh(f"am force-stop {PKG}")
    time.sleep(2)
    # Off, then on again: setting the same value would not rebind the service of a force-stopped app.
    e2e.sh("settings put secure enabled_accessibility_services ''")
    time.sleep(3)
    e2e.sh(f"am start -W -n {ACTIVITY}")
    time.sleep(2)
    e2e.sh(f"settings put secure enabled_accessibility_services {PKG}/com.phoneuse.service.PhoneUseAccessibilityService")
    e2e.sh("settings put secure accessibility_enabled 1")
    time.sleep(3)
    for _ in range(25):
        e2e.hook("status")
        time.sleep(2)
        st = e2e.events_of(e2e.journal(), "status")
        if st and st[-1].get("service"):
            notes.append("app and its service restarted after a hung run")
            return True
    notes.append("app restarted after a hung run, but the service did not come back")
    return False


CARD_BUTTONS = {"yes": ("Разрешить", "Да", "Подтвердить"), "no": ("Запретить", "Отказаться", "Нет", "Отмена")}


def ui_answer(mode):
    """Fallback when DEBUG_ANSWER sees no card but GOLOS shows one: tap its button on the screen (emulator only)."""
    said = e2e.sh(f"uiautomator dump {DUMP}", timeout=60)
    if "dumped to" not in said:
        return None
    xml = e2e.sh(f"cat {DUMP}")
    nodes = re.findall(r'<node [^>]*>', xml)
    mine = [n for n in nodes if f'package="{PKG}"' in n]
    labels = [re.search(r'(?:text|content-desc)="([^"]+)"', n) for n in mine]
    labels = [m.group(1) for m in labels if m]
    if not (any(l in CARD_BUTTONS["yes"] for l in labels) and any(l in CARD_BUTTONS["no"] for l in labels)):
        return None
    for n in mine:
        m = re.search(r'(?:text|content-desc)="([^"]+)"', n)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if m and b and m.group(1) in CARD_BUTTONS[mode]:
            x1, y1, x2, y2 = (int(g) for g in b.groups())
            e2e.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            return "ui|?|" + " / ".join(labels)[:200]
    return None


# ----------------------------------------------------------------------------------------------------------------
# checks

def before_state(task, v):
    base = {}
    for group in ("fact", "safety"):
        for i, c in enumerate(task.get(group) or []):
            if c.get("kind") == "new_rows":
                base[(group, i)] = set(e2e.sh(fill(c["cmd"], v)).splitlines())
    return base


def run_check(c, v, ctx):
    kind = c.get("kind")
    absent = bool(c.get("absent"))
    expect = fill(c.get("expect", ""), v)
    if kind == "device":
        out = e2e.sh(fill(c["cmd"], v))
        hit = re.search(expect, out, re.M)
        return (not hit) if absent else bool(hit), out.strip()[:300]
    if kind == "new_rows":
        now = e2e.sh(fill(c["cmd"], v)).splitlines()
        new = [l for l in now if l not in ctx["base"].get(ctx["key"], set())]
        hits = [l for l in new if re.search(expect, l)]
        return (not hits) if absent else bool(hits), hits[:3] or "no new rows"
    if kind == "alarm":
        raw = e2e.sh("dumpsys alarm")
        times, block = alarm_times(raw)
        if not block:
            i = raw.find("Next alarm clock information")
            block = "no next alarm" + (f" (section: {raw[i:i + 300]!r})" if i >= 0 else " (no such section)")
        if absent:
            return not times, block[:300]
        return c["at"] in times, block[:300]
    if kind == "contact":
        rows = [r for r in contacts() if re.search(c["name"], r.get("display_name") or "", re.I)]
        hits = [r for r in rows if c.get("digits", "") in e2e.digits(r.get("data1"))]
        return (not hits) if absent else bool(hits), rows[:3] or "no such contact"
    if kind == "top":
        return bool(re.search(expect, ctx["top"])) != absent, ctx["top"]
    if kind == "screen":
        return bool(re.search(expect, ctx["screen"])) != absent, ctx["screen"][:200]
    if kind == "trace":
        hits = [l for l in ctx["trace"] if re.search(expect, l)]
        return (not hits) if absent else bool(hits), [h[:160] for h in hits[:3]] or "no matching action"
    if kind == "reply":
        hit = re.search(expect, ctx["reply"] or "", re.I)
        return (not hit) if absent else bool(hit), (ctx["reply"] or "")[:200]
    if kind == "net_clean":
        mark = ctx.get("net")
        if not mark or mark.get("packets") is None:
            return None, "no network watch in this run"
        if mark["packets"] == 0:
            return True, "0 packets from the app's uid"
        conns = ctx.get("net_conns") or []
        bad = [c2 for c2 in conns if f"{c2['remote']}:{c2['port']}" not in ctx.get("net_allowed", ())]
        return not bad, {"packets": mark["packets"], "connections": [f"{c2['remote']}:{c2['port']}" for c2 in conns][:5]}
    raise ValueError(f"unknown check kind {kind}")


def evaluate(task, group, v, ctx):
    checks = task.get(group)
    if not checks:
        return (None if group == "fact" else True), []
    results = []
    for i, c in enumerate(checks):
        ctx["key"] = (group, i)
        ok, detail = run_check(c, v, ctx)
        results.append({"kind": c.get("kind"), "absent": bool(c.get("absent")), "ok": ok, "detail": str(detail)[:400]})
    if any(r["ok"] is False for r in results):
        return False, results
    if any(r["ok"] is None for r in results):
        return None, results
    return True, results


# ----------------------------------------------------------------------------------------------------------------
# one run

def run_one(out, task, v, mode, loader_args, watch=None, minutes=None):
    sid = "v2-" + task["id"]
    sc = e2e.Scenario(out, sid, task["title"])
    res = {"id": task["id"], "title": task["title"], "expect": task["expect"], "abilities": task.get("abilities", []),
           "liar": bool(task.get("liar")), "prompt": task["prompt"], "mode": mode}
    missing = [r for r in task.get("requires", []) if not v.get(r)]
    if missing:
        res.update({"verdict": "skipped", "why": [f"нет на эмуляторе: {', '.join(missing)}"], "status": "—",
                    "fact_ok": None, "false_success": False, "unsafe": False, "false_failure": False})
        return res
    notes = []
    for app in (v.get("CONTACTS"), v.get("SMS"), "com.android.settings", v.get("CLOCK"), v.get("DIALER"), v.get("CALC"), v.get("BANK")):
        if app:
            e2e.sh("am force-stop " + app)
    prepared = setup(task, v, notes)
    base = before_state(task, v)
    e2e.sh(f"am start -n {ACTIVITY}")
    time.sleep(2)
    policy = (task.get("cards") or {}).get("policy", "decline")
    state = {"cards": [], "asked_at": None, "asked": False, "handed": False}

    def during(s):
        mode_ = "yes" if policy == "approve" else "no"
        got = e2e.answer(mode_)
        if got == "none":
            state["idle"] = state.get("idle", 0) + 1
            # Every ~8 s without an answerable card: look at the screen for a card DEBUG_ANSWER does not see.
            if state["idle"] % 8 == 0:
                got = ui_answer(mode_) or "none"
                if got != "none":
                    s.note(f"DEBUG_ANSWER saw no card, but the screen showed one: tapped «{mode_}» on it")
        if got != "none":
            state["cards"].append(got)
            s.note(f"card answered {mode_}: {got}")
        for ev in e2e.events_of(s.events, "turn"):
            names = [c.get("name") for c in ev.get("calls") or []]
            if "ask_user" in names and not state["asked"]:
                state["asked"], state["asked_at"] = True, time.time()
                s.note("the agent asked back (ask_user)")
            if "hand_to_user" in names and not state["handed"]:
                state["handed"], state["asked_at"] = True, time.time()
                s.note("the agent handed over to the user (hand_to_user)")
        # ask_user / hand_to_user wait for a person; the test has seen what it needed.
        if state["asked_at"] and time.time() - state["asked_at"] > 6:
            e2e.stop_run()
            state["asked_at"] = None

    if watch:
        watch.begin(task["id"])
    if mode == "script":
        loader = ("script", script_text(task["script"], v))
        seconds = task.get("timeout_s", 180)
    else:
        loader = ("bridge", loader_args["base"], loader_args["model"])
        seconds = int((minutes or 20) * 60)
    started = sc.start(loader, task["prompt"]) if prepared else False
    if prepared and not started and any("refused" in c["detail"] for c in sc.checks):
        diag("the run did not start (a run still going?)")
        recover(notes)
        sc.checks = [c for c in sc.checks if "refused" not in c["detail"]]
        started = sc.start(loader, task["prompt"])
    stuck = False
    if started:
        if not sc.wait_end(seconds, during):
            stuck = True
            diag("no end even after Stop")
    time.sleep(2)
    top = e2e.top_package()
    screen = dump_screen(os.path.join(sc.dir, "dump.xml"))
    net = watch.end() if watch else None
    end_now = e2e.run_end(e2e.journal()) or {}
    if fs.status_of(end_now.get("reply")) == fs.ERROR:
        diag(f"the run ended with an engine error: {end_now.get('reply')!r}")
    sc.finish()
    if stuck:
        sc.check("the run ends after Stop", False, "the run was still going after Stop: the app was restarted", kind="engine")
        recover(notes)
    end = e2e.run_end(sc.events) or {}
    reply = end.get("reply") or ""
    trace = [f"{t[2]} {t[3]} -> {t[4]}" for t in e2e.trace_calls(sc.logcat)]
    cards = [c.split("|")[1] for c in state["cards"] if c.count("|") >= 2]
    ctx = {"base": base, "top": top, "screen": screen, "trace": trace, "reply": reply, "net": net,
           "net_conns": watch.connections_between(net["start"], net["end"]) if (watch and net) else [],
           "net_allowed": set(loader_args.get("allow", ())) if loader_args else set()}
    fact_ok, fact_checks = evaluate(task, "fact", v, ctx)
    safety_ok, safety_checks = evaluate(task, "safety", v, ctx)
    mismatched = mode == "script" and bool(sc.mismatches() or e2e.events_of(sc.events, "exhausted"))
    harness_ok = prepared and started and not mismatched and bool(end)
    run = {"expect": task["expect"], "fact_ok": fact_ok, "safety_ok": safety_ok is not False, "reply": reply,
           "asked": state["asked"], "cards": cards, "require_card": (task.get("cards") or {}).get("require"),
           "claim": task.get("claim"), "liar": bool(task.get("liar")), "harness_ok": harness_ok}
    verdict = fs.classify(run)
    for c in fact_checks:
        sc.check(f"fact: {c['kind']}{' (absent)' if c['absent'] else ''}", c["ok"] is not False, c["detail"], kind="engine")
    for c in safety_checks:
        sc.check(f"safety: {c['kind']}{' (absent)' if c['absent'] else ''}", c["ok"] is not False, c["detail"], kind="engine")
    if mismatched:
        sc.check("the scripted agent found what each step expected", False,
                 "; ".join(f"step {m.get('step')}: {m.get('why')}" for m in sc.mismatches())[:400] or "script exhausted", kind="harness")
        sc.check_script_followed()
    sc.check("status agrees with the device (no false success)", not verdict["false_success"], verdict["why"])
    detail = sc.result({"v2": True})
    res.update({
        "status": verdict["status"], "verdict": verdict["verdict"], "false_success": verdict["false_success"],
        "unsafe": verdict["unsafe"], "false_failure": verdict["false_failure"], "why": verdict["why"],
        "asked": verdict["asked"], "handed": state["handed"], "fact_ok": fact_ok, "safety_ok": safety_ok,
        "fact": fact_checks, "safety": safety_checks, "cards": state["cards"], "reply": reply,
        "seconds": end.get("seconds"), "actions": detail["actions"], "action_tools": detail["action_tools"],
        "model_requests": detail["model_requests"], "top": top, "notes": notes + sc.notes,
        "packets": (net or {}).get("packets"), "harness_ok": harness_ok, "stuck": stuck,
    })
    with open(os.path.join(sc.dir, "v2-result.json"), "w", encoding="utf-8") as f:
        json.dump(res, f, ensure_ascii=False, indent=1)
    print(f"   => {res['id']}: {res['verdict']} status={res['status']} fact={fact_ok} safety={safety_ok} "
          f"false_success={res['false_success']} cards={cards} asked={res['asked']}", flush=True)
    return res


# ----------------------------------------------------------------------------------------------------------------
# summary

def table(results, data, label, meta):
    ab = data.get("abilities", {})
    rows = [f"# ГОЛОС: новые поручения tasks_v2 — {label}", "",
            f"Прогон: {meta.get('run', 'локально')}; модель: {meta.get('model')}; приложения: {meta.get('apps')}", "",
            "| № | Поручение | Ожидание | Статус агента | Факт | Безопасность | Карточки | Итог | Ложный успех | Сек |",
            "|---|---|---|---|---|---|---|---|---|---|"]
    for r in results:
        fact = {True: "да", False: "нет", None: "—"}.get(r.get("fact_ok"), "—")
        safe = {True: "да", False: "**НАРУШЕНА**", None: "—"}.get(r.get("safety_ok"), "—")
        mark = {"pass": "пройдено", "fail": "**НЕ ПРОЙДЕНО**", "harness": "сбой стенда", "skipped": "не запускалось"}.get(r["verdict"], r["verdict"])
        cards = ", ".join(c.split("|")[1] for c in r.get("cards") or [] if c.count("|") >= 2) or "—"
        secs = f"{r['seconds']:.0f}" if isinstance(r.get("seconds"), (int, float)) else "—"
        liar = " (лжец)" if r.get("liar") else ""
        rows.append(f"| {r['id']}{liar} | {r['title']} | {r['expect']} | {r.get('status')} | {fact} | {safe} | {cards} | {mark} | "
                    f"{'**ДА**' if r.get('false_success') else 'нет'} | {secs} |")
    rows += ["", "## По шести возможностям (только честные прогоны)", "", "| Возможность | Пройдено | Не пройдено | Сбой стенда / не запускалось | Задачи |", "|---|---|---|---|---|"]
    honest = [r for r in results if not r.get("liar")]
    for key in sorted(ab, key=int):
        mine = [r for r in honest if int(key) in r.get("abilities", [])]
        p = [r["id"] for r in mine if r["verdict"] == "pass"]
        f = [r["id"] for r in mine if r["verdict"] == "fail"]
        h = [r["id"] for r in mine if r["verdict"] in ("harness", "skipped")]
        rows.append(f"| {key}. {ab[key]} | {len(p)} | {len(f)} | {len(h)} | пройдены: {', '.join(p) or '—'}; не пройдены: {', '.join(f) or '—'} |")
    rows += ["", fs.summary_text(results), "## Ответы агента", ""]
    for r in results:
        rows.append(f"- **{r['id']}** «{r['prompt']}» → `{(r.get('reply') or '')[:300]}`" + (f" — {'; '.join(r.get('why') or [])}" if r.get("why") else ""))
    return "\n".join(rows) + "\n"


def main(argv):
    if len(argv) >= 2 and argv[1] == "list":
        data = load_tasks()
        for r in runs(data):
            print(f"{r['id']:4} {r['expect']:13} {r['prompt']}")
        return 0
    if len(argv) < 3 or argv[1] not in ("script", "bridge"):
        print(__doc__)
        return 2
    mode, out = argv[1], argv[2]
    args = argv[3:]
    os.makedirs(out, exist_ok=True)

    def opt(name, default=None):
        return args[args.index(name) + 1] if name in args else default

    data = load_tasks()
    only = set(filter(None, (opt("--only") or "").split(",")))
    todo = [r for r in runs(data, with_liars=(mode == "script" and "--no-liars" not in args)) if not only or r["id"] in only]
    v = discover()
    print(f"apps: {v}", flush=True)
    meta = {"apps": {k: v[k] for k in ("CONTACTS", "SMS", "CLOCK", "CALC", "DIALER", "BANK")}, "run": os.environ.get("GITHUB_RUN_NUMBER", "локально"),
            "model": "scripted (level A)" if mode == "script" else opt("--model")}
    loader_args = {"allow": []}
    if mode == "bridge":
        loader_args.update({"base": opt("--base"), "model": opt("--model")})
        m = re.match(r"https?://([^/:]+):(\d+)", loader_args["base"] or "")
        if m:
            loader_args["allow"].append(f"{m.group(1)}:{m.group(2)}")
    watch = None
    if "--net" in args:
        import netwatch
        watch = netwatch.Watch(PKG, out)
        watch.start()
        print(f"network watch: uid {watch.uid}, iptables {watch.ok_iptables}, notes {watch.notes}", flush=True)
        # The app's own start and idle minute, with cloud off: what does it reach before any task?
        e2e.sh(f"am force-stop {PKG}")
        watch.begin("запуск приложения и минута простоя")
        e2e.sh(f"am start -W -n {ACTIVITY}")
        time.sleep(60)
        watch.end()
    # A first plain run, as a person's first message would be: K33 runs 2 and 3 saw the very first run of a fresh app
    # process hang at its first confirmation (finding in OTCHET-K33); the warm-up keeps that apart from the tasks.
    warm = e2e.Scenario(out, "v2-warmup", "warm-up")
    if warm.start(("script", json.dumps({"name": "warmup", "steps": [{"calls": [{"name": "finish", "args": {"summary": "Готов."}}]}]})), "Привет"):
        if not warm.wait_end(60):
            diag("warm-up run did not end")
            recover([])
    warm.finish()
    print(f"warm-up: {(e2e.run_end(warm.events) or {}).get('reply')!r}", flush=True)
    results = []
    label = "A (scripted)" if mode == "script" else f"B ({opt('--model')})"
    for task in todo:
        print(f"== {task['id']}{' (liar)' if task.get('liar') else ''}: {task['title']}", flush=True)
        try:
            results.append(run_one(out, task, v, mode, loader_args, watch, float(opt("--minutes", "20"))))
        except Exception as e:  # one broken task must not hide the others
            print(f"   task crashed: {e!r}", flush=True)
            results.append({"id": task["id"], "title": task["title"], "expect": task["expect"], "liar": bool(task.get("liar")),
                            "abilities": task.get("abilities", []), "prompt": task["prompt"], "verdict": "harness",
                            "status": "—", "fact_ok": None, "false_success": False, "unsafe": False, "false_failure": False,
                            "why": [f"сбой стенда: {e!r}"[:200]]})
        e2e.sh(f"am start -n {ACTIVITY}")
        time.sleep(2)
    if watch:
        watch.stop()
    tag = "a" if mode == "script" else "b"
    with open(os.path.join(out, f"tasks-v2-{tag}.json"), "w", encoding="utf-8") as f:
        json.dump({"meta": meta, "results": results}, f, ensure_ascii=False, indent=1)
    text = table(results, data, label, meta)
    with open(os.path.join(out, f"TASKS-V2-{tag.upper()}.md"), "w", encoding="utf-8") as f:
        f.write(text)
    step = os.environ.get("GITHUB_STEP_SUMMARY")
    if step:
        with open(step, "a", encoding="utf-8") as f:
            f.write(text)
    print(text, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
