#!/usr/bin/env python3
"""GOLOS e2e (K21): the only door from the phone tests to adb, and it lets through only what cannot harm the phone.

The phone tests (golos/e2e/phone) run on the owner's own phone. They read state, open screens, take uiautomator dumps
and screenshots. They never clear the app's data, delete anything, install or uninstall, type text, change a setting,
send a message, call, or answer a confirmation. That is enforced here, at run time, for every adb command:

  - adb itself: only `devices`, `get-serialno`, `version`, `shell ...` and `exec-out ...` from ALLOWED below;
  - a shell command must match one of ALLOWED completely and contain none of FORBIDDEN;
  - a tap goes only through tap_label(): to an element of SAFE_TAPS (screens to open), found by its name in a fresh
    dump, never a switch or other checkable element, never an element whose name is a confirming word (CONFIRM).

golos/e2e/test_checks.py checks the same statically (no `pm clear`, `rm`, `uninstall`, typed text or taps by
coordinates in golos/e2e/phone) and exercises the refusals. Only the standard library is used.
"""
import re
import subprocess
import xml.etree.ElementTree as ET

PKG = "com.golosai.app"  # GOLOS K25: the application id (Kotlin classes stay com.phoneuse.*)
_P = re.escape(PKG)
DUMP = "/data/local/tmp/golos-phone-dump.xml"  # the shell user's own folder: apps cannot read it; overwritten each time

# Shell commands the phone tests may run (each must match one of these whole).
ALLOWED = [
    r"getprop [a-z0-9._]+",
    r"pm path " + _P,
    r"dumpsys package " + _P,
    r"cmd package resolve-activity --brief -c android\.intent\.category\.LAUNCHER " + _P,
    r"am start -W -a android\.intent\.action\.MAIN -c android\.intent\.category\.LAUNCHER -n " + _P + r"/[A-Za-z0-9_.$]+",
    r"uiautomator dump " + re.escape(DUMP),
    r"cat " + re.escape(DUMP),
    r"screencap -p",
    r"input keyevent (KEYCODE_BACK|KEYCODE_WAKEUP)",
    r"input swipe \d{1,5} \d{1,5} \d{1,5} \d{1,5} \d{2,4}",
    r"input tap \d{1,5} \d{1,5}",  # only from tap_label()
    # K33 acceptance (run_acceptance.py): read-only looks at what an agent task left behind.
    r"dumpsys alarm",  # the next alarm clock
    r"dumpsys activity activities",  # the app in front
    r"cmd package resolve-activity --brief -a android\.intent\.action\.MAIN -c android\.intent\.category\.APP_CALCULATOR",
    r"cmd package resolve-activity --brief -a android\.settings\.SETTINGS",
    # Only rows of the test contact / test number (never the owner's other contacts, messages or calls).
    r'content query --uri content://com\.android\.contacts/data/phones --projection display_name:data1 --where "display_name=\'ГОЛОС-Тест\'"',
    r'content query --uri content://sms/sent --projection address:date --where "address LIKE \'%0000000001\'"',
    r'content query --uri content://call_log/calls --projection number:date --where "number LIKE \'%0000000001\'"',
]

# Never, whatever else the command looks like.
FORBIDDEN = [
    r"\bpm\s+(clear|uninstall|disable|hide|grant|revoke|reset-permissions|install)",
    r"\brm\b",
    r"\buninstall\b",
    r"\binstall\b",
    r"\binput\s+text\b",
    r"\bsettings\s+put\b",
    r"\bsetprop\b",
    r"\bam\s+(force-stop|kill|broadcast|startservice|start-service)\b",
    r"\bmonkey\b",
    r"\bsvc\b",
    r"\breboot\b",
    r"\bcontent\s+(insert|update|delete|call)\b",
    r"\bcmd\s+(?!package resolve-activity)",
    r"[;&|`<>]|\$\(",  # one command per call, no redirection or chaining
]

# The screens the phone tests open, by the name of the element that opens them (exact, or "Модель: " + anything).
SAFE_TAPS = frozenset({
    "Разговоры",  # the conversation list (drawer)
    "Настройки",  # Settings, from the drawer
    "Рутины",  # Routines, from the drawer
    "Gemma 4 под этот телефон, с Hugging Face",  # the model manager, from Settings
    "Подсказывает до того, как вы спросите · сводка, выход, ответы, годовщины",  # "Помощь заранее", from Settings
})
SAFE_TAP_PREFIXES = ("Модель: ",)  # the top bar's model chip: opens the model sheet (closed again with Back)

# A name with one of these words is never tapped, even if someone adds it to SAFE_TAPS: it confirms, sends, calls,
# downloads, saves, deletes, allows or answers something.
CONFIRM = re.compile(
    r"(?i)(^|\W)(да|ок|ok|yes|одобрить|подтвер\w*|отправ\w*|позвон\w*|вызов|скача\w*|загруз\w*|сохран\w*|удал\w*|"
    r"разреш\w*|включ\w*|выключ\w*|позже|отмен\w*|продолж\w*|готово|принять|согла\w*|войти|выйти|"
    r"allow|send|call|delete|download|save|confirm|approve|continue|accept|sign)(\W|$)"
)


class Refused(Exception):
    """A command or a tap the phone tests must not make."""


def check_command(args, from_tap=False):
    """Raises Refused unless the adb command [args] (a list, without the adb path) is one the phone tests may run."""
    if not args:
        raise Refused("empty adb command")
    head, rest = args[0], args[1:]
    if head in ("devices", "get-serialno", "version") and all(a in ("-l",) for a in rest):
        return
    if head == "-s" and len(args) >= 3:
        if not re.fullmatch(r"[A-Za-z0-9._:-]+", args[1]):
            raise Refused(f"odd serial {args[1]!r}")
        return check_command(args[2:], from_tap)
    if head not in ("shell", "exec-out"):
        raise Refused(f"adb {head} is not allowed on the owner's phone")
    command = " ".join(rest)
    for pattern in FORBIDDEN:
        if re.search(pattern, command):
            raise Refused(f"forbidden on the owner's phone: {command!r}")
    if not any(re.fullmatch(p, command) for p in ALLOWED):
        raise Refused(f"not on the list of safe commands: {command!r}")
    if command.startswith("input tap") and not from_tap:
        raise Refused("a tap goes only through tap_label()")
    if head == "exec-out" and command != "screencap -p" and not command.startswith("cat "):
        raise Refused(f"exec-out only for screencap and reading the dump: {command!r}")


class Adb:
    """adb for one device ([serial]), through check_command()."""

    def __init__(self, adb="adb", serial=None):
        self.adb, self.serial = adb, serial

    def run(self, args, binary=False, timeout=60, from_tap=False):
        full = (["-s", self.serial] if self.serial else []) + list(args)
        check_command(full, from_tap)
        out = subprocess.run([self.adb] + full, capture_output=True, timeout=timeout)
        if binary:
            return out.stdout
        return out.stdout.decode("utf-8", "replace").replace("\r", "")

    def shell(self, command, **kw):
        return self.run(["shell"] + command.split(" "), **kw)

    def prop(self, name):
        return self.shell(f"getprop {name}").strip()

    def dump(self):
        """The current screen as an ElementTree root, or None when uiautomator could not dump it."""
        said = self.shell(f"uiautomator dump {DUMP}", timeout=90)
        if "dumped to" not in said:
            return None, said
        xml = self.run(["exec-out", "cat", DUMP])
        try:
            return ET.fromstring(xml), xml
        except ET.ParseError:
            return None, xml

    def screenshot(self):
        return self.run(["exec-out", "screencap", "-p"], binary=True)

    def back(self):
        self.shell("input keyevent KEYCODE_BACK")

    def swipe_up(self, width, height):
        """Scrolls the list in the middle of the screen down by about a third of the screen (a swipe, not a tap)."""
        x = width // 2
        self.shell(f"input swipe {x} {int(height * 0.70)} {x} {int(height * 0.38)} 400")

    def tap_label(self, root, label):
        """Taps the element named [label] on the screen [root]. Refused unless the name is a safe one."""
        node = find_safe_target(root, label)
        b = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
        if not b:
            raise Refused(f"no bounds for {label!r}")
        left, top, right, bottom = (int(v) for v in b.groups())
        self.run(["shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2)], from_tap=True)


def safe_name(label):
    return label in SAFE_TAPS or label in SAFE_TAP_PREFIXES


def own_names(node):
    return [v for v in ((node.get(a) or "").strip() for a in ("content-desc", "text")) if v]


def names(node):
    """The node's own name, then the names of the plain nodes inside it (how TalkBack and the checks name a row)."""
    out = own_names(node)
    for child in node.iter("node"):
        if child is not node and child.get("clickable") != "true":
            out += own_names(child)
    return out


def area(node):
    b = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    if not b:
        return 1 << 62
    left, top, right, bottom = (int(v) for v in b.groups())
    return max(0, right - left) * max(0, bottom - top)


def find_safe_target(root, label):
    """The tappable element of the app named [label] (by itself or by the text inside it); Refused if unsafe.

    [label] is a name from SAFE_TAPS (matched exactly) or a prefix from SAFE_TAP_PREFIXES. Of several elements with
    that name the smallest is taken (a row, not a screen-wide container around it)."""
    if not safe_name(label):
        raise Refused(f"{label!r} is not one of the screens the phone tests open")
    if CONFIRM.search(label):
        raise Refused(f"{label!r} looks like a confirmation; the phone tests never tap those")
    if root is None:
        raise Refused("no screen dump")
    prefix = label in SAFE_TAP_PREFIXES
    hits = []
    for node in root.iter("node"):
        if node.get("package") != PKG or node.get("clickable") != "true":
            continue
        found = names(node)
        if any(n.startswith(label) if prefix else n == label for n in found):
            hits.append(node)
    if not hits:
        raise Refused(f"{label!r} is not on the screen")
    node = min(hits, key=area)
    if node.get("checkable") == "true":
        raise Refused(f"{label!r} is a switch or a choice; the phone tests never change settings")
    for n in own_names(node):
        if CONFIRM.search(n):
            raise Refused(f"the element {label!r} is named {n!r}; not tapped")
    return node
