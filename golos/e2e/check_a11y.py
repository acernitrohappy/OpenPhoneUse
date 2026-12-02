#!/usr/bin/env python3
"""GOLOS e2e (K19): every tappable element on a screen has a name for TalkBack.

Reads `adb shell uiautomator dump` files and fails (exit 1) when a clickable or long-clickable node of the app has
no text and no content-desc, neither its own nor from the plain (not tappable) nodes inside it.

Why the nodes inside count: Jetpack Compose reports a `Modifier.clickable` row as one node without text, with its
Text children as separate nodes under it; TalkBack focuses the row and reads the children's text (that is what
`clickable` merging means). A tappable node inside another tappable node gets its own focus, so its text does not
name the outer one. Nodes named only through their children are listed in the report as a note, not a failure.

A dump holds only what is on screen: a row cut by the edge of its scrolling list (or of the screen) may have its text
outside the dump. Such a node without a name is listed as "clipped" (look at it on the next scroll position), not
as a failure.

Usage:
  check_a11y.py [--package com.golosai.app] [--report out.md] [--json out.json] DUMP.xml [DUMP.xml ...]
  check_a11y.py --texts DUMP.xml      print every named node (for reading a failed flow's last screen in the log)

The screen name in the report is the dump's file name without .xml. Only the standard library is used.
"""
import argparse
import json
import os
import re
import sys
import xml.etree.ElementTree as ET


def is_true(node, attr):
    return node.get(attr, "false") == "true"


def own_label(node):
    """The node's own text or content-desc (also `hint` where the dump has it), stripped; '' when none."""
    for attr in ("content-desc", "text", "hint"):
        value = (node.get(attr) or "").strip()
        if value:
            return value
    return ""


def tappable(node):
    return is_true(node, "clickable") or is_true(node, "long-clickable")


def child_label(node):
    """Text of the plain nodes inside [node], stopping at nested tappable nodes (they are focused on their own)."""
    parts = []

    def walk(n):
        for child in n:
            if child.tag != "node":
                continue
            if tappable(child):
                continue
            label = own_label(child)
            if label:
                parts.append(label)
            walk(child)

    walk(node)
    return " ".join(parts)


def describe(node):
    cls = node.get("class", "").rsplit(".", 1)[-1]
    rid = node.get("resource-id", "")
    return f"{cls}{' #' + rid if rid else ''} {node.get('bounds', '')}"


def bounds(node):
    """(left, top, right, bottom) or None."""
    m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    return tuple(int(v) for v in m.groups()) if m else None


def clipped(node, parents):
    """Whether [node] touches the top or bottom edge of its nearest scrolling ancestor, or of the screen."""
    b = bounds(node)
    if b is None:
        return False
    edges = []
    p = parents.get(node)
    while p is not None:
        if is_true(p, "scrollable") and bounds(p):
            edges.append(bounds(p))
            break
        p = parents.get(p)
    root = [n for n in parents if parents.get(n) is None]
    edges += [bounds(r) for r in root if bounds(r)]
    return any(b[1] <= e[1] + 1 or b[3] >= e[3] - 1 for e in edges)


def check_dump(path, package):
    """(screen, results) for one dump; results: list of dicts with status 'ok' | 'children' | 'missing'."""
    screen = os.path.splitext(os.path.basename(path))[0]
    root = ET.parse(path).getroot()
    parents = {}
    for parent in root.iter():
        for child in parent:
            if child.tag == "node":
                parents[child] = parent if parent.tag == "node" else None
    results = []
    for node in root.iter("node"):
        if package and node.get("package") != package:
            continue
        if not tappable(node):
            continue
        own = own_label(node)
        inner = "" if own else child_label(node)
        status = "ok" if own else ("children" if inner else ("clipped" if clipped(node, parents) else "missing"))
        results.append({
            "screen": screen,
            "status": status,
            "label": own or inner,
            "node": describe(node),
            "enabled": is_true(node, "enabled"),
            "checkable": is_true(node, "checkable"),
        })
    return screen, results


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("dumps", nargs="+", help="uiautomator dump XML files")
    ap.add_argument("--package", default="com.golosai.app", help="only nodes of this package ('' for all)")
    ap.add_argument("--report", help="write a Markdown report here")
    ap.add_argument("--json", help="write all results as JSON here")
    ap.add_argument("--texts", action="store_true", help="only print the named nodes of the dumps")
    args = ap.parse_args(argv)

    if args.texts:
        for path in args.dumps:
            for node in ET.parse(path).getroot().iter("node"):
                label = own_label(node)
                flags = "".join(f for f, a in (("C", "clickable"), ("K", "checked"), ("F", "focused")) if is_true(node, a))
                if label or flags:
                    cls = node.get("class", "").rsplit(".", 1)[-1]
                    print(f"{node.get('bounds', '')} {cls} [{flags}] {label[:100]}")
        return 0

    all_results, unreadable, screens = [], [], []
    for path in args.dumps:
        try:
            screen, results = check_dump(path, args.package)
        except (ET.ParseError, OSError) as e:
            unreadable.append(f"{path}: {e}")
            continue
        screens.append((screen, results))
        all_results.extend(results)

    missing = [r for r in all_results if r["status"] == "missing"]
    children = [r for r in all_results if r["status"] == "children"]
    cut = [r for r in all_results if r["status"] == "clipped"]
    lines = ["# Доступность: подписи нажимаемых элементов", ""]
    lines.append(f"Экранов: {len(screens)}, нажимаемых элементов: {len(all_results)}, "
                 f"без подписи: **{len(missing)}**, подпись только от вложенного текста: {len(children)}, "
                 f"обрезаны краем списка: {len(cut)}.")
    if unreadable:
        lines.append("")
        lines.append(f"Не прочитаны дампы ({len(unreadable)}): " + "; ".join(unreadable))
    lines.append("")
    lines.append("| Экран | Нажимаемых | Без подписи | Подпись от вложенного текста |")
    lines.append("|---|---|---|---|")
    for screen, results in screens:
        lines.append(f"| {screen} | {len(results)} | {sum(r['status'] == 'missing' for r in results)} | "
                     f"{sum(r['status'] == 'children' for r in results)} |")
    if missing:
        lines += ["", "## Без подписи (TalkBack не назовёт элемент)", "", "| Экран | Узел | Включён |", "|---|---|---|"]
        for r in missing:
            lines.append(f"| {r['screen']} | `{r['node']}` | {'да' if r['enabled'] else 'нет'} |")
    if cut:
        lines += ["", "## Обрезаны краем списка (текст за краем экрана, не ошибка)", "", "| Экран | Узел |", "|---|---|"]
        for r in cut:
            lines.append(f"| {r['screen']} | `{r['node']}` |")
    if children:
        lines += ["", "## Подпись только от вложенного текста (норма для Compose, для сведения)", "",
                  "| Экран | Узел | Что прочитает TalkBack |", "|---|---|---|"]
        for r in children:
            lines.append(f"| {r['screen']} | `{r['node']}` | {r['label'][:80].replace('|', '/')} |")
    report = "\n".join(lines) + "\n"

    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            f.write(report)
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump({"results": all_results, "unreadable": unreadable}, f, ensure_ascii=False, indent=1)
    print(report)
    if not screens:
        print("FAIL: no readable dumps", file=sys.stderr)
        return 1
    if missing or unreadable:
        print(f"FAIL: {len(missing)} tappable element(s) without a name, {len(unreadable)} unreadable dump(s)", file=sys.stderr)
        return 1
    print("OK: every tappable element has a name")
    return 0


if __name__ == "__main__":
    sys.exit(main())
