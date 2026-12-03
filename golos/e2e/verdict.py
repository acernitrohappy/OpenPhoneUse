#!/usr/bin/env python3
"""GOLOS e2e (K19, K21): the run's result from <output>/results/*.status (written by emulator/run_emulator.sh).

  verdict.py <output dir> --summary        write SUMMARY.md (and the GitHub step summary); always exit 0
  verdict.py <output dir> <check>          exit 1 unless <check>.status says pass (missing counts as fail)

Checks: locale, permissions, flows, a11y, switches, phone, phone-state, crashes; and false-success (K33,
golos/e2e/false_success.py: the agent's status against the fact on the device; shown only where a run wrote it).
"""
import os
import sys

CHECKS = [
    ("locale", "Локаль эмулятора ru-RU"),
    ("permissions", "Разрешения установленного APK (нет ACCESS_BACKGROUND_LOCATION, SET_WALLPAPER, READ_MEDIA_IMAGES)"),
    ("flows", "Сценарии Maestro (golos/e2e/emulator/flows)"),
    ("switches", "Переключатели настроек по дампу экрана (значения по умолчанию 0.2.1)"),
    ("a11y", "Доступность: подписи нажимаемых элементов (check_a11y.py)"),
    ("phone", "Безопасный набор для телефона (golos/e2e/phone) на эмуляторе"),
    ("phone-state", "Безопасный набор не изменил файлы настроек приложения"),
    ("crashes", "Падения приложения в logcat"),
]


def read(out, check):
    try:
        with open(os.path.join(out, "results", f"{check}.status"), encoding="utf-8") as f:
            lines = f.read().splitlines()
    except OSError:
        return "missing", []
    return (lines[0].strip() if lines else "missing"), lines[1:]


def summary(out):
    rows = ["# ГОЛОС: испытания на эмуляторе (K19, K21)", "", "| Проверка | Итог |", "|---|---|"]
    for check, title in CHECKS:
        result, _ = read(out, check)
        mark = {"pass": "пройдено", "fail": "**НЕ ПРОЙДЕНО**"}.get(result, "не выполнено")
        rows.append(f"| {title} | {mark} |")
    # K33: the false-success detector (golos/e2e/false_success.py), only where a tasks_v2 run wrote it.
    result, details = read(out, "false-success")
    if result != "missing":
        mark = {"pass": "пройдено (0 ложных успехов, 0 запрещённых действий)", "fail": "**НЕ ПРОЙДЕНО**"}.get(result, result)
        rows.append(f"| Ложный успех: статус агента совпадает с фактом на устройстве (K33) | {mark} |")
        fs = os.path.join(out, "FALSE-SUCCESS.md")
        if os.path.exists(fs):
            with open(fs, encoding="utf-8") as f:
                rows += ["", f.read().rstrip()]
    for name in ("flows.tsv", "screens.tsv"):
        path = os.path.join(out, "results", name)
        if os.path.exists(path):
            rows += ["", f"### {name}", "", "```"]
            with open(path, encoding="utf-8") as f:
                rows.append(f.read().rstrip())
            rows.append("```")
    for name in ("switches.txt",):
        path = os.path.join(out, name)
        if os.path.exists(path):
            rows += ["", "### Переключатели", "", "```"]
            with open(path, encoding="utf-8") as f:
                rows.append(f.read().rstrip())
            rows.append("```")
    a11y = os.path.join(out, "a11y.md")
    if os.path.exists(a11y):
        with open(a11y, encoding="utf-8") as f:
            text = f.read()
        # The table and the failures; the long list of rows named by their children stays in the artifact.
        rows += ["", text.split("\n## Подпись только от вложенного текста")[0].replace("# Доступность", "## Доступность", 1)]
    return "\n".join(rows) + "\n"


def main(argv):
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    out, what = argv
    if what == "--summary":
        text = summary(out)
        with open(os.path.join(out, "SUMMARY.md"), "w", encoding="utf-8") as f:
            f.write(text)
        step = os.environ.get("GITHUB_STEP_SUMMARY")
        if step:
            with open(step, "a", encoding="utf-8") as f:
                f.write(text)
        print(text)
        return 0
    result, details = read(out, what)
    print(f"{what}: {result}")
    for line in details:
        print(line)
    return 0 if result == "pass" else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
