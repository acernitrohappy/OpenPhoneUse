#!/usr/bin/env python3
"""Self-tests of the K19 check scripts, on small made-up dumps. Run: python3 -I golos/e2e/test_checks.py"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import check_a11y  # noqa: E402
import check_permissions  # noqa: E402
import check_switches  # noqa: E402

DUMP = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
 <node index="0" text="" class="android.widget.FrameLayout" package="com.phoneuse" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][1080,2400]">
  <node index="0" text="" class="android.view.View" package="com.phoneuse" content-desc="Назад" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][100,100]" />
  <node index="1" text="" class="android.view.View" package="com.phoneuse" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,100][1080,250]">
   <node index="0" text="Скачать модель" class="android.widget.TextView" package="com.phoneuse" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,110][500,150]" />
  </node>
  <node index="2" text="" class="android.view.View" package="com.phoneuse" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,250][1080,400]">
   <node index="0" text="" class="android.view.View" package="com.phoneuse" content-desc="Внутренняя кнопка" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,260][100,300]" />
  </node>
  <node index="3" text="" class="android.view.View" package="com.phoneuse" content-desc="Голосовое подтверждение" clickable="true" long-clickable="false" checkable="true" checked="true" enabled="true" bounds="[900,400][1000,450]" />
  <node index="4" text="" class="android.view.View" package="com.phoneuse" content-desc="Разрешить облачную модель" clickable="true" long-clickable="false" checkable="true" checked="false" enabled="true" bounds="[900,500][1000,550]" />
  <node index="5" text="Разрешить облачную модель" class="android.widget.TextView" package="com.phoneuse" content-desc="" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[10,500][800,550]" />
  <node index="7" text="" class="android.view.View" package="com.phoneuse" content-desc="" clickable="true" long-clickable="false" checkable="true" checked="false" enabled="true" bounds="[900,600][1000,650]">
   <node index="0" text="" class="android.view.View" package="com.phoneuse" content-desc="Только локальный голос" clickable="false" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[910,610][990,640]" />
  </node>
  <node index="8" text="" class="android.view.View" package="com.phoneuse" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[42,2331][1038,2400]" />
  <node index="6" text="" class="android.widget.ImageView" package="com.android.systemui" content-desc="" clickable="true" long-clickable="false" checkable="false" checked="false" enabled="true" bounds="[0,0][10,10]" />
 </node>
</hierarchy>
"""

DUMPSYS = """Packages:
  Package [com.phoneuse] (abc):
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
        _, results = check_a11y.check_dump(path, "com.phoneuse")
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
        aapt = "package: com.phoneuse\nuses-permission: name='android.permission.READ_MEDIA_IMAGES'\n"
        self.assertEqual(check_permissions.main(["--dumpsys", write(DUMPSYS, ".txt"), "--aapt", write(aapt, ".txt")]), 1)

    def test_not_installed_fails(self):
        self.assertEqual(check_permissions.main(["--dumpsys", write("Unable to find package: com.phoneuse\n", ".txt")]), 1)


if __name__ == "__main__":
    unittest.main()
