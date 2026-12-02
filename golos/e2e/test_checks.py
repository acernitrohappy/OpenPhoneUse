#!/usr/bin/env python3
"""Self-tests of the K19/K21 check scripts, on small made-up dumps, and the K21 safety fuse of the two suites:
golos/e2e/phone never clears, deletes, uninstalls, types or taps a confirmation; golos/e2e/emulator refuses to run on
anything but an emulator. Run: python3 -I golos/e2e/test_checks.py"""
import os
import re
import stat
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import check_a11y  # noqa: E402
import check_permissions  # noqa: E402
import check_switches  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
PHONE = os.path.join(HERE, "phone")
EMULATOR = os.path.join(HERE, "emulator")
sys.path.insert(0, PHONE)
import safe_adb  # noqa: E402

DUMP = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
 <node index="0" text="" class="android.widget.FrameLayout" package="com.golosai.app" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][1080,2400]">
  <node index="0" text="" class="android.view.View" package="com.golosai.app" content-desc="Назад" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][100,100]" />
  <node index="1" text="" class="android.view.View" package="com.golosai.app" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,100][1080,250]">
   <node index="0" text="Скачать модель" class="android.widget.TextView" package="com.golosai.app" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,110][500,150]" />
  </node>
  <node index="2" text="" class="android.view.View" package="com.golosai.app" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,250][1080,400]">
   <node index="0" text="" class="android.view.View" package="com.golosai.app" content-desc="Внутренняя кнопка" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,260][100,300]" />
  </node>
  <node index="3" text="" class="android.view.View" package="com.golosai.app" content-desc="Голосовое подтверждение" clickable="true" long-clickable="false" checkable="true" checked="true" enabled="true" bounds="[900,400][1000,450]" />
  <node index="4" text="" class="android.view.View" package="com.golosai.app" content-desc="Разрешить облачную модель" clickable="true" long-clickable="false" checkable="true" checked="false" enabled="true" bounds="[900,500][1000,550]" />
  <node index="5" text="Разрешить облачную модель" class="android.widget.TextView" package="com.golosai.app" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,500][800,550]" />
  <node index="7" text="" class="android.view.View" package="com.golosai.app" content-desc="" clickable="true" long-clickable="false" checkable="true" checked="false" enabled="true" bounds="[900,600][1000,650]">
   <node index="0" text="" class="android.view.View" package="com.golosai.app" content-desc="Только локальный голос" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[910,610][990,640]" />
  </node>
  <node index="8" text="" class="android.view.View" package="com.golosai.app" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[42,2331][1038,2400]" />
  <node index="6" text="" class="android.widget.ImageView" package="com.android.systemui" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][10,10]" />
 </node>
</hierarchy>
"""

DUMPSYS = """Packages:
  Package [com.golosai.app] (abc):
    userId=10190
    requested permissions:
      android.permission.INTERNET
      android.permission.SCHEDULE_EXACT_ALARM, maxSdkVersion=32
      android.permission.RECORD_AUDIO: restricted=false
    install permissions:
      android.permission.INTERNET: granted=true
    User 0: ceDataInode=1 installed=true
"""


def write(text, suffix):
    f = tempfile.NamedTemporaryFile("w", suffix=suffix, delete=False, encoding="utf-8")
    f.write(text)
    f.close()
    return f.name


class A11yTest(unittest.TestCase):
    def test_statuses(self):
        path = write(DUMP, ".xml")
        _, results = check_a11y.check_dump(path, "com.golosai.app")
        statuses = [r["status"] for r in results]
        # Назад: own; row: from its text; outer row with only a nested button: missing; the nested button and the
        # two switches: own; a switch named by the node inside it; a row cut by the screen's bottom edge.
        self.assertEqual(statuses, ["ok", "children", "missing", "ok", "ok", "ok", "children", "clipped"])
        self.assertEqual(results[1]["label"], "Скачать модель")

    def test_other_packages_ignored_and_exit_code(self):
        path = write(DUMP, ".xml")
        self.assertEqual(check_a11y.main([path]), 1)  # the outer row without a name
        self.assertEqual(len(check_a11y.check_dump(path, "")[1]), 9)  # with the system UI node

    def test_clean_dump_passes(self):
        clean = DUMP.replace('content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,250]',
                             'content-desc="Ряд" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,250]')
        self.assertEqual(check_a11y.main([write(clean, ".xml")]), 0)


class SwitchTest(unittest.TestCase):
    def test_states(self):
        path = write(DUMP, ".xml")
        self.assertEqual(check_switches.find_switch(path, "Голосовое подтверждение"), "on")
        # The plain text node with the same words is not a switch.
        self.assertEqual(check_switches.find_switch(path, "Разрешить облачную модель"), "off")
        self.assertEqual(check_switches.find_switch(path, "Только локальный голос"), "off")
        self.assertIsNone(check_switches.find_switch(path, "Читать ответы вслух"))
        self.assertEqual(check_switches.main(["--expect", "Голосовое подтверждение=on", "--expect", "Разрешить облачную модель=off", path]), 0)
        self.assertEqual(check_switches.main(["--expect", "Разрешить облачную модель=on", path]), 1)
        self.assertEqual(check_switches.main(["--expect", "Читать ответы вслух=off", path]), 1)


class PermissionsTest(unittest.TestCase):
    def test_parse_and_pass(self):
        self.assertEqual(
            check_permissions.requested_from_dumpsys(DUMPSYS),
            ["android.permission.INTERNET", "android.permission.SCHEDULE_EXACT_ALARM", "android.permission.RECORD_AUDIO"],
        )
        self.assertEqual(check_permissions.main(["--dumpsys", write(DUMPSYS, ".txt")]), 0)

    def test_forbidden_fails(self):
        bad = DUMPSYS.replace("      android.permission.INTERNET\n", "      android.permission.INTERNET\n      android.permission.SET_WALLPAPER\n", 1)
        self.assertEqual(check_permissions.main(["--dumpsys", write(bad, ".txt")]), 1)
        aapt = "package: com.golosai.app\nuses-permission: name='android.permission.READ_MEDIA_IMAGES'\n"
        self.assertEqual(check_permissions.main(["--dumpsys", write(DUMPSYS, ".txt"), "--aapt", write(aapt, ".txt")]), 1)

    def test_not_installed_fails(self):
        self.assertEqual(check_permissions.main(["--dumpsys", write("Unable to find package: com.golosai.app\n", ".txt")]), 1)


class SwitchDefaultsTest(unittest.TestCase):
    """K21-2: the expected switches are the defaults of 0.2.1 (K20 changed two)."""

    def test_defaults_of_0_2_1(self):
        self.assertEqual(check_switches.DEFAULTS["0.2.1"], {
            "Голосовое подтверждение": "on",
            "Только локальный голос": "on",
            "Разрешить облачную модель": "off",
            "Искать места в интернете": "off",
        })

    def test_name_with_the_state_after_it(self):
        dump = DUMP.replace('content-desc="Только локальный голос"', 'content-desc="Искать места в интернете off"')
        path = write(dump, ".xml")
        self.assertEqual(check_switches.find_switch(path, "Искать места в интернете"), "off")
        self.assertIsNone(check_switches.find_switch(path, "Искать мес"))  # the name ends at a word's end

    def test_old_defaults_fail_now(self):
        # The K19 dump had "Только локальный голос" off: against 0.2.1 that is a failure.
        path = write(DUMP, ".xml")
        self.assertEqual(check_switches.main(["--defaults", "0.2.1", path]), 1)
        on = DUMP.replace('checkable="true" checked="false" enabled="true" bounds="[900,600]', 'checkable="true" checked="true" enabled="true" bounds="[900,600]')
        nudges = DUMP.replace('content-desc="Только локальный голос"', 'content-desc="Искать места в интернете off"')
        self.assertEqual(check_switches.main(["--defaults", "0.2.1", write(on, ".xml"), write(nudges, ".xml")]), 0)

    def test_the_emulator_run_and_the_phone_suite_use_these_defaults(self):
        run = open(os.path.join(EMULATOR, "run_emulator.sh"), encoding="utf-8").read()
        self.assertIn("check_switches.py\" --defaults 0.2.1", run)
        self.assertNotIn("Только локальный голос=off", run)
        flow = open(os.path.join(EMULATOR, "flows", "02-settings-defaults.yaml"), encoding="utf-8").read()
        self.assertRegex(flow, r"assertVisible:\n    checked: true\n    containsDescendants:\n      - \"Только локальный голос\"")
        self.assertRegex(flow, r"assertNotVisible:\n    checked: true\n    containsDescendants:\n      - \"Искать места в интернете")
        phone = open(os.path.join(PHONE, "run_phone.py"), encoding="utf-8").read()
        self.assertIn('check_switches.DEFAULTS["0.2.1"]', phone)


def scripts(folder):
    for root, _, files in os.walk(folder):
        for name in files:
            if name.endswith((".py", ".sh", ".ps1", ".bat", ".cmd", ".yaml", ".yml")) and "__pycache__" not in root:
                yield os.path.join(root, name)


def code_lines(path):
    """The file's lines without comments (# ... in Python, shell, YAML, PowerShell) and Python docstrings."""
    with open(path, encoding="utf-8") as f:
        lines = f.read().split("\n")
    if path.endswith(".py"):
        import ast
        for node in ast.walk(ast.parse("\n".join(lines))):
            body = getattr(node, "body", None)
            if isinstance(body, list) and body and isinstance(body[0], ast.Expr) and \
                    isinstance(getattr(body[0], "value", None), ast.Constant) and isinstance(body[0].value.value, str):
                for i in range(body[0].lineno - 1, body[0].end_lineno):
                    lines[i] = ""
    return [line for line in lines if not line.strip().startswith("#")]


class PhoneSuiteFuseTest(unittest.TestCase):
    """K21-3: golos/e2e/phone holds nothing that wipes, deletes, installs, types or confirms."""

    BANNED = [
        (r"\bpm\s+clear\b", "pm clear"),
        (r"clearState", "Maestro clearState"),
        (r"\buninstall\b", "uninstall"),
        (r"\binput\s+text\b", "typed text"),
        (r"\binput\s+tap\s+\d", "a tap at fixed coordinates"),
        (r"\bsettings\s+put\b", "settings put"),
        (r"\bsetprop\b", "setprop"),
    ]

    def test_static_no_dangerous_command_in_phone_scripts(self):
        files = list(scripts(PHONE))
        self.assertTrue(any(f.endswith("run_phone.py") for f in files))
        for path in files:
            for n, line in enumerate(code_lines(path), 1):
                for pattern, what in self.BANNED:
                    # safe_adb.py names these only inside its own lists of refused commands (regex strings).
                    if path.endswith("safe_adb.py") and ('r"' in line or "r'" in line):
                        continue
                    self.assertNotRegex(line, pattern, f"{what} in {os.path.basename(path)}:{n}: {line.strip()}")
                if not path.endswith("safe_adb.py"):
                    # rm as a command (adb shell rm, os.remove of device files) - not the word inside other words.
                    self.assertNotRegex(line, r"[\"' ]rm[\"' ]|\brm\s+-", f"rm in {os.path.basename(path)}:{n}")
                    self.assertNotIn("subprocess", line, f"{os.path.basename(path)}:{n}: adb only through safe_adb")

    def test_static_taps_only_by_safe_names(self):
        code = open(os.path.join(PHONE, "run_phone.py"), encoding="utf-8").read()
        labels = re.findall(r"tap\(root, (\"[^\"]*\"|\w+)", code)
        self.assertTrue(labels)
        consts = dict(re.findall(r"^\s*(\w+) = (\"[^\"]*\")$", code, re.M))
        for label in labels:
            value = eval(consts.get(label, label)) if not label.startswith('"') else eval(label)
            self.assertTrue(safe_adb.safe_name(value), value)
        for name in list(safe_adb.SAFE_TAPS) + list(safe_adb.SAFE_TAP_PREFIXES):
            self.assertIsNone(safe_adb.CONFIRM.search(name), name)
        # Every "input tap" in safe_adb is the one in tap_label, with computed coordinates.
        src = open(os.path.join(PHONE, "safe_adb.py"), encoding="utf-8").read()
        taps = [line for line in src.splitlines() if '"input", "tap"' in line]
        self.assertEqual(len(taps), 1)
        self.assertIn("from_tap=True", taps[0])

    def test_runtime_refusals(self):
        refused = [
            ["shell", "pm", "clear", "com.golosai.app"],
            ["shell", "rm", "-rf", "/sdcard/x"],
            ["uninstall", "com.golosai.app"],
            ["install", "-r", "x.apk"],
            ["shell", "input", "text", "hello"],
            ["shell", "input", "tap", "500", "1200"],  # not through tap_label
            ["shell", "settings", "put", "secure", "x", "1"],
            ["shell", "am", "force-stop", "com.golosai.app"],
            ["shell", "getprop", "ro.kernel.qemu;", "rm", "x"],
            ["shell", "uiautomator", "dump", "/sdcard/x.xml"],
            ["push", "a", "/sdcard/a"],
            ["shell", "cmd", "package", "uninstall", "com.golosai.app"],
            ["-s", "R58M", "shell", "pm", "clear", "com.golosai.app"],
        ]
        for args in refused:
            with self.assertRaises(safe_adb.Refused, msg=" ".join(args)):
                safe_adb.check_command(args)
        allowed = [
            ["devices", "-l"],
            ["-s", "R58M", "shell", "getprop", "ro.product.model"],
            ["shell", "dumpsys", "package", "com.golosai.app"],
            ["shell", "uiautomator", "dump", safe_adb.DUMP],
            ["exec-out", "cat", safe_adb.DUMP],
            ["exec-out", "screencap", "-p"],
            ["shell", "input", "keyevent", "KEYCODE_BACK"],
            ["shell", "input", "swipe", "540", "1680", "540", "912", "400"],
        ]
        for args in allowed:
            safe_adb.check_command(args)
        safe_adb.check_command(["shell", "input", "tap", "10", "20"], from_tap=True)

    def test_tap_label_refuses_confirmations_switches_and_unknown_names(self):
        import xml.etree.ElementTree as ET
        screen = ET.fromstring("""<hierarchy>
 <node package="com.golosai.app" clickable="false" checkable="false" bounds="[0,0][1080,2400]">
  <node package="com.golosai.app" clickable="true" checkable="false" content-desc="Разговоры" bounds="[0,0][100,100]" />
  <node package="com.golosai.app" clickable="true" checkable="false" content-desc="" bounds="[0,100][1080,250]">
   <node package="com.golosai.app" clickable="false" text="Скачать модель" bounds="[10,110][500,150]" />
   <node package="com.golosai.app" clickable="false" text="Gemma 4 под этот телефон, с Hugging Face" bounds="[10,160][500,200]" />
  </node>
  <node package="com.golosai.app" clickable="true" checkable="true" content-desc="" bounds="[900,400][1000,450]">
   <node package="com.golosai.app" clickable="false" content-desc="Рутины" bounds="[910,410][990,440]" />
  </node>
  <node package="com.golosai.app" clickable="true" checkable="false" content-desc="Да" bounds="[0,500][100,600]" />
  <node package="com.golosai.app" clickable="true" checkable="false" content-desc="Модель: gpt-5. Изменить" bounds="[0,700][300,760]" />
 </node>
</hierarchy>""")
        self.assertEqual(safe_adb.find_safe_target(screen, "Разговоры").get("bounds"), "[0,0][100,100]")
        # A navigation row: its inner text may say "Скачать", the row itself only opens the manager.
        self.assertEqual(safe_adb.find_safe_target(screen, "Gemma 4 под этот телефон, с Hugging Face").get("bounds"), "[0,100][1080,250]")
        self.assertEqual(safe_adb.find_safe_target(screen, "Модель: ").get("bounds"), "[0,700][300,760]")
        for label in ("Да", "Скачать модель", "Отправить", "Настройки"):
            with self.assertRaises(safe_adb.Refused, msg=label):
                safe_adb.find_safe_target(screen, label)
        with self.assertRaises(safe_adb.Refused):  # a switch, even under a safe name
            safe_adb.find_safe_target(screen, "Рутины")
        saved = safe_adb.SAFE_TAPS
        try:
            safe_adb.SAFE_TAPS = saved | {"Да"}
            with self.assertRaises(safe_adb.Refused):  # a confirmation, even if added to the safe names
                safe_adb.find_safe_target(screen, "Да")
        finally:
            safe_adb.SAFE_TAPS = saved

    def test_every_phone_test_says_first_what_it_will_do(self):
        code = open(os.path.join(PHONE, "run_phone.py"), encoding="utf-8").read()
        tests = re.findall(r"^def (test_\w+)\(.*?\):\n(.*?)(?=^def |\Z)", code, re.M | re.S)
        self.assertGreaterEqual(len(tests), 5)
        for name, body in tests:
            first = [line.strip() for line in body.splitlines() if line.strip()][0]
            self.assertTrue(first.startswith("plan("), f"{name} does not start with plan(): {first}")


FAKE_ADB = """#!/usr/bin/env bash
echo "$*" >> "$FAKE_LOG"
args="$*"
args="${args#-s * }"
case "$args" in
  devices*) printf 'List of devices attached\n%s\tdevice\n\n' "$FAKE_SERIAL" ;;
  "shell getprop ro.kernel.qemu") printf '%s\r\n' "$FAKE_QEMU" ;;
  "shell getprop ro.boot.qemu") printf '%s\r\n' "$FAKE_BOOT_QEMU" ;;
  "shell getprop ro.hardware") printf '%s\r\n' "$FAKE_HW" ;;
  "shell getprop ro.product.model") printf 'Phone\r\n' ;;
  *) exit 0 ;;
esac
"""


class EmulatorGuardTest(unittest.TestCase):
    """K21-3: the destructive emulator suite refuses any device that is not an emulator, before changing anything."""

    def run_with(self, serial, qemu, boot_qemu="", hw="qcom", script="run_emulator.sh"):
        tmp = tempfile.mkdtemp()
        for tool in ("adb", "maestro"):
            path = os.path.join(tmp, tool)
            with open(path, "w") as f:
                f.write(FAKE_ADB if tool == "adb" else '#!/usr/bin/env bash\necho "maestro $*" >> "$FAKE_LOG"\n')
            os.chmod(path, os.stat(path).st_mode | stat.S_IEXEC)
        log = os.path.join(tmp, "calls.log")
        env = dict(os.environ, PATH=tmp + os.pathsep + os.environ["PATH"], FAKE_LOG=log, FAKE_SERIAL=serial,
                   FAKE_QEMU=qemu, FAKE_BOOT_QEMU=boot_qemu, FAKE_HW=hw)
        env.pop("ANDROID_SERIAL", None)
        args = ["bash", os.path.join(EMULATOR, script)] + (["x.apk", os.path.join(tmp, "out")] if script == "run_emulator.sh" else [])
        p = subprocess.run(args, env=env, capture_output=True, text=True, timeout=60)
        calls = open(log).read() if os.path.exists(log) else ""
        return p.returncode, p.stdout + p.stderr, calls

    def test_a_phone_is_refused_before_anything_changes(self):
        for qemu, hw in (("0", "qcom"), ("", "qcom"), ("", "ranchu")):
            rc, out, calls = self.run_with("R58M123ABC", qemu, hw=hw)
            self.assertEqual(rc, 3, out)
            self.assertIn("REFUSED", out)
            for bad in ("install", "setprop", "root", "pm ", "maestro", "uiautomator", "logcat"):
                self.assertNotIn(bad, calls, f"{bad!r} reached the device: {calls}")

    def test_a_device_with_qemu_set_to_something_else_is_refused(self):
        rc, out, _ = self.run_with("emulator-5554", "0", boot_qemu="1", hw="ranchu", script="require_emulator.sh")
        self.assertEqual(rc, 3, out)

    def test_a_qemu_phone_lookalike_without_emulator_hardware_is_refused(self):
        rc, out, _ = self.run_with("R58M123ABC", "1", hw="qcom", script="require_emulator.sh")
        self.assertEqual(rc, 3, out)

    def test_the_emulator_passes(self):
        rc, out, _ = self.run_with("emulator-5554", "1", hw="ranchu", script="require_emulator.sh")
        self.assertEqual(rc, 0, out)
        rc, out, _ = self.run_with("emulator-5554", "", boot_qemu="1", hw="ranchu", script="require_emulator.sh")
        self.assertEqual(rc, 0, out)

    def test_static_the_guard_comes_before_the_first_device_command(self):
        lines = code_lines(os.path.join(EMULATOR, "run_emulator.sh"))
        guard = next(i for i, line in enumerate(lines) if "golos_require_emulator ||" in line)
        first = next(i for i, line in enumerate(lines) if re.search(r"(^|\s)(adb|sh_|maestro_test|wait_boot)\s", line)
                     and not re.match(r"\s*\w+\(\)", line) and not line.startswith((" ", "\t")))
        self.assertLess(guard, first)
        for path in scripts(EMULATOR):
            if path.endswith((".yaml", ".yml")):
                text = open(path, encoding="utf-8").read()
                if "clearState: true" in text:
                    self.assertIn("EMULATOR ONLY", text, path)


if __name__ == "__main__":
    unittest.main()
