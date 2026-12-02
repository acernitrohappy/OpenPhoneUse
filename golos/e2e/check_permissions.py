#!/usr/bin/env python3
"""GOLOS e2e (K19): permissions the installed app must not ask for (GOLOS K06).

Reads the output of `adb shell dumpsys package com.golosai.app` (and, optionally, `aapt2 dump permissions` of the APK)
and fails (exit 1) when a forbidden permission is requested. The merged manifest counts, so a permission added by
a library is caught too.

Usage:
  check_permissions.py --dumpsys dumpsys.txt [--aapt aapt.txt] [--report out.md]
"""
import argparse
import re
import sys

FORBIDDEN = [
    "android.permission.ACCESS_BACKGROUND_LOCATION",
    "android.permission.SET_WALLPAPER",
    "android.permission.READ_MEDIA_IMAGES",
]


def requested_from_dumpsys(text):
    """The permissions under 'requested permissions:' of the package's section."""
    out, inside = [], False
    for line in text.splitlines():
        stripped = line.strip()
        if stripped == "requested permissions:":
            inside = True
            continue
        if inside:
            # The block ends at the next heading ("install permissions:", "User 0: ...").
            if not stripped or stripped.endswith(":") or not re.match(r"^[A-Za-z0-9_.]+([:,]|$)", stripped):
                if out:
                    break
                continue
            out.append(stripped.split(":")[0].split(",")[0].strip())
    return out


def requested_from_aapt(text):
    """aapt2 dump permissions: lines like "uses-permission: name='android.permission.INTERNET'"."""
    return re.findall(r"uses-permission(?:-sdk-23)?: name='([^']+)'", text)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dumpsys", required=True)
    ap.add_argument("--aapt")
    ap.add_argument("--report")
    args = ap.parse_args(argv)

    with open(args.dumpsys, encoding="utf-8", errors="replace") as f:
        dumpsys = f.read()
    sources = {"dumpsys package": requested_from_dumpsys(dumpsys)}
    if args.aapt:
        with open(args.aapt, encoding="utf-8", errors="replace") as f:
            sources["aapt2 (APK)"] = requested_from_aapt(f.read())

    lines = ["# Разрешения установленного приложения", ""]
    failed = False
    if not sources["dumpsys package"]:
        lines.append("**FAIL**: в выводе dumpsys нет списка requested permissions (приложение не установлено?)")
        failed = True
    for source, perms in sources.items():
        lines.append(f"## {source}: {len(perms)}")
        lines.append("")
        for p in sorted(set(perms)):
            lines.append(f"- {p}")
        lines.append("")
    lines.append("## Запрещённые (K06)")
    lines.append("")
    for p in FORBIDDEN:
        # Anywhere in the dumpsys text, not only in the parsed block: stricter if the format changes.
        found = [s for s, perms in sources.items() if p in perms] + (["dumpsys (текст)"] if p in dumpsys else [])
        if found:
            failed = True
            lines.append(f"- **FAIL** {p}: найдено ({', '.join(sorted(set(found)))})")
        else:
            lines.append(f"- OK {p}: нет")
    report = "\n".join(lines) + "\n"
    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            f.write(report)
    print(report)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
