#!/usr/bin/env python3
"""Self-tests of the K22 host scripts, without a device. Run: python3 -I golos/e2e/agent/test_agent_e2e.py"""
import glob
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import agent_e2e  # noqa: E402
import verdict_agent  # noqa: E402

LOGCAT = """\
12-02 10:00:01.000  100  120 I PU_TRACE: step=1 call=open_app args={"package":"com.android.settings"} -> OK|# Screen|app: com.android.settings
12-02 10:00:03.000  100  120 I PU_TRACE: step=2 call=scroll args={"direction":"down"} -> OK
12-02 10:00:05.000  100  100 D PhoneUse: DEBUG_STOP
12-02 10:00:06.000  100  120 I PU_TRACE: step=3 call=scroll args={"direction":"down"} -> OK
"""


class AgentE2eTest(unittest.TestCase):
    def test_trace_and_stop(self):
        calls = agent_e2e.trace_calls(LOGCAT)
        self.assertEqual([c[2] for c in calls], ["open_app", "scroll", "scroll"])
        stop = agent_e2e.stop_line(LOGCAT)
        self.assertEqual(stop, 2)
        self.assertEqual([c[2] for c in calls if c[0] > stop], ["scroll"])
        self.assertTrue(calls[0][4].startswith("OK|# Screen"))

    def test_content_rows_keep_commas_in_values(self):
        text = "Row: 0 address=5551234, body=Привет, ты где?, date=1700000000000\nRow: 1 address=+15550000, body=, date=1"
        rows = agent_e2e.rows(text)
        self.assertEqual(rows[0]["body"], "Привет, ты где?")
        self.assertEqual(rows[0]["address"], "5551234")
        self.assertEqual(rows[1]["body"], "")
        self.assertEqual(agent_e2e.digits("+7 900 123-45-67"), "79001234567")

    def test_scripts_are_valid_and_fully_substituted(self):
        values = {"CONTACTS": "com.android.contacts", "SMS": "com.google.android.apps.messaging",
                  "SMS_TEXT": agent_e2e.SMS_TEXT, "SMS_TEXT_PART": agent_e2e.SMS_TEXT_PART, **agent_e2e.MSG}
        names = sorted(os.path.basename(p) for p in glob.glob(os.path.join(agent_e2e.HERE, "scripts", "*.json")))
        self.assertGreaterEqual(len(names), 10)
        for name in names:
            text = agent_e2e.script(name, values)
            data = json.loads(text)
            self.assertTrue(data["steps"], name)
            # Only the scripted model's own "$label" stays.
            self.assertNotRegex(text.replace("$label", ""), r"\$[A-Z_]+", name)
            for step in data["steps"]:
                for call in step.get("calls", []):
                    self.assertIn("name", call, name)

    def test_every_scenario_is_wired(self):
        self.assertEqual([f.__name__ for f in agent_e2e.LEVEL_A], ["s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "s10", "s11"])

    def test_quick_scenario_reads_the_alarm_clock(self):
        out = ("Next alarm clock information:\n  user:0 pendingSend:false time:1796360400000 = 2026-12-04 07:00:00 = +10h\n")
        self.assertEqual(agent_e2e.alarm_times(out), ["07:00"])
        self.assertEqual(agent_e2e.alarm_times("nothing"), [])
        self.assertEqual([p[1] for p in agent_e2e.QUICK_PARTS], ["Открой контакты", "Разбуди меня в 7", "Засеки 5 минут"])

    def test_result_and_verdict(self):
        with tempfile.TemporaryDirectory() as out:
            sc = agent_e2e.Scenario(out, "s9", "test")
            sc.check("fine", True, "")
            sc.check("engine fault", False, "detail", kind="engine")
            res = sc.result()
            self.assertEqual(res["verdict"], "fail")
            self.assertEqual(res["engine_findings"], 1)
            self.assertEqual(verdict_agent.main(["v", out, "s9"]), 1)
            sc2 = agent_e2e.Scenario(out, "s10", "test")
            sc2.check("fine", True, "")
            sc2.result()
            self.assertEqual(verdict_agent.main(["v", out, "s10"]), 0)
            self.assertEqual(verdict_agent.main(["v", out, "missing"]), 1)
            text = agent_e2e.summary(out, [res], "A")
            self.assertIn("**НЕ ПРОЙДЕН**", text)
            self.assertEqual(verdict_agent.main(["v", out, "--summary"]), 0)


if __name__ == "__main__":
    unittest.main()
