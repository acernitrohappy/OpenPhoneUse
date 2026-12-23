#!/usr/bin/env python3
"""GOLOS e2e (K21): safe tests for the owner's own phone. Windows, macOS or Linux, Python 3 and adb (platform-tools).

  python golos/e2e/phone/run_phone.py [--adb PATH] [--serial SERIAL] [--out FOLDER] [--yes]

What the tests do: read the phone's and the app's state (model, Android, GOLOS version, its permissions), open the
main GOLOS screens with taps on their buttons, take a uiautomator dump and a screenshot of each, check that every
tappable element has a name for TalkBack (check_a11y.py), and read the settings switches (check_switches.py).

What they never do: clear the app's data, delete or download models, install or uninstall anything, type text, change
a setting (no switch or choice is ever tapped), send a message, call, or answer any question or confirmation of the
app. Every adb command goes through safe_adb.py, which refuses anything else. If the app shows a question (the
first-start voice models offer, the notification sorting notice), the tests stop and ask you to answer it yourself.

Each test first prints what it will do. The results go to the output folder: REPORT.md, dumps/*.xml and *.png
(screen contents, including your conversation titles: keep them to yourself), a11y.md, permissions.md, switches.txt.
Exit code: 0 all passed, 1 a check failed, 2 stopped before the end (no phone, locked screen, a question open...).
"""
import argparse
import datetime
import os
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(1, os.path.dirname(HERE))

import check_a11y  # noqa: E402
import check_permissions  # noqa: E402
import check_switches  # noqa: E402
from safe_adb import PKG, Adb, Refused  # noqa: E402

DEFAULTS = check_switches.DEFAULTS["0.2.1"]

# Questions of the app the tests never answer: they stop and the owner answers them.
QUESTIONS = {
    "Голос остаётся на телефоне": "предложение скачать голосовые модели (первый запуск)",
    "Уведомления сортирует ИИ": "сообщение о сортировке уведомлений",
    # GOLOS K36: the first-run setup; the owner finishes or skips it ("Пропустить") on the phone.
    "Настроим Lucirion Voice": "мастер первого запуска",
}


class Stop(Exception):
    """The run cannot go on safely; the message says what the owner should do."""


def say(text=""):
    print(text, flush=True)


def plan(number, title, will, wont):
    say()
    say(f"== Тест {number}. {title}")
    say(f"   Что сделаю: {will}")
    say(f"   Чего не сделаю: {wont}")


def texts(root):
    out = []
    if root is None:
        return out
    for node in root.iter("node"):
        for a in ("content-desc", "text"):
            v = (node.get(a) or "").strip()
            if v:
                out.append(v)
    return out


def has(root, label):
    return any(t == label or t.startswith(label) for t in texts(root))


def app_on_screen(root):
    return root is not None and any(n.get("package") == PKG for n in root.iter("node"))


def screen_size(root):
    for node in root.iter("node"):
        m = re.match(r"\[0,0\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if m:
            return int(m.group(1)), int(m.group(2))
    return 1080, 2400


class Phone:
    def __init__(self, adb, out):
        self.adb, self.out = adb, out
        self.dumps = []

    def look(self):
        root, raw = self.adb.dump()
        if root is not None:
            for title, what in QUESTIONS.items():
                if has(root, title):
                    raise Stop(f"ГОЛОС показывает окно «{title}» ({what}). Тесты на такие вопросы не отвечают: "
                               "ответьте на него сами на телефоне и запустите тесты снова.")
        return root

    def wait_for(self, label, tries=12):
        for _ in range(tries):
            root = self.look()
            if root is not None and has(root, label):
                return root
            time.sleep(0.8)
        raise Stop(f"не дождался на экране «{label}»")

    def tap(self, root, label, then):
        self.adb.tap_label(root, label)
        time.sleep(0.8)
        return self.wait_for(then)

    # GOLOS K36: Settings is longer (the brain card, the groups), so up to 30 swipes of a third of the screen.
    def scroll_to(self, label, tries=30):
        root = self.look()
        for _ in range(tries):
            if root is not None and has(root, label):
                return root
            w, h = screen_size(root) if root is not None else (1080, 2400)
            self.adb.swipe_up(w, h)
            time.sleep(0.8)
            root = self.look()
        raise Stop(f"не нашёл «{label}», прокручивая экран")

    def is_home(self, root):
        # The chat screen: its composer and menu button, and nothing over it (the drawer, a sheet, a sub-screen).
        if root is None or not has(root, "Спросите что угодно") or not has(root, "Разговоры"):
            return False
        drawer = has(root, "Рутины") and has(root, "Настройки")
        return not drawer and not has(root, "Назад") and not has(root, "Глубина рассуждений")

    def home(self):
        """Back to the GOLOS chat screen with Back (never a tap). Stops when it cannot get there in a few steps."""
        for _ in range(6):
            root = self.look()
            if self.is_home(root):
                return root
            if not app_on_screen(root):
                raise Stop("на экране не ГОЛОС (телефон заблокирован или открыто другое приложение). "
                           "Разблокируйте телефон, откройте ГОЛОС и запустите тесты снова.")
            self.adb.back()
            time.sleep(0.8)
        raise Stop("не смог вернуться на главный экран ГОЛОС кнопкой «Назад»")

    def save(self, name, root):
        os.makedirs(os.path.join(self.out, "dumps"), exist_ok=True)
        root2, raw = self.adb.dump()  # a fresh dump, as the screen is now
        path = os.path.join(self.out, "dumps", f"{name}.xml")
        with open(path, "w", encoding="utf-8") as f:
            f.write(raw if root2 is not None else "")
        with open(os.path.join(self.out, "dumps", f"{name}.png"), "wb") as f:
            f.write(self.adb.screenshot())
        if root2 is not None:
            self.dumps.append(path)
        say(f"   снят экран: {name}")


def pick_device(adb):
    listing = adb.run(["devices", "-l"])
    devices = [line.split()[0] for line in listing.splitlines()[1:] if re.search(r"\sdevice(\s|$)", line)]
    unauthorized = [line.split()[0] for line in listing.splitlines()[1:] if "unauthorized" in line]
    return devices, unauthorized, listing


def test_device(adb, args, report):
    plan(1, "Телефон и приложение",
         "прочитаю модель, версию Android, серийный номер, установлен ли ГОЛОС и его версию",
         "ничего не меняю на телефоне")
    devices, unauthorized, listing = pick_device(adb)
    say(listing.strip())
    if unauthorized and not devices:
        raise Stop("телефон не разрешил отладку: посмотрите на его экран и нажмите «Разрешить», затем снова.")
    if not devices:
        raise Stop("телефон не найден: проверьте кабель и «Отладку по USB».")
    if args.serial:
        if args.serial not in devices:
            raise Stop(f"устройства {args.serial} нет среди подключённых: {', '.join(devices)}")
    elif len(devices) > 1:
        raise Stop("подключено несколько устройств: укажите нужное, --serial <номер из списка выше>.")
    else:
        args.serial = devices[0]
    adb.serial = args.serial
    info = {
        "серийный номер": args.serial,
        "производитель": adb.prop("ro.product.manufacturer"),
        "модель": adb.prop("ro.product.model"),
        "Android": f"{adb.prop('ro.build.version.release')} (API {adb.prop('ro.build.version.sdk')})",
        "эмулятор": "да" if adb.prop("ro.kernel.qemu") == "1" or adb.prop("ro.boot.qemu") == "1" else "нет",
    }
    for k, v in info.items():
        say(f"   {k}: {v}")
    if not args.yes:
        answer = input(f"   Это ваш телефон {info['производитель']} {info['модель']} ({args.serial})? Введите да и Enter: ")
        if answer.strip().lower() not in ("да", "yes", "y", "д"):
            raise Stop("остановлено: телефон не подтверждён.")
    if "package:" not in adb.shell(f"pm path {PKG}"):
        raise Stop(f"ГОЛОС ({PKG}) на телефоне не установлен.")
    dumpsys = adb.shell(f"dumpsys package {PKG}")
    version = re.search(r"versionName=(\S+)", dumpsys)
    info["версия ГОЛОС"] = version.group(1) if version else "?"
    say(f"   версия ГОЛОС: {info['версия ГОЛОС']}")
    report.append(("Телефон и приложение", "пройдено", "; ".join(f"{k}: {v}" for k, v in info.items())))
    return dumpsys


def test_permissions(dumpsys, out, report):
    plan(2, "Разрешения ГОЛОС",
         "сравню список разрешений приложения (dumpsys package) с запрещёнными: ACCESS_BACKGROUND_LOCATION, "
         "SET_WALLPAPER, READ_MEDIA_IMAGES",
         "не выдаю и не отзываю разрешения")
    path = os.path.join(out, "dumpsys-package.txt")
    with open(path, "w", encoding="utf-8") as f:
        f.write(dumpsys)
    rc = check_permissions.main(["--dumpsys", path, "--report", os.path.join(out, "permissions.md")])
    report.append(("Разрешения", "пройдено" if rc == 0 else "НЕ ПРОЙДЕНО", "permissions.md"))
    return rc == 0


def launch(adb):
    adb.shell("input keyevent KEYCODE_WAKEUP")
    found = adb.shell(f"cmd package resolve-activity --brief -c android.intent.category.LAUNCHER {PKG}")
    activity = [line.strip() for line in found.splitlines() if line.strip().startswith(PKG + "/")]
    if not activity:
        raise Stop("не нашёл главный экран ГОЛОС на телефоне.")
    adb.shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {activity[-1]}")
    time.sleep(2)


def test_screens(phone, report):
    plan(3, "Главные экраны ГОЛОС",
         "открою ГОЛОС и по очереди его экраны: главный, список разговоров, рутины, выбор модели, настройки "
         "(начало, «Помощь заранее», голос, конфиденциальность, конец), менеджер моделей; с каждого сниму дамп и "
         "картинку; назад — кнопкой «Назад»",
         "не нажимаю переключатели, «Скачать», «Сохранить», «Да» и другие подтверждения, ничего не ввожу и не отправляю")
    launch(phone.adb)
    root = phone.home()
    phone.save("home", root)

    root = phone.tap(root, "Разговоры", "Настройки")
    phone.save("drawer", root)
    root = phone.tap(root, "Рутины", "Назад")
    phone.save("routines", root)
    root = phone.home()

    root = phone.tap(root, "Модель: ", "Глубина рассуждений")
    phone.save("model-sheet", root)
    phone.adb.back()
    time.sleep(0.8)
    root = phone.home()

    def settings():
        r = phone.tap(phone.home(), "Разговоры", "Настройки")
        return phone.tap(r, "Настройки", "Модель по умолчанию")

    root = settings()
    phone.save("settings-top", root)
    for label, name in (("Только локальный голос", "settings-voice"), ("Разрешить облачную модель", "settings-privacy"),
                        ("Лицензии открытого ПО", "settings-bottom")):
        root = phone.scroll_to(label)
        # GOLOS K36: one more swipe, so the row of the label (its switch) is not cut by the bottom of the list.
        w, h = screen_size(root)
        phone.adb.swipe_up(w, h)
        time.sleep(0.8)
        more = phone.look()
        root = more if more is not None and has(more, label) else phone.scroll_to(label)
        phone.save(name, root)

    nudges = "Подсказывает до того, как вы спросите · сводка, выход, ответы, годовщины"
    settings()
    root = phone.scroll_to(nudges)
    root = phone.tap(root, nudges, "Помощь заранее")
    root = phone.scroll_to("Искать места в интернете")
    # K88: as above, one more swipe: the switch of the last row can be cut by the bottom of the list.
    w, h = screen_size(root)
    phone.adb.swipe_up(w, h)
    time.sleep(0.8)
    more = phone.look()
    phone.save("nudges", more if more is not None and has(more, "Искать места в интернете") else root)

    manager = "Gemma 4 под этот телефон, с Hugging Face"
    root = settings()
    root = phone.scroll_to(manager)
    root = phone.tap(root, manager, "Языковая модель")
    phone.save("model-manager-top", root)
    root = phone.scroll_to("Скачать Supertonic 3")
    phone.save("model-manager-voice", root)
    phone.home()
    report.append(("Экраны", "пройдено", f"снято экранов: {len(phone.dumps)}"))


def test_a11y(phone, out, report):
    plan(4, "Доступность экранов",
         "проверю по снятым дампам, что у каждого нажимаемого элемента ГОЛОС есть подпись для TalkBack",
         "на телефоне ничего не делаю: только читаю файлы")
    if not phone.dumps:
        report.append(("Доступность", "НЕ ПРОЙДЕНО", "нет дампов"))
        return False
    rc = check_a11y.main(["--package", PKG, "--report", os.path.join(out, "a11y.md"), *phone.dumps])
    report.append(("Доступность", "пройдено" if rc == 0 else "НЕ ПРОЙДЕНО", "a11y.md"))
    return rc == 0


def test_switches(phone, out, report):
    plan(5, "Переключатели настроек",
         "прочитаю по дампам положения: " + ", ".join(f"«{k}»" for k in DEFAULTS) +
         " и сравню со значениями по умолчанию 0.2.1",
         "переключатели не трогаю; отличие от умолчания — не ошибка (вы могли поменять сами), а пометка")
    lines, missing = [], 0
    for name, want in DEFAULTS.items():
        seen = None
        for path in phone.dumps:
            seen = check_switches.find_switch(path, name)
            if seen is not None:
                break
        if seen is None:
            lines.append(f"НЕТ   {name}: не найден на снятых экранах")
            missing += 1
        elif seen == want:
            lines.append(f"OK    {name}: {seen} (по умолчанию {want})")
        else:
            lines.append(f"ИНАЧЕ {name}: {seen}, по умолчанию {want} — изменено на этом телефоне")
    for line in lines:
        say("   " + line)
    with open(os.path.join(out, "switches.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    report.append(("Переключатели", "пройдено" if missing == 0 else "НЕ ПРОЙДЕНО", "; ".join(lines)))
    return missing == 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--adb", default="adb", help="path to adb (adb.exe) from platform-tools")
    ap.add_argument("--serial", help="the phone's serial number from `adb devices` (needed if several are connected)")
    ap.add_argument("--out", help="output folder (default: golos-phone-<date-time> here)")
    ap.add_argument("--yes", action="store_true", help="do not ask to confirm the phone (the emulator run in CI)")
    args = ap.parse_args(argv)
    out = args.out or f"golos-phone-{datetime.datetime.now():%Y%m%d-%H%M%S}"
    os.makedirs(out, exist_ok=True)

    say("ГОЛОС: безопасные тесты на телефоне (golos/e2e/phone).")
    say("Только читают и открывают экраны. Не стирают данные, не удаляют и не скачивают модели, не меняют настройки,")
    say("ничего не вводят, не отправляют, не звонят и не отвечают «да». Не трогайте телефон, пока идут тесты.")
    say(f"Результаты: {os.path.abspath(out)}")

    adb = Adb(args.adb, None)
    report, ok, stopped = [], True, None
    try:
        dumpsys = test_device(adb, args, report)
        ok &= test_permissions(dumpsys, out, report)
        phone = Phone(adb, out)
        try:
            test_screens(phone, report)
        finally:
            if phone.dumps:
                ok &= test_a11y(phone, out, report)
                ok &= test_switches(phone, out, report)
    except Stop as e:
        stopped = str(e)
    except Refused as e:  # a bug in these tests: safe_adb refused a command; nothing unsafe was sent
        stopped = f"safe_adb отказал команде (ошибка самих тестов, на телефон ничего не отправлено): {e}"

    lines = ["# ГОЛОС: безопасные тесты на телефоне", "", f"Время: {datetime.datetime.now():%Y-%m-%d %H:%M}", "",
             "| Тест | Итог | Подробности |", "|---|---|---|"]
    lines += [f"| {t} | {r} | {d.replace('|', '/')} |" for t, r, d in report]
    if stopped:
        lines += ["", f"**Остановлено:** {stopped}"]
    with open(os.path.join(out, "REPORT.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    say()
    say("\n".join(lines))
    if stopped:
        return 2
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
