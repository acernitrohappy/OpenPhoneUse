#!/usr/bin/env python3
"""GOLOS e2e (K19): a settings switch has the expected state in uiautomator dumps.

A switch is a node with checkable="true" named NAME: its own content-desc or text, or (as Compose reports PuSwitch,
ui/theme/Controls.kt, in a uiautomator dump) the content-desc of a plain node inside it. Each expectation is NAME=on or NAME=off; the first dump that has the switch
decides. Exit 1 when a switch is missing from every dump or has the other state.

Usage:
  check_switches.py --expect "Голосовое подтверждение=on" --expect "Разрешить облачную модель=off" DUMP.xml ...
"""
import argparse
import os
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from check_a11y import child_label, own_label  # noqa: E402


def find_switch(path, name):
    """'on' / 'off' for the switch called [name] in the dump at [path], or None when it is not there."""
    for node in ET.parse(path).getroot().iter("node"):
        if node.get("checkable") != "true":
            continue
        if name in ((node.get("content-desc") or "").strip(), (node.get("text") or "").strip()) or \
                (not own_label(node) and child_label(node) == name):
            return "on" if node.get("checked") == "true" else "off"
    return None


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("dumps", nargs="+")
    ap.add_argument("--expect", action="append", default=[], help='"NAME=on" or "NAME=off"')
    args = ap.parse_args(argv)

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
