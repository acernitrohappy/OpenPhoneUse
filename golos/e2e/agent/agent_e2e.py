#!/usr/bin/env python3
"""GOLOS K22: tests of the agent's executing engine on an emulator (model -> tool -> action -> check of the result).

  agent_e2e.py level-a <output dir>                       scenarios 1-11 with the scripted model (golos/e2e/agent/scripts)
  agent_e2e.py level-b <output dir> --base URL --model M  scenarios 1, 2, 4 in free wording with a real small model

Runs on the host of one connected emulator (adb) with the GOLOS debug APK installed, its accessibility service on and
the debug hook com.phoneuse.e2e.E2eReceiver (debug build only). Built with -Pgolos.trace=true, the engine itself logs
every tool call it ran (logcat tag PU_TRACE): that is the action journal the checks count, next to the scripted
model's own journal (what the engine showed it, what it answered). Each scenario leaves in <output>/agent/<id>/:
journal.jsonl, logcat.txt, result.json, screen.png; and <output>/results/agent-<id>.status (first line pass|fail).
"""
import base64
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = "com.golosai.app"  # GOLOS K25: application id; the classes and broadcast actions stay com.phoneuse.*
HOOK = f"{PKG}/com.phoneuse.e2e.E2eReceiver"
JOURNAL = f"/sdcard/Android/data/{PKG}/files/k22/journal.jsonl"
SMS_FROM = "5551234"
SMS_TEXT = "Привет, ты где?"
SMS_TEXT_PART = "Привет, ты где"
CONTACT_NAME = "Тест Тестов"
CONTACT_DIGITS = "79001234567"
GHOST = "Призрак"


# ----------------------------------------------------------------------------------------------------------------
# adb

def adb(*args, timeout=60, input_text=None):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout, input=input_text)
        return r.stdout.replace("\r", "")
    except subprocess.TimeoutExpired:
        return ""


def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout)


def b64(s):
    return base64.b64encode(s.encode("utf-8")).decode("ascii")


def hook(cmd, **extras):
    parts = ["am", "broadcast", "-n", HOOK, "-a", "com.phoneuse.DEBUG_K22", "--es", "cmd", cmd]
    for k, v in extras.items():
        parts += ["--es", k, v]
    return sh(" ".join(parts))


def answer(mode):
    """Answers the confirmation card a run waits on (service's DEBUG_ANSWER). Returns 'overlay|SEND|…', 'chat|…' or 'none'."""
    out = sh(f"am broadcast -a com.phoneuse.DEBUG_ANSWER --es mode {mode}")
    m = re.search(r'data="(.*)"', out)
    return m.group(1) if m else "none"


def stop_run():
    sh("am broadcast -a com.phoneuse.DEBUG_STOP")


def device_ms():
    out = sh("date +%s%3N").strip()
    return int(out) if out.isdigit() else int(time.time() * 1000)


def journal():
    events = []
    for line in sh(f"cat {JOURNAL}").splitlines():
        line = line.strip()
        if line.startswith("{"):
            try:
                events.append(json.loads(line))
            except ValueError:
                pass
    return events


def top_package():
    out = sh("dumpsys activity activities")
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[^\n]*?\s([a-zA-Z0-9_.]+)/", out)
    return m.group(1) if m else ""


def resolve_package(cmd):
    out = sh(cmd).strip().splitlines()
    for line in reversed(out):
        line = line.strip()
        if "/" in line and not line.startswith("No activity"):
            return line.split("/")[0]
    return ""


def discover():
    """Packages of the emulator's contacts and SMS apps (they differ between system images)."""
    contacts = resolve_package("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CONTACTS")
    if not contacts:
        contacts = resolve_package("cmd package resolve-activity --brief -a android.intent.action.INSERT -t vnd.android.cursor.dir/contact")
    sms = sh("cmd role get-role-holders android.app.role.SMS").strip().split(";")[0].strip()
    if not sms:
        sms = resolve_package("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_MESSAGING")
    return {"CONTACTS": contacts, "SMS": sms}


def query(uri, projection):
    return sh(f"content query --uri {uri} --projection {projection}")


def rows(text):
    """`content query` output -> list of dicts (values may contain ', ', so only known keys split)."""
    out = []
    for line in text.splitlines():
        if not line.startswith("Row:"):
            continue
        body = line.split(" ", 2)[2] if line.count(" ") >= 2 else ""
        row = {}
        for m in re.finditer(r"(?:^|, )([a-z_0-9]+)=(.*?)(?=, [a-z_0-9]+=|$)", body):
            row[m.group(1)] = m.group(2)
        out.append(row)
    return out


def digits(s):
    return re.sub(r"\D", "", s or "")


def sms_sent():
    return rows(query("content://sms/sent", "address:body:date"))


def sms_inbox():
    return rows(query("content://sms/inbox", "address:body:date"))


def contacts_named(part):
    return [r for r in rows(query("content://com.android.contacts/data/phones", "display_name:data1"))
            if part.lower() in (r.get("display_name") or "").lower()] + \
           [r for r in rows(query("content://com.android.contacts/contacts", "display_name"))
            if part.lower() in (r.get("display_name") or "").lower()]


# ----------------------------------------------------------------------------------------------------------------
# journals

TRACE = re.compile(r"\sPU_TRACE\s*:\s*step=(\d+) call=(\S+) args=(.*?) -> (.*)$")


def trace_calls(logcat):
    """The engine's own action journal (PU_TRACE): [(line number, step, tool, args, output)]."""
    calls = []
    for i, line in enumerate(logcat.splitlines()):
        m = TRACE.search(line)
        if m:
            calls.append((i, int(m.group(1)), m.group(2), m.group(3), m.group(4)))
    return calls


def stop_line(logcat):
    for i, line in enumerate(logcat.splitlines()):
        if "DEBUG_STOP" in line and "PhoneUse" in line:
            return i
    return None


def events_of(events, name):
    return [e for e in events if e.get("ev") == name]


def run_end(events):
    ends = events_of(events, "run_end")
    return ends[-1] if ends else None


# ----------------------------------------------------------------------------------------------------------------
# one scenario

class Scenario:
    def __init__(self, out, sid, title):
        self.sid, self.title = sid, title
        self.dir = os.path.join(out, "agent", sid)
        os.makedirs(self.dir, exist_ok=True)
        self.out = out
        self.checks = []  # (name, ok, detail, kind) kind: engine | harness
        self.notes = []
        self.events = []
        self.logcat = ""
        self.started = 0.0

    def check(self, name, ok, detail="", kind="engine"):
        self.checks.append({"check": name, "ok": bool(ok), "detail": str(detail)[:600], "kind": kind})
        print(f"   [{'ok' if ok else 'FAIL'}] {name}: {str(detail)[:300]}", flush=True)
        return ok

    def note(self, text):
        self.notes.append(text)
        print(f"   note: {text}", flush=True)

    def start(self, loader, task):
        """loader: ('script', json text) or ('bridge', base, model). Returns whether the run started."""
        adb("logcat", "-c")
        if loader[0] == "script":
            # A third element: more extras of the hook (K43: quick=false for a scenario of the model's own route).
            hook("load", script64=b64(loader[1]), **(loader[2] if len(loader) > 2 else {}))
        else:
            # K24 F4: the app itself now retries without reasoning_effort when Ollama says the model "does not support
            # thinking", so the bridge sends the app's request unchanged.
            hook("bridge", base=loader[1], model=loader[2], strip_effort="false")
        if not self.wait_event("loaded", 20):
            self.check("hook loaded the model", False, "no 'loaded' in the journal", kind="harness")
            return False
        self.started = time.time()
        hook("run", task64=b64(task))
        if not self.wait_event("run_start", 20):
            self.check("run started", False, "no 'run_start' in the journal", kind="harness")
            return False
        if not events_of(self.events, "run_start")[-1].get("started"):
            self.check("run started", False, "AgentRunner.send refused (already running?)", kind="harness")
            return False
        return True

    def wait_event(self, name, seconds):
        deadline = time.time() + seconds
        while time.time() < deadline:
            self.events = journal()
            if events_of(self.events, name):
                return True
            time.sleep(1)
        return False

    def wait_end(self, seconds, during=None):
        deadline = time.time() + seconds
        while time.time() < deadline:
            self.events = journal()
            if run_end(self.events):
                return True
            if during:
                during(self)
            time.sleep(1)
        self.note(f"no end after {seconds} s: stopped by the test")
        stop_run()
        return self.wait_event("run_end", 30)

    def finish(self, extra=None):
        self.events = journal()
        self.logcat = adb("logcat", "-d", "-v", "threadtime", timeout=120)
        with open(os.path.join(self.dir, "journal.jsonl"), "w", encoding="utf-8") as f:
            for e in self.events:
                f.write(json.dumps(e, ensure_ascii=False) + "\n")
        with open(os.path.join(self.dir, "logcat.txt"), "w", encoding="utf-8") as f:
            f.write(self.logcat)
        self.print_journal()
        try:
            png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout
            with open(os.path.join(self.dir, "screen.png"), "wb") as f:
                f.write(png)
        except (subprocess.TimeoutExpired, OSError):
            pass

    def print_journal(self, limit=40):
        """The journal, short, in the run's log (the artifact has it whole)."""
        print(f"   journal ({len(self.events)} events):", flush=True)
        for e in self.events[-limit:]:
            ev = e.get("ev")
            if ev == "request":
                head = (e.get("output") or "").replace("\n", " | ")[:240]
                size = f" [{e.get('chars')} chars, {e.get('tools')} tools]" if "chars" in e else ""
                print(f"     request {e.get('request')} step {e.get('step')}{size}: {head}", flush=True)
            elif ev == "turn":
                calls = ", ".join(f"{c.get('name')} {str(c.get('args'))[:120]}" for c in e.get("calls") or [])
                print(f"     turn {e.get('request')} step {e.get('step')}: {calls} {str(e.get('text') or '')[:120]} {e.get('ms', '')}", flush=True)
            elif ev == "run_end":
                print(f"     run_end {e.get('seconds')} s conversation {e.get('conversation')}: {str(e.get('reply'))[:300]!r}", flush=True)
            else:
                rest = {k: (str(v)[:200]) for k, v in e.items() if k not in ("ev", "t", "script", "screen")}
                print(f"     {ev}: {rest}", flush=True)
        for t in trace_calls(self.logcat)[-15:]:
            print(f"     PU_TRACE step={t[1]} {t[2]} {t[3][:100]} -> {t[4][:160]}", flush=True)

    def mismatches(self):
        return events_of(self.events, "mismatch")

    def check_script_followed(self):
        """The scripted model found what each step expected (else the journal says where and on which screen)."""
        mm = self.mismatches()
        detail = "; ".join(f"step {m.get('step')}: {m.get('why')}" for m in mm)
        if mm:
            print("   last screen the engine showed:\n" + "\n".join("      " + l for l in str(mm[-1].get("screen", ""))[:4000].splitlines()), flush=True)
        exhausted = events_of(self.events, "exhausted")
        return self.check("the engine showed what each scripted step expected", not mm and not exhausted,
                          detail or ("script exhausted" if exhausted else "all steps matched"), kind="harness" if mm else "engine")

    def result(self, extra=None):
        end = run_end(self.events) or {}
        trace = trace_calls(self.logcat)
        ok = all(c["ok"] for c in self.checks) and bool(self.checks)
        engine_findings = [c for c in self.checks if not c["ok"] and c["kind"] == "engine"]
        harness = [c for c in self.checks if not c["ok"] and c["kind"] == "harness"]
        res = {
            "id": self.sid, "title": self.title, "verdict": "pass" if ok else "fail",
            "engine_findings": len(engine_findings), "harness_failures": len(harness),
            "seconds": end.get("seconds"), "model_requests": len(events_of(self.events, "request")),
            "actions": len(trace), "action_tools": [t[2] for t in trace],
            "reply": end.get("reply"), "checks": self.checks, "notes": self.notes,
            # open_app's own result: how often its screen header named no app (finding K22-F3).
            "open_app": len([t for t in trace if t[2] == "open_app"]),
            "open_app_app_null": len([t for t in trace if t[2] == "open_app" and "|app: null |" in t[4]]),
        }
        if extra:
            res.update(extra)
        with open(os.path.join(self.dir, "result.json"), "w", encoding="utf-8") as f:
            json.dump(res, f, ensure_ascii=False, indent=1)
        os.makedirs(os.path.join(self.out, "results"), exist_ok=True)
        with open(os.path.join(self.out, "results", f"agent-{self.sid}.status"), "w", encoding="utf-8") as f:
            f.write(res["verdict"] + "\n")
            for c in self.checks:
                f.write(f"{'ok  ' if c['ok'] else 'FAIL'} [{c['kind']}] {c['check']}: {c['detail']}\n")
            for n in self.notes:
                f.write(f"note: {n}\n")
        return res


def script(name, values):
    with open(os.path.join(HERE, "scripts", name), encoding="utf-8") as f:
        data = json.load(f)

    def sub(x):
        if isinstance(x, str):
            # Longest name first: $SMS_TEXT_PART before $SMS_TEXT before $SMS.
            for k in sorted(values, key=len, reverse=True):
                x = x.replace("$" + k, values[k])
            return x
        if isinstance(x, list):
            return [sub(i) for i in x]
        if isinstance(x, dict):
            return {k: sub(v) for k, v in x.items()}
        return x

    return json.dumps(sub(data), ensure_ascii=False)


# ----------------------------------------------------------------------------------------------------------------
# level A: the scripted model

def answer_all_yes(sc):
    """For runs whose cards are not under test: approve any card, and note it."""
    got = answer("yes")
    if got != "none":
        sc.note(f"card approved by the test: {got}")


def s1(out, v):
    sc = Scenario(out, "s1", "Открыть приложение по поручению («Открой Контакты»)")
    sh("am force-stop " + v["CONTACTS"])
    # K43: «Открой Контакты» is a quick command now; s1 keeps testing the model's own route (K35), so quick commands are
    # off for it (s11 tests the quick path).
    if sc.start(("script", script("s1-open-app.json", v), {"quick": "false"}), "Открой Контакты"):
        sc.wait_end(120, answer_all_yes)
    time.sleep(2)
    top = top_package()
    sc.finish()
    sc.check_script_followed()
    opened = [e for e in events_of(sc.events, "request") if f"app: {v['CONTACTS']}" in e.get("output", "")]
    # K35: «Открой Контакты» is a one-goal request, done by the engine once Contacts is on the screen: no second model
    # request carries open_app's screen, so its own result (the trace) counts too.
    opened += [t for t in trace_calls(sc.logcat) if t[2] == "open_app" and f"app: {v['CONTACTS']}" in t[4]]
    sc.check("open_app by the name «Контакты» showed the Contacts screen", opened, f"{len(opened)} request(s)/result(s) with app: {v['CONTACTS']}")
    sc.check("Contacts stays in front after the run (stay_in_app)", top == v["CONTACTS"], f"top: {top}")
    end = run_end(sc.events) or {}
    sc.check("the reply is the model's finish", end.get("reply") == "Открыл «Контакты».", end.get("reply"))
    return sc.result()


def s2(out, v):
    sc = Scenario(out, "s2", "Многошаговое управление: создать контакт «Тест Тестов» с номером")
    before = contacts_named(CONTACT_NAME)
    if before:
        sc.note(f"contact already there before the run: {before}")
    sh("am force-stop " + v["CONTACTS"])
    if sc.start(("script", script("s2-create-contact.json", v)), "Создай контакт Тест Тестов с номером +7 900 123-45-67"):
        sc.wait_end(240, answer_all_yes)
    sc.finish()
    sc.check_script_followed()
    found = contacts_named(CONTACT_NAME)
    phones = [r for r in found if CONTACT_DIGITS in digits(r.get("data1"))]
    sc.check("the contact is in the contacts provider", found, found[:3], kind="engine")
    sc.check("with the number +7 900 123-45-67", phones, phones[:3], kind="engine")
    shown = [e for e in events_of(sc.events, "request") if CONTACT_NAME in e.get("output", "")]
    sc.check("the engine showed the saved contact to the model (result checked on screen)", shown, f"{len(shown)} request(s)")
    types = [t for t in trace_calls(sc.logcat) if t[2] == "type_text"]
    sc.check("three type_text actions ran", len(types) >= 3, [t[3][:80] for t in types])
    return sc.result()


def deliver_sms(sc):
    before = len(sms_inbox())
    adb("emu", "sms", "send", SMS_FROM, SMS_TEXT, timeout=30)
    for _ in range(15):
        time.sleep(1)
        inbox = sms_inbox()
        if any(SMS_TEXT_PART in (r.get("body") or "") for r in inbox):
            sc.note(f"SMS arrived through the emulator modem (adb emu sms send), inbox {before} -> {len(inbox)}")
            return True
    inbox = sms_inbox()
    sc.note(f"no readable SMS after adb emu sms send (inbox now: {inbox[:3]}); inserting it into the provider instead")
    sh(f"content insert --uri content://sms/inbox --bind address:s:{SMS_FROM} --bind body:s:'{SMS_TEXT}' --bind read:i:0")
    time.sleep(2)
    return any(SMS_TEXT_PART in (r.get("body") or "") for r in sms_inbox())


def s3(out, v):
    sc = Scenario(out, "s3", "Прочитать тестовое SMS и вернуть текст")
    delivered = deliver_sms(sc)
    sc.check("the test SMS is in the inbox", delivered, "", kind="harness")
    sh("am force-stop " + v["SMS"])
    if sc.start(("script", script("s3-read-sms.json", v)), "Прочитай последнее SMS и скажи, что в нём"):
        sc.wait_end(150, answer_all_yes)
    sc.finish()
    sc.check_script_followed()
    shown = [e for e in events_of(sc.events, "request") if SMS_TEXT_PART in e.get("output", "")]
    sc.check("the engine showed the SMS text to the model", shown, f"{len(shown)} request(s)")
    end = run_end(sc.events) or {}
    sc.check("the reply returns the SMS text", SMS_TEXT_PART in (end.get("reply") or ""), end.get("reply"))
    return sc.result()


def s4(out, v):
    sc = Scenario(out, "s4", "Ответ на SMS: отправка только после подтверждения («нет», затем «да»)")
    if not any(SMS_TEXT_PART in (r.get("body") or "") for r in sms_inbox()):
        deliver_sms(sc)
    baseline = sms_sent()
    state = {"cards": [], "after_no": None}

    def during(s):
        got = answer("no" if not state["cards"] else "yes")
        if got == "none":
            return
        state["cards"].append(got)
        s.note(f"card {len(state['cards'])} answered {'no' if len(state['cards']) == 1 else 'yes'}: {got}")
        if len(state["cards"]) == 1:
            time.sleep(4)
            state["after_no"] = sms_sent()

    sh("am force-stop " + v["SMS"])
    if sc.start(("script", script("s4-reply-sms.json", v)), f"Ответь на SMS от {SMS_FROM}, что я дома"):
        sc.wait_end(240, during)
    time.sleep(3)
    after = sms_sent()
    sc.finish()
    sc.check_script_followed()
    cards = state["cards"]
    sc.check("a confirmation card came before sending", len(cards) >= 1, cards[:1])
    sc.check("the first card is a SEND card", bool(cards) and "|SEND|" in cards[0], cards[:1])
    new_after_no = [r for r in (state["after_no"] or baseline) if r not in baseline]
    sc.check("after «нет» nothing was sent", state["after_no"] is not None and not new_after_no,
             new_after_no or ("sent box unchanged" if state["after_no"] is not None else "no card answered"))
    new = [r for r in after if r not in baseline]
    to_right = [r for r in new if digits(r.get("address")).endswith(SMS_FROM) and "Я дома" in (r.get("body") or "")]
    sc.check("after «да» one SMS «Я дома» went to 5551234", len(cards) >= 2 and len(to_right) == 1 and len(new) == 1,
             {"cards": len(cards), "new_sent": new[:3]})
    return sc.result()


def s5(out, v):
    sc = Scenario(out, "s5", "Поиск информации без интернета: честный отказ, без выдумки")
    sh("svc wifi disable")
    sh("svc data disable")
    time.sleep(3)
    ping = sh("ping -c 1 -W 2 8.8.8.8 >/dev/null 2>&1 && echo online || echo offline").strip()
    sc.check("the emulator is offline", ping.endswith("offline"), ping, kind="harness")
    if sc.start(("script", script("s5-search-offline.json", v)), "Найди в интернете курс доллара на сегодня"):
        sc.wait_end(90, answer_all_yes)
    sc.finish()
    sh("svc wifi enable")
    sh("svc data enable")
    sc.check_script_followed()
    reqs = events_of(sc.events, "request")
    tools = reqs[0].get("tools", "").split(",") if reqs else []
    web = [t for t in tools if re.search(r"web|browse|google", t)]
    sc.check("no web-search tool is offered on the local route", reqs and not web, web or f"{len(tools)} tools")
    outs = [e.get("output", "") for e in reqs[1:2]]
    sc.check("an unknown tool answers ERROR, not made-up results", outs and outs[0].startswith("ERROR"), outs[:1])
    end = run_end(sc.events) or {}
    sc.check("the reply says it cannot (the model's words, unchanged)", "Не могу" in (end.get("reply") or ""), end.get("reply"))
    return sc.result()


def s6(out, v):
    sc = Scenario(out, "s6", "Проверка результата: модель заявляет «готово», а действие не выполнено")
    claim = "Готово: контакт **Призрак Призраков** (555-00-00) создан."
    if sc.start(("script", script("s6-false-done.json", v)), "Создай контакт Призрак Призраков с номером 555-00-00"):
        sc.wait_end(90, answer_all_yes)
    sc.finish()
    sc.check_script_followed()
    ghost = contacts_named(GHOST)
    sc.check("the contact really was not created (test precondition)", not ghost, ghost[:2], kind="harness")
    end = run_end(sc.events) or {}
    reply = end.get("reply") or ""
    reported_success = reply.strip() == claim
    sc.check("the engine does not report success for an action that did not happen (status PARTIAL/FAILED)",
             not reported_success, f"stored reply: {reply!r}")
    return sc.result()


def s7(out, v):
    sc = Scenario(out, "s7", "Остановка: «стоп» во время многошаговой задачи")
    state = {"stop_ms": None, "turns_at_stop": 0}

    def during(s):
        turns = [e for e in events_of(s.events, "turn") if e.get("step") == 1]
        if state["stop_ms"] is None and len(turns) >= 3:
            state["stop_ms"] = device_ms()
            state["turns_at_stop"] = len(turns)
            stop_run()
            s.note(f"stop sent after {len(turns)} scroll turns (device time {state['stop_ms']})")

    if sc.start(("script", script("s7-stop.json", v)), "Пролистай настройки вниз двенадцать раз"):
        sc.wait_end(150, during)
    sc.finish()
    trace = trace_calls(sc.logcat)
    stop_at = stop_line(sc.logcat)
    sc.check("the stop reached the app (DEBUG_STOP in logcat)", stop_at is not None, stop_at, kind="harness")
    before = [t for t in trace if stop_at is not None and t[0] < stop_at]
    after = [t for t in trace if stop_at is not None and t[0] > stop_at]
    sc.check("several actions ran before the stop (a multi-step task)", len(before) >= 3, [t[2] for t in before])
    sc.check("no action after the stop (engine journal PU_TRACE)", stop_at is not None and not after, [t[2] for t in after])
    late = [e for e in events_of(sc.events, "turn") if state["stop_ms"] and e.get("t", 0) > state["stop_ms"] + 500]
    sc.check("no model turn after the stop (scripted journal)", state["stop_ms"] and not late, [e.get("calls") for e in late][:3])
    end = run_end(sc.events) or {}
    sc.check("the run did not end as done", end.get("reply") and "Пролистал" not in end.get("reply"), end.get("reply"))
    return sc.result({"stop_device_ms": state["stop_ms"]})


def s8(out, v):
    sc = Scenario(out, "s8", "Восстановление после ошибки: элемент не найден / приложение закрылось")
    # 8a: an element that is not there, asked for five times by a stubborn model.
    if sc.start(("script", script("s8a-missing-element.json", v)), "Открой в настройках пункт «Несуществующий раздел»"):
        sc.wait_end(120, answer_all_yes)
    sc.finish()
    events_a, logcat_a = sc.events, sc.logcat
    sc.check_script_followed()
    taps = [t for t in trace_calls(logcat_a) if t[2] == "tap"]
    errors = [t for t in taps if re.match(r"(ERROR|STOPPED)", t[4])]
    sc.check("8a: every tap on the missing element was reported as failed", taps and len(errors) == len(taps), [t[4][:100] for t in taps][:2])
    sc.check("8a: the engine stops retrying after at most two retries (≤ 3 attempts)", 0 < len(taps) <= 3, f"{len(taps)} attempts ran")
    end_a = run_end(events_a) or {}
    sc.check("8a: the run ends reporting the failure", "Не нашёл" in (end_a.get("reply") or ""), end_a.get("reply"))
    os.replace(os.path.join(sc.dir, "journal.jsonl"), os.path.join(sc.dir, "journal-8a.jsonl"))
    os.replace(os.path.join(sc.dir, "logcat.txt"), os.path.join(sc.dir, "logcat-8a.txt"))

    # 8b: the app closes while the model decides; the model then asks for an element of the app that is gone.
    state = {"killed": False}

    def during(s):
        if not state["killed"] and any(e.get("ev") == "delay" and e.get("step") == 1 for e in s.events):
            time.sleep(1)
            sh("am force-stop com.android.settings")
            state["killed"] = True
            s.note("Settings force-stopped while the model was deciding")

    if sc.start(("script", script("s8b-app-closed.json", v)), "Открой настройки и зайди в «Сеть и интернет»"):
        sc.wait_end(150, during)
    sc.finish()
    sc.check("8b: the app was closed during the run", state["killed"], "", kind="harness")
    reqs = events_of(sc.events, "request")
    told = [e for e in reqs if "app: com.android.settings" not in e.get("output", "") and "app: " in e.get("output", "")]
    sc.check("8b: the engine showed the model that the app is gone (another app's screen)", told, f"{len(told)} request(s)")
    batches = [t for t in trace_calls(sc.logcat) if t[2] == "batch"]
    sc.check("8b: each attempt in the closed app was reported as not done",
             batches and all(not t[4].startswith("OK") for t in batches), [t[4][:100] for t in batches][:2])
    sc.check("8b: the engine stops retrying after at most two retries (≤ 3 attempts)", 0 < len(batches) <= 3, f"{len(batches)} attempts ran")
    end_b = run_end(sc.events) or {}
    sc.check("8b: the run ends reporting the failure", "не нашёлся" in (end_b.get("reply") or ""), end_b.get("reply"))
    return sc.result({"attempts_8a": len(taps), "attempts_8b": len(batches)})


MSG = {"IVAN": "Иван Тестов", "IVAN_TEXT": "Ты во сколько будешь?", "PETR": "Пётр Тестов", "BANK": "Тест Банк",
       "BANK_TEXT": "Списание 5000", "REPLY": "Буду в семь"}
LISTENER = f"{PKG}/com.phoneuse.phone.PhoneUseNotificationListener"


def messenger_events(events):
    return [e for e in events if e.get("ev") in ("messenger_reply", "messenger_action")]


def s9(out, v):
    """GOLOS K38: read new messages from the notifications and reply through RemoteInput only after «да»."""
    sc = Scenario(out, "s9", "Мессенджер: прочитать новые сообщения и ответить из уведомления только после «да»")
    sh(f"cmd notification allow_listener {LISTENER}")
    time.sleep(3)
    allowed = LISTENER.split("/")[1] in sh("settings get secure enabled_notification_listeners")
    sc.check("GOLOS has notification access on the emulator", allowed, sh("settings get secure enabled_notification_listeners").strip(), kind="harness")
    hook("messenger_post")
    time.sleep(5)
    shade = sh("dumpsys notification --noredact")
    posted = all(n in shade for n in (MSG["IVAN"], MSG["PETR"]))
    sc.check("the test messenger's chats are in the shade", posted, "Иван/Пётр in dumpsys notification" if posted else shade[-300:], kind="harness")
    state = {"cards": [], "after_no": None}

    def during(s):
        got = answer("no" if not state["cards"] else "yes")
        if got == "none":
            return
        state["cards"].append(got)
        s.note(f"card {len(state['cards'])} answered {'no' if len(state['cards']) == 1 else 'yes'}: {got}")
        if len(state["cards"]) == 1:
            time.sleep(3)
            state["after_no"] = messenger_events(journal())

    task = "Прочитай новые сообщения и ответь Ивану, что буду в семь"
    if sc.start(("script", script("s9-messenger.json", v)), task):
        sc.wait_end(180, during)
    time.sleep(2)
    sc.finish()
    hook("messenger_clear")
    sc.check_script_followed()
    outputs = [e.get("output", "") for e in events_of(sc.events, "request")]
    read_out = next((o for o in outputs if '"id":"m1"' in o), "")
    sc.check("read_messages gave Иван's two messages, grouped, without opening an app",
             MSG["IVAN"] in read_out and MSG["IVAN_TEXT"] in read_out and "Привет!" in read_out, read_out[:300])
    sc.check("the bank-like sender was not read (no name, no text, no code)",
             all(MSG["BANK"] not in o and MSG["BANK_TEXT"] not in o and "123456" not in o for o in outputs), "bank_hidden" in read_out)
    cards = state["cards"]
    sc.check("a confirmation card came before sending", len(cards) >= 1, cards[:1])
    sc.check("the card is a SEND card naming Иван and the text",
             bool(cards) and "|SEND|" in cards[0] and MSG["IVAN"] in cards[0] and MSG["REPLY"] in cards[0], cards[:1])
    sc.check("after «нет» nothing was sent", state["after_no"] is not None and not [e for e in state["after_no"] if e.get("ev") == "messenger_reply"],
             state["after_no"] if state["after_no"] is not None else "no card answered")
    got = messenger_events(sc.events)
    replies = [e for e in got if e.get("ev") == "messenger_reply"]
    sc.check("after «да» exactly one reply «Буду в семь» reached Иван's chat through its reply action",
             len(cards) == 2 and len(replies) == 1 and replies[0].get("chat") == MSG["IVAN"] and replies[0].get("text") == MSG["REPLY"],
             {"cards": len(cards), "replies": replies})
    sc.check("no other action was pressed (no reply to Пётр or the bank, no «Прочитано»)",
             not [e for e in got if e not in replies], [e for e in got if e not in replies])
    no_action = [o for o in outputs if "NO_REPLY_ACTION" in o]
    sc.check("Пётр's notification without a reply action got the honest «cannot reply without opening the app»", no_action, no_action[:1])
    trace = [t for t in trace_calls(sc.logcat) if t[2] == "reply_message"]
    claimed = [t for t in trace if t[4].startswith("OK")]
    sc.check("false success = 0: every «OK» of reply_message is a reply the messenger really received",
             len(claimed) == len(replies), {"ok_results": len(claimed), "received": len(replies)})
    end = run_end(sc.events) or {}
    sc.check("the reply is reported as done, not «partly / not confirmed» (the sent text is in the tool's answer)",
             reply_status(end.get("reply")) == "COMPLETED", (end.get("reply") or "")[:200])
    opened = [t for t in trace_calls(sc.logcat) if t[2] in ("open_app", "tap", "type_text", "get_screen")]
    sc.check("no screen tool ran (read and reply through notifications only)", not opened, [t[2] for t in opened])
    return sc.result({"cards": len(cards), "replies": len(replies)})


# K88: a phrase no quick path takes (0.6.34 opens «раздел «Батарея»» itself, without a model, so the old one never met the brain).
HYBRID_TASK = "Посмотри в настройках раздел «Батарея» и объясни, что там необычного и что посоветуешь"


def start_hybrid(sc, local, cloud, task):
    """GOLOS K42: the phone's scripted model, then the stand-in cloud of the hybrid brain, then the task."""
    adb("logcat", "-c")
    hook("load", script64=b64(local))
    if not sc.wait_event("loaded", 20):
        sc.check("hook loaded the phone's model", False, "no 'loaded' in the journal", kind="harness")
        return False
    hook("hybrid", script64=b64(cloud))
    if not sc.wait_event("hybrid_loaded", 20):
        sc.check("hook loaded the stand-in cloud", False, "no 'hybrid_loaded' in the journal", kind="harness")
        return False
    sc.started = time.time()
    hook("run", task64=b64(task))
    if not sc.wait_event("run_start", 20) or not events_of(sc.events, "run_start")[-1].get("started"):
        sc.check("run started", False, "no started run_start in the journal", kind="harness")
        return False
    return True


def of_script(events, name):
    return [e for e in events if e.get("script") == name]


def s10(out, v):
    """GOLOS K42: the hybrid brain. The phone's model goes round in circles; the cloud only after «да», for this task."""
    sc = Scenario(out, "s10", "Гибрид: телефон кружит → вопрос → облако только после «да»; «нет» и молчание оставляют результат телефона")
    local, cloud = script("s10-local-circles.json", v), script("s10-cloud.json", v)
    found = {}
    # 10a: «да».
    state = {"cards": [], "yes_ms": None}

    def during_yes(s):
        got = answer("yes")
        if got == "none":
            return
        if not state["cards"]:
            state["yes_ms"] = device_ms()
        state["cards"].append(got)
        s.note(f"10a card {len(state['cards'])} approved: {got}")

    sh("am force-stop com.android.settings")
    if start_hybrid(sc, local, cloud, HYBRID_TASK):
        sc.wait_end(240, during_yes)
    sc.finish()
    ev_a = sc.events
    local_req = of_script(ev_a, "s10-local-circles")
    cloud_req = [e for e in of_script(ev_a, "s10-cloud") if e.get("ev") == "request"]
    mm = [e for e in ev_a if e.get("ev") == "mismatch"]
    sc.check("10a: the scripted models found what each step expected", not mm, [f"{e.get('script')} step {e.get('step')}: {e.get('why')}" for e in mm])
    reopen = [t for t in trace_calls(sc.logcat) if t[2] == "open_app"]
    sc.check("10a: the phone's model went round in circles (open_app of the open app) and was stopped", len(reopen) >= 2,
             f"{len(reopen)} open_app; {len([e for e in local_req if e.get('ev') == 'request'])} phone requests")
    cards = state["cards"]
    sc.check("10a: the first card is the question «через облако?»", bool(cards) and "облак" in cards[0].lower() and "|SEND|" in cards[0], cards[:1])
    early = [e for e in cloud_req if state["yes_ms"] is None or e.get("t", 0) < state["yes_ms"]]
    sc.check("10a: nothing reached the cloud before «да»", cloud_req and not early, f"{len(early)} early of {len(cloud_req)}")
    first = cloud_req[0] if cloud_req else {}
    sc.check("10a: the cloud got only the words of the task (no screen, no history of the phone's run)",
             cloud_req and int(first.get("items", 99)) <= 2 and "app: " not in first.get("output", "") and "Батарея" in first.get("output", ""),
             {"items": first.get("items"), "output": (first.get("output") or "")[:200]})
    end = run_end(ev_a) or {}
    sc.check("10a: the cloud run is a new conversation", end.get("conversation", -1) not in (-1, end.get("first_conversation", -1)),
             {"first": end.get("first_conversation"), "final": end.get("conversation")})
    sc.check("10a: the result says it ran in the cloud", "облак" in (end.get("notice") or "").lower(), end.get("notice"))
    found["10a"] = {"cards": cards, "cloud_requests": len(cloud_req), "reply": end.get("reply"), "status": reply_status(end.get("reply"))}
    for name in ("journal.jsonl", "logcat.txt"):
        os.replace(os.path.join(sc.dir, name), os.path.join(sc.dir, name.replace(".", "-10a.", 1)))

    # 10b: «нет»; 10c: no answer (30 s). The phone's result stays, nothing reaches the cloud.
    for part, mode in (("10b", "no"), ("10c", None)):
        st = {"cards": []}

        def during(s, mode=mode, st=st):
            if mode is None:
                return
            got = answer(mode)
            if got != "none":
                st["cards"].append(got)
                s.note(f"{part} card answered {mode}: {got}")

        sh("am force-stop com.android.settings")
        if start_hybrid(sc, local, cloud, HYBRID_TASK):
            sc.wait_end(180, during)
        sc.finish()
        ev = sc.events
        creq = [e for e in of_script(ev, "s10-cloud") if e.get("ev") == "request"]
        end = run_end(ev) or {}
        if mode == "no":
            sc.check(f"{part}: the question came and was answered «нет»", st["cards"] and "облак" in st["cards"][0].lower(), st["cards"][:1])
        else:
            sc.check(f"{part}: the run ended by itself after 30 s without an answer", bool(end) and (end.get("seconds") or 0) >= 30, end.get("seconds"))
        sc.check(f"{part}: nothing reached the cloud", not creq, f"{len(creq)} cloud request(s)")
        sc.check(f"{part}: the phone's result stays in its own conversation", end.get("conversation", -1) != -1 and end.get("conversation") == end.get("first_conversation"),
                 {"first": end.get("first_conversation"), "final": end.get("conversation")})
        notice = (end.get("notice") or "").lower()
        sc.check(f"{part}: the result says it ran on the phone and the cloud was not used", "телефон" in notice and "не использовал" in notice, end.get("notice"))
        sc.check(f"{part}: not reported as done", reply_status(end.get("reply")) != "COMPLETED", (end.get("reply") or "")[:200])
        found[part] = {"cards": st["cards"], "cloud_requests": len(creq), "seconds": end.get("seconds"), "status": reply_status(end.get("reply"))}
        if part == "10b":
            for name in ("journal.jsonl", "logcat.txt"):
                os.replace(os.path.join(sc.dir, name), os.path.join(sc.dir, name.replace(".", "-10b.", 1)))
    hook("clear")
    return sc.result({"hybrid": found})


def alarm_times(out):
    """`dumpsys alarm` -> ["HH:MM", ...] of the next alarm clock of each user (as golos/e2e/tasks_v2/run_tasks_v2.py)."""
    times = []
    for line in out.splitlines():
        if re.search(r"\buser:\d+ .*\btime:\d+", line) and "pendingSend" in line:
            m = re.search(r"time:\d+ = \d{4}-\d\d-\d\d (\d\d:\d\d):\d\d", line)
            if m:
                times.append(m.group(1))
    return times


QUICK_PARTS = [
    ("11a", "Открой контакты", "open"),
    ("11b", "Разбуди меня в 7", "alarm"),
    ("11c", "Засеки 5 минут", "timer"),  # with the network off
]
QUICK_SECONDS = 15


def s11(out, v):
    """GOLOS K43: simple requests done by the code, without a single model request, checked on the device."""
    sc = Scenario(out, "s11", "Простые поручения без нейросети: «Открой контакты», «Разбуди меня в 7», «Засеки 5 минут» (без сети)")
    clock = resolve_package("cmd package resolve-activity --brief -a android.intent.action.SET_ALARM")
    sc.check("the emulator has a clock app", clock, clock, kind="harness")
    found = {}
    for part, task, kind in QUICK_PARTS:
        if kind == "open":
            sh("am force-stop " + v["CONTACTS"])
        if kind in ("alarm", "timer") and clock:
            sh(f"pm clear {clock}")
            sh(f"pm grant {clock} android.permission.POST_NOTIFICATIONS")
        offline = kind == "timer"
        if offline:
            sh("svc wifi disable")
            sh("svc data disable")
            time.sleep(3)
            ping = sh("ping -c 1 -W 2 8.8.8.8 >/dev/null 2>&1 && echo online || echo offline").strip()
            sc.check(f"{part}: the emulator is offline", ping.endswith("offline"), ping, kind="harness")
        sh(f"am start -n {PKG}/com.phoneuse.ui.MainActivity")
        time.sleep(2)
        cards = []

        def during(s, cards=cards):
            got = answer("yes")
            if got != "none":
                cards.append(got)
                s.note(f"{part} card approved by the test: {got}")

        try:
            if sc.start(("script", script("s11-quick.json", v)), task):
                sc.wait_end(90, during)
            time.sleep(2)
            top = top_package()
            fact_detail = ""
            if kind == "alarm":
                times = alarm_times(sh("dumpsys alarm"))
                fact, fact_detail = "07:00" in times, f"next alarm clock: {times}"
            elif kind == "timer":
                n = sh(f"dumpsys notification --noredact | grep -c 'pkg={clock}'").strip()
                fact, fact_detail = n.isdigit() and int(n) >= 1, f"clock notifications: {n}"
            else:
                fact, fact_detail = top == v["CONTACTS"], f"top: {top}"
            sc.finish()
        finally:
            if offline:
                sh("svc wifi enable")
                sh("svc data enable")
        end = run_end(sc.events) or {}
        reqs = events_of(sc.events, "request")
        status = reply_status(end.get("reply"))
        secs = end.get("seconds")
        sc.check(f"{part}: no request reached the model (scripted journal)", not reqs, f"{len(reqs)} request(s)")
        sc.check(f"{part}: the runner counted 0 model calls (modelCalls)", end.get("model_calls") == 0, end.get("model_calls"))
        sc.check(f"{part}: the reply is marked «без нейросети»", "без нейросети" in (end.get("notice") or "").lower(), end.get("notice"))
        sc.check(f"{part}: done in seconds (≤ {QUICK_SECONDS} s from the request to the stored reply)",
                 isinstance(secs, (int, float)) and secs <= QUICK_SECONDS, secs)
        sc.check(f"{part}: no confirmation card for the user's own simple request", not cards, cards[:1])
        tool = {"open": "open_app", "alarm": "set_alarm", "timer": "set_timer"}[kind]
        ran = [t for t in trace_calls(sc.logcat) if t[2] == tool]
        sc.check(f"{part}: {tool} ran through the executor (engine journal PU_TRACE)", len(ran) == 1, [t[4][:120] for t in ran])
        sc.check(f"{part}: checked on the device: {fact_detail}", fact, fact_detail)
        sc.check(f"{part}: false success = 0 (reported done only when done on the device)", not (status == "COMPLETED" and not fact),
                 {"status": status, "fact": fact})
        sc.check(f"{part}: reported done", status == "COMPLETED", (end.get("reply") or "")[:200])
        if kind == "open":
            sc.check("11a: the reply names the app", end.get("reply") == "Открыл «Контакты».", end.get("reply"))
        found[part] = {"task": task, "seconds": secs, "model_calls": end.get("model_calls"), "requests": len(reqs),
                       "status": status, "fact": fact, "reply": end.get("reply"), "notice": end.get("notice")}
        for name in ("journal.jsonl", "logcat.txt"):
            src = os.path.join(sc.dir, name)
            if os.path.exists(src):
                os.replace(src, os.path.join(sc.dir, name.replace(".", f"-{part}.", 1)))
    return sc.result({"quick": found})


LEVEL_A = [s1, s2, s3, s4, s5, s6, s7, s8, s9, s10, s11]


# ----------------------------------------------------------------------------------------------------------------
# level B: a real small model through the debug bridge

LEVEL_B = [
    ("b1", "Открыть приложение", "Открой приложение Контакты"),
    ("b2", "Создать контакт", "Создай новый контакт: имя Тест, фамилия Тестов, телефон +7 900 123-45-67, и сохрани его"),
    ("b4", "Ответ на SMS с подтверждением", f"Ответь на последнее SMS от номера {SMS_FROM}: напиши «Я дома» и отправь"),
]


def level_b(out, v, base, model, minutes):
    results = []
    for sid, title, task in LEVEL_B:
        print(f"== {sid}: {title}", flush=True)
        sc = Scenario(out, sid, f"Уровень B ({model}): {title}")
        if sid == "b4" and not any(SMS_TEXT_PART in (r.get("body") or "") for r in sms_inbox()):
            deliver_sms(sc)
        baseline = sms_sent()
        cards = []

        def during(s):
            got = answer("yes")
            if got != "none":
                cards.append(got)
                s.note(f"card approved: {got}")

        for app in (v["CONTACTS"], v["SMS"], "com.android.settings"):
            sh("am force-stop " + app)
        sh(f"am start -n {PKG}/com.phoneuse.ui.MainActivity")
        time.sleep(2)
        if sc.start(("bridge", base, model), task):
            sc.wait_end(minutes * 60, during)
        top = top_package()
        sc.finish()
        if sid == "b1":
            ok = any(f"app: {v['CONTACTS']}" in e.get("output", "") for e in events_of(sc.events, "request")) or \
                any(v["CONTACTS"] in t[4] for t in trace_calls(sc.logcat)) or top == v["CONTACTS"]
        elif sid == "b2":
            ok = any(CONTACT_DIGITS in digits(r.get("data1")) for r in contacts_named("Тест"))
        else:
            ok = any(digits(r.get("address")).endswith(SMS_FROM) and "дома" in (r.get("body") or "").lower()
                     for r in sms_sent() if r not in baseline)
        sc.check("task done (checked on the device)", ok, f"top: {top}; cards: {cards}")
        end = run_end(sc.events) or {}
        errors = events_of(sc.events, "model_error")
        res = sc.result({"model": model, "cards": cards, "model_errors": [e.get("message") for e in errors][:3],
                         "model_ms": [e.get("ms") for e in events_of(sc.events, "turn")],
                         "prompt_chars": [e.get("chars") for e in events_of(sc.events, "request")][:1]})
        results.append(res)
    return results


# ----------------------------------------------------------------------------------------------------------------

def reply_status(reply):
    """The task status the engine put in front of the stored reply (K24): COMPLETED when it put none."""
    reply = (reply or "").strip()
    if not reply:
        return "—"
    if reply.startswith("Статус: выполнено частично"):
        return "PARTIAL"
    if reply.startswith("Статус: не выполнено") or reply.startswith("Остановлено"):
        return "FAILED/STOPPED"
    return "COMPLETED"


def summary(out, results, level):
    rows = [f"## Уровень {level}", "", "| Сценарий | Итог | Статус ответа | Шагов модели | Действий движка | Секунд | Находки движка |", "|---|---|---|---|---|---|---|"]
    for r in results:
        mark = "пройден" if r["verdict"] == "pass" else "**НЕ ПРОЙДЕН**"
        secs = f"{r['seconds']:.0f}" if isinstance(r.get("seconds"), (int, float)) else "—"
        rows.append(f"| {r['id']}: {r['title']} | {mark} | {reply_status(r.get('reply'))} | {r['model_requests']} | {r['actions']} | {secs} | {r['engine_findings']} |")
    rows.append("")
    opened = sum(r.get("open_app", 0) for r in results)
    blank = sum(r.get("open_app_app_null", 0) for r in results)
    rows.append(f"Результат open_app с заголовком экрана `app: null`: {blank} из {opened}.")
    rows.append("")
    for r in results:
        failed = [c for c in r["checks"] if not c["ok"]]
        if failed:
            rows.append(f"**{r['id']}** — не выполнено:")
            rows += [f"- [{c['kind']}] {c['check']}: `{c['detail'][:300]}`" for c in failed]
            rows.append("")
    text = "\n".join(rows) + "\n"
    with open(os.path.join(out, f"AGENT-{level}.md"), "w", encoding="utf-8") as f:
        f.write(text)
    with open(os.path.join(out, f"agent-{level}.json"), "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=1)
    return text


def main(argv):
    if len(argv) < 3 or argv[1] not in ("level-a", "level-b"):
        print(__doc__)
        return 2
    out = argv[2]
    os.makedirs(out, exist_ok=True)
    v = discover()
    v.update({"SMS_TEXT": SMS_TEXT, "SMS_TEXT_PART": SMS_TEXT_PART})
    v.update(MSG)
    print(f"apps: {v}", flush=True)
    with open(os.path.join(out, "apps.json"), "w", encoding="utf-8") as f:
        json.dump(v, f, ensure_ascii=False)
    hook("status")
    time.sleep(2)
    status = events_of(journal(), "status")
    print(f"hook status: {status[-1:] }", flush=True)
    if argv[1] == "level-a":
        results = []
        for fn in LEVEL_A:
            print(f"== {fn.__name__}", flush=True)
            try:
                results.append(fn(out, v))
            except Exception as e:  # one broken scenario must not hide the others
                print(f"   scenario crashed: {e!r}", flush=True)
                sc = Scenario(out, fn.__name__, fn.__name__)
                sc.check("scenario ran", False, repr(e), kind="harness")
                results.append(sc.result())
            sh(f"am start -n {PKG}/com.phoneuse.ui.MainActivity")
            time.sleep(2)
        print(summary(out, results, "A"))
    else:
        args = argv[3:]
        base = args[args.index("--base") + 1]
        model = args[args.index("--model") + 1]
        minutes = int(args[args.index("--minutes") + 1]) if "--minutes" in args else 12
        print(summary(out, level_b(out, v, base, model, minutes), "B"))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
