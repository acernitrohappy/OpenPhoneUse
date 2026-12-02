#!/usr/bin/env python3
"""GOLOS e2e (K19, K21): a settings switch has the expected state in uiautomator dumps.

A switch is a node with checkable="true" named NAME: its own content-desc or text, or (as Compose reports PuSwitch,
ui/theme/Controls.kt, in a uiautomator dump) the content-desc of a plain node inside it. A name may go on with the
state ("Искать места в интернете off", ui/settings/NudgeSettingsScreen.kt): NAME followed by a space matches too.
Each expectation is NAME=on or NAME=off; the first dump that has the switch decides. Exit 1 when a switch is missing
from every dump or has the other state.

Usage:
  check_switches.py --expect "Голосовое подтверждение=on" --expect "Разрешить облачную модель=off" DUMP.xml ...
  check_switches.py --defaults 0.2.1 DUMP.xml ...      the defaults of a clean install of that version
"""
import argparse
import os
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from check_a11y import child_label, own_label  # noqa: E402


# The switches of a clean install, by version (golos/RELIZ-*.md, OTCHET-K20). 0.2.1 (K20): "Только локальный голос"
# on (audit finding 5), "Искать места в интернете" in "Помощь заранее" off (finding 6).
DEFAULTS = {
    "0.2.1": {
        "Голосовое подтверждение": "on",
        "Только локальный голос": "on",
        "Разрешить облачную модель": "off",
        "Искать места в интернете": "off",
    },
}


def named(label, name):
    return label == name or label.startswith(name + " ")


def find_switch(path, name):
    """'on' / 'off' for the switch called [name] in the dump at [path], or None when it is not there."""
    for node in ET.parse(path).getroot().iter("node"):
        if node.get("checkable") != "true":
            continue
        if named((node.get("content-desc") or "").strip(), name) or named((node.get("text") or "").strip(), name) or \
                (not own_label(node) and named(child_label(node), name)):
            return "on" if node.get("checked") == "true" else "off"
    return None


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("dumps", nargs="+")
    ap.add_argument("--expect", action="append", default=[], help='"NAME=on" or "NAME=off"')
    ap.add_argument("--defaults", choices=sorted(DEFAULTS), help="expect the defaults of this version")
    args = ap.parse_args(argv)
    if args.defaults:
        args.expect = [f"{k}={v}" for k, v in DEFAULTS[args.defaults].items()] + args.expect

    failed = 0
    for item in args.expect:
        name, _, want = item.rpartition("=")
        if want not in ("on", "off") or not name:
            print(f"bad expectation: {item!r}", file=sys.stderr)
            return 2
        seen = None
        where = None
        for path in args.dumps:
            try:
                seen = find_switch(path, name)
            except (ET.ParseError, OSError):
                continue
            if seen is not None:
                where = path
                break
        if seen is None:
            print(f"FAIL  {name}: switch not found in any dump")
            failed += 1
        elif seen != want:
            print(f"FAIL  {name}: {seen}, expected {want} ({where})")
            failed += 1
        else:
            print(f"OK    {name}: {seen} ({where})")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
