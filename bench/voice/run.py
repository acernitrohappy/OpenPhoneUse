"""GOLOS K32/K41 voice bench: speech recognition accuracy and speed, speech synthesis speed, samples to listen to.

    python bench/voice/fetch.py   --models M
    python bench/voice/dataset.py --models M --work W
    python bench/voice/run.py     --models M --work W --out OUT

Every engine runs in its own process (one at a time), so its load time and peak memory are its own. Results go to
OUT/results.json, OUT/REPORT.md (tables), OUT/stt-details.md (every hypothesis) and OUT/samples/ (3 phrases per
voice, WAV). Numbers come from the machine the bench runs on (x86 CI runner, 2 threads per engine like the app);
a phone's ARM CPU is slower, see the K32 report.

GOLOS K41: test sets fleurs (read news), golos and golos-noisy (real requests to a voice assistant, clean and at
10-15 dB SNR), synth (synthetic commands with names, numbers, times, addresses, phone numbers, app names; 10-15 dB);
"commands" in the tables = golos + golos-noisy + synth together. A two-pass engine (engines.json kind two-pass) runs
the app's scheme: streaming first engine, then the second engine on the finished phrase within budget_s. Its
"phone x3 / x6" columns repeat the choice as if the second pass were 3 or 6 times slower (a mid-range or budget
phone, K32 estimate): a phrase whose second pass would miss the budget keeps the first engine's text.
"""
import argparse
import json
import os
import platform
import resource
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import textnorm  # noqa: E402

# Replies the assistant says; timed for RTF. The first three are also the listening samples.
TTS_TEXTS = [
    "Будильник поставлен на семь утра.",
    "Сообщение Анне отправлено: «Я буду через двадцать минут».",
    "Сегодня в Минске облачно, плюс три градуса, к вечеру возможен небольшой дождь.",
    "Звоню Сергею.",
    "Заряд батареи шестьдесят два процента, этого хватит примерно до вечера.",
    "Открываю Телеграм.",
    "Напоминание на завтра в девять утра: позвонить врачу.",
    "Я не расслышал. Повторите, пожалуйста, кому отправить перевод?",
    "Готово. Таймер на пятнадцать минут запущен.",
    "Нашёл три аптеки рядом, ближайшая в четырёхстах метрах.",
]
ROUND_TRIP_STT = "gigaam-v3-rnnt"  # MIT; listens to every voice's replies (intelligibility, not naturalness)


def load_cfg() -> dict:
    with open(os.path.join(HERE, "engines.json"), encoding="utf-8") as f:
        return json.load(f)


def folder(models: str, e: dict) -> str:
    return os.path.join(models, os.path.basename(e["asset"])[: -len(".tar.bz2")])


def peak_rss_mb() -> float:
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024  # Linux: KiB


def du(path: str) -> int:
    total = 0
    for root, _, files in os.walk(path):
        total += sum(os.path.getsize(os.path.join(root, f)) for f in files)
    return total


SETS = ["fleurs", "golos", "golos-noisy", "synth"]
COMMAND_SETS = ("golos", "golos-noisy", "synth")
PHONE_SLOWDOWN = (3, 6)


def phone_bytes(models: str, e: dict) -> int:
    if e["kind"] == "two-pass":
        engines = {x["id"]: x for x in load_cfg()["stt"]}
        return phone_bytes(models, engines[e["first"]]) + phone_bytes(models, engines[e["second"]])
    d = folder(models, e)
    n = sum(os.path.getsize(os.path.join(d, f)) for f in e["files"].values())
    if e["kind"] == "piper":  # espeak-ng-data goes with a Piper voice
        n += du(os.path.join(d, "espeak-ng-data"))
    return n


# ---------------------------------------------------------------- child processes

def child_baseline(_: argparse.Namespace) -> dict:
    import numpy  # noqa: F401
    import sherpa_onnx  # noqa: F401
    return {"peak_rss_mb": peak_rss_mb()}


def child_stt(a: argparse.Namespace) -> dict:
    import soundfile as sf
    import voice_engines as ve
    e = next(x for x in load_cfg()["stt"] if x["id"] == a.engine)
    if e["kind"] == "two-pass":
        return child_two_pass(a, e)
    t0 = time.perf_counter()
    rec = ve.make_stt(e, folder(a.models, e))
    load_s = time.perf_counter() - t0
    with open(a.manifest, encoding="utf-8") as f:
        items = [json.loads(line) for line in f]
    out = []
    for it in items:
        audio, sr = sf.read(it["wav"], dtype="float32")
        t = time.perf_counter()
        hyp = ve.transcribe(rec, e["kind"], audio, sr)
        dt = time.perf_counter() - t
        out.append({"id": it["id"], "set": it["set"], "cat": it.get("cat"), "ref": it["text"], "hyp": hyp,
                    "seconds": it["seconds"], "decode_s": dt,
                    # After the end of the phrase the user waits for this (a streaming engine is done by then).
                    "wait_s": 0.0 if e["kind"].startswith("online") else dt,
                    **textnorm.counts(it["text"], hyp)})
    return {"load_s": load_s, "items": out, "peak_rss_mb": peak_rss_mb()}


def choose(first: str, second: str, second_s: float, budget_s: float) -> tuple:
    """The app's rule (voice/SecondPass.kt): the second pass's text when it is not empty and came in time."""
    if second.strip() and second_s <= budget_s:
        return second, True
    return first, False


def child_two_pass(a: argparse.Namespace, e: dict) -> dict:
    """Both engines in one process (the phone holds both): first streams, second decodes the finished phrase."""
    import soundfile as sf
    import voice_engines as ve
    engines = {x["id"]: x for x in load_cfg()["stt"]}
    first, second = engines[e["first"]], engines[e["second"]]
    t0 = time.perf_counter()
    r1 = ve.make_stt(first, folder(a.models, first))
    r2 = ve.make_stt(second, folder(a.models, second))
    load_s = time.perf_counter() - t0
    with open(a.manifest, encoding="utf-8") as f:
        items = [json.loads(line) for line in f]
    out = []
    for it in items:
        audio, sr = sf.read(it["wav"], dtype="float32")
        t = time.perf_counter()
        h1 = ve.transcribe(r1, first["kind"], audio, sr)
        d1 = time.perf_counter() - t
        t = time.perf_counter()
        h2 = ve.transcribe(r2, second["kind"], audio, sr)
        d2 = time.perf_counter() - t
        hyp, used = choose(h1, h2, d2, e["budget_s"])
        row = {"id": it["id"], "set": it["set"], "cat": it.get("cat"), "ref": it["text"], "hyp": hyp,
               "first": h1, "second": h2, "second_used": used, "seconds": it["seconds"],
               "decode_s": d1 + d2, "wait_s": d2, **textnorm.counts(it["text"], hyp)}
        for k in PHONE_SLOWDOWN:
            hk, used_k = choose(h1, h2, d2 * k, e["budget_s"])
            row[f"phone{k}"] = {"second_used": used_k, **textnorm.counts(it["text"], hk)}
        out.append(row)
    return {"load_s": load_s, "items": out, "peak_rss_mb": peak_rss_mb()}


def child_tts(a: argparse.Namespace) -> dict:
    import soundfile as sf
    import voice_engines as ve
    e = next(x for x in load_cfg()["tts"] if x["id"] == a.engine)
    t0 = time.perf_counter()
    tts = ve.make_tts(e, folder(a.models, e))
    load_s = time.perf_counter() - t0
    ve.synthesize(tts, e, "Проверка.", e["voices"][0])  # warm-up, not timed
    os.makedirs(a.samples, exist_ok=True)
    rows = []
    for i, text in enumerate(TTS_TEXTS):
        t = time.perf_counter()
        audio, sr = ve.synthesize(tts, e, text, e["voices"][0])
        dt = time.perf_counter() - t
        wav = os.path.join(a.samples, f"{e['id']}-{i + 1:02d}.wav")
        sf.write(wav, audio, sr, subtype="PCM_16")
        rows.append({"text": text, "wav": wav, "synth_s": dt, "audio_s": len(audio) / sr, "sample_rate": sr})
    return {"load_s": load_s, "items": rows, "peak_rss_mb": peak_rss_mb()}


def child_listen(a: argparse.Namespace) -> dict:
    """The round-trip recognizer on WAV files listed in a JSON file: [{wav, text}]."""
    import soundfile as sf
    import voice_engines as ve
    e = next(x for x in load_cfg()["stt"] if x["id"] == a.engine)
    rec = ve.make_stt(e, folder(a.models, e))
    with open(a.manifest, encoding="utf-8") as f:
        items = json.load(f)
    out = []
    for it in items:
        audio, sr = sf.read(it["wav"], dtype="float32")
        hyp = ve.transcribe(rec, e["kind"], audio, sr)
        out.append({"wav": it["wav"], "hyp": hyp, **textnorm.counts(it["text"], hyp)})
    return {"items": out}


CHILDREN = {"baseline": child_baseline, "stt": child_stt, "tts": child_tts, "listen": child_listen}


def spawn(args: list, timeout: int = 3600) -> dict:
    cmd = [sys.executable, os.path.abspath(__file__), "--child"] + args
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if p.returncode != 0:
        tail = (p.stderr or p.stdout)[-1500:]
        return {"error": f"exit {p.returncode}: {tail}"}
    return json.loads(p.stdout.strip().splitlines()[-1])


# ---------------------------------------------------------------- report

def mb(n: float) -> str:
    return f"{n / 1e6:.0f}"


def pct(x) -> str:
    return "—" if x is None else f"{x * 100:.1f}%"


def pctl(values: list, q: float) -> float:
    if not values:
        return 0.0
    v = sorted(values)
    return v[min(len(v) - 1, int(round(q * (len(v) - 1))))]


def stt_table(cfg, res) -> list:
    lines = [
        "| Движок | Режим | WER FLEURS | WER Golos | WER Golos+шум | WER синтетика* | **WER команды** | Команды точно | RTF | Ждать после фразы, с (сред / p95) | Пик ОЗУ, МБ | На телефоне, МБ | Лицензия | Коммерция |",
        "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
        if not r:
            continue
        mode = {"two-pass": "стрим + фраза"}.get(e["kind"], "стрим" if e["kind"].startswith("online") else "фраза целиком")
        if "error" in r:
            lines.append(f"| {e['title']} | {mode} | ошибка: {r['error'][:80]!r} | | | | | | | | | | {e['license']} | {e['commercial']} |")
            continue
        g = lambda k: (r.get(k) or {})  # noqa: E731
        waits = [i["wait_s"] for i in r["items"] if i["set"] in COMMAND_SETS]
        wait = "≈0 (текст готов во время речи)" if e["kind"].startswith("online") else f"{sum(waits) / max(len(waits), 1):.2f} / {pctl(waits, 0.95):.2f}"
        lines.append(
            f"| {e['title']} | {mode} | {pct(g('fleurs').get('wer'))} | {pct(g('golos').get('wer'))} | "
            f"{pct(g('golos-noisy').get('wer'))} | {pct(g('synth').get('wer'))} | **{pct(g('commands').get('wer'))}** | "
            f"{pct(g('commands').get('exact'))} | {r['rtf']:.3f} | {wait} | {r['peak_rss_mb']:.0f} | "
            f"{mb(r['phone_bytes'])} | {e['license']} | {e['commercial']} |")
    return lines


CATS = [("apps", "приложения (рус/англ)"), ("time", "время и числа"), ("address", "адреса и места"),
        ("names", "имена, звонки, сообщения"), ("phone", "номера телефонов"), ("other", "прочие команды")]


def category_table(cfg, res) -> list:
    """WER of the command sets by category (clean and noisy together), for the engines that matter for K41."""
    lines = ["| Движок | " + " | ".join(f"{t} (n)" for _, t in CATS) + " | с шумом 10–15 дБ (n) |",
             "|---|" + "---|" * (len(CATS) + 1)]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
        if not r or "error" in r:
            continue
        if not (e.get("in_app") or "giga" in e["id"] or e["kind"] == "two-pass"):
            continue
        cells = []
        cmd = [i for i in r["items"] if i["set"] in COMMAND_SETS]
        for c, _ in CATS:
            part = [i for i in cmd if i.get("cat") == c]
            cells.append(f"{pct(textnorm.rates(part)['wer'])} ({len(part)})" if part else "—")
        noisy = [i for i in cmd if i["set"] in ("golos-noisy", "synth")]
        cells.append(f"{pct(textnorm.rates(noisy)['wer'])} ({len(noisy)})" if noisy else "—")
        lines.append(f"| {e['title']} | " + " | ".join(cells) + " |")
    return lines


def two_pass_table(cfg, res) -> list:
    lines = ["| Схема | Бюджет, с | Фраз с текстом 2-го прохода (x86) | WER команды (x86) | Откат на Vosk, телефон x3 | WER команды, x3 | Откат, телефон x6 | WER команды, x6 | Добавка ко времени, с (сред / p95 / макс, x86) |",
             "|---|---|---|---|---|---|---|---|---|"]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
        if e["kind"] != "two-pass" or not r or "error" in r:
            continue
        cmd = [i for i in r["items"] if i["set"] in COMMAND_SETS]
        n = max(len(cmd), 1)
        waits = [i["wait_s"] for i in cmd]
        row = [e["title"], f"{e['budget_s']:.1f}", f"{sum(i['second_used'] for i in cmd)}/{len(cmd)}",
               pct(textnorm.rates(cmd)["wer"])]
        for k in PHONE_SLOWDOWN:
            back = sum(1 for i in cmd if not i[f"phone{k}"]["second_used"])
            row += [f"{back}/{len(cmd)} ({back / n * 100:.0f}%)", pct(textnorm.rates([i[f"phone{k}"] for i in cmd])["wer"])]
        row.append(f"{sum(waits) / n:.2f} / {pctl(waits, 0.95):.2f} / {max(waits or [0]):.2f}")
        lines.append("| " + " | ".join(row) + " |")
    return lines


def tts_table(cfg, res) -> list:
    lines = [
        "| Движок | RTF | Загрузка, с | Пик ОЗУ, МБ | Частота, Гц | Разборчивость (CER обратного распознавания) | На телефоне, МБ | Архив, МБ | Лицензия | Коммерция | GPL в рантайме |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for e in cfg["tts"]:
        r = res["tts"].get(e["id"], {})
        if not r:
            continue  # not run (--only)
        if "error" in r:
            lines.append(f"| {e['title']} | ошибка: {r['error'][:80]!r} | | | | | | {mb(e['size'])} | {e['license']} | {e['commercial']} | {'да' if e['runtime_gpl'] else 'нет'} |")
            continue
        lines.append(
            f"| {e['title']} | {r['rtf']:.3f} | {r['load_s']:.1f} | {r['peak_rss_mb']:.0f} | {r['sample_rate']} | "
            f"{pct(r.get('round_trip_cer'))} | {mb(r['phone_bytes'])} | {mb(e['size'])} | {e['license']} | "
            f"{e['commercial']} | {'да (espeak-ng)' if e['runtime_gpl'] else 'нет'} |")
    return lines


def write_report(cfg, res, out: str) -> None:
    info = res["info"]
    fl = info.get("fleurs", {})
    lines = [
        "# GOLOS K32/K41 — стенд голоса: результаты",
        "",
        f"- Прогон: {info.get('run') or 'локально'}; коммит {info.get('commit') or '—'}; {info['date']}",
        f"- Машина: {info['cpu']}, {info['cores']} ядер; Python {info['python']}; sherpa-onnx {info['sherpa_onnx']}; 2 потока на движок, как в приложении",
        f"- Данные: FLEURS ru test (CC-BY-4.0), {res['counts'].get('fleurs', 0)} фраз живой речи"
        + (f", ревизия {fl.get('revision')} (коммит {fl.get('commit')}), SHA-256 " + ("закреплён и проверен" if fl.get('pinned') else "НЕ закреплён (напечатан в журнале)") if not fl.get('skipped') else ", пропущено (--no-fleurs)")
        + f"; Golos crowd test (SberDevices, живые голоса, запросы к голосовому помощнику; лицензия с указанием авторства, см. data.json): {res['counts'].get('golos', 0)} фраз чистых + {res['counts'].get('golos-noisy', 0)} тех же с шумом 10–15 дБ (бормотание других голосов или розовый шум)"
        + f"; синтетика: {res['counts'].get('synth', 0)} команд (имена, время, адреса, номера телефонов, приложения латиницей), озвучены синтезом + шум 10–15 дБ (*синтетика, проверка словаря, не живой голос)",
        f"- «Команды ГОЛОСА» = Golos + Golos с шумом + синтетика: {sum(res['counts'].get(k, 0) for k in COMMAND_SETS)} фраз. Нормализация: регистр, ё→е, цифры→слова, названия приложений латиницей и кириллицей — одно слово (WhatsApp = вотсап)",
        f"- Базовый процесс (Python + sherpa-onnx без модели): {res.get('baseline_rss_mb', 0):.0f} МБ ОЗУ — входит в «Пик ОЗУ»",
        "",
        "## Распознавание речи (STT)",
        "",
        "WER/CER — доля ошибок в словах/буквах после нормализации (регистр, ё→е, цифры→слова, без знаков). RTF — время распознавания / длительность звука (меньше — быстрее; 0,1 = в 10 раз быстрее реального времени).",
        "",
        *stt_table(cfg, res),
        "",
        "## Команды по категориям (WER, в скобках — число фраз)",
        "",
        *category_table(cfg, res),
        "",
        "## Двухпроходная схема: откат по времени",
        "",
        "Второй проход берётся, если он дал непустой текст за бюджет. «Телефон x3 / x6» — тот же выбор, если бы второй проход шёл в 3 / 6 раз медленнее, чем на этом сервере (средний / бюджетный телефон, оценка K32): тогда часть фраз остаётся с текстом Vosk.",
        "",
        *two_pass_table(cfg, res),
        "",
        "## Синтез речи (TTS)",
        "",
        f"RTF — время синтеза / длительность звука на {len(TTS_TEXTS)} фразах ответа (после прогрева). Разборчивость — CER, с которым {ROUND_TRIP_STT} распознаёт синтезированные фразы (естественность так не измерить — слушайте образцы).",
        "",
        *tts_table(cfg, res),
        "",
        "## Образцы для прослушивания",
        "",
    ]
    for e in cfg["tts"]:
        r = res["tts"].get(e["id"], {})
        for it in r.get("items", [])[:3]:
            lines.append(f"- `samples/{os.path.basename(it['wav'])}` — {e['title']}: «{it['text']}»")
    lines += ["", "## Не проверялись", ""] + [f"- {n['id']}: {n['why']}" for n in cfg.get("not_tested", [])]
    with open(os.path.join(out, "REPORT.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    det = ["# GOLOS K32/K41 — каждая фраза", ""]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
        if e["kind"] == "two-pass":
            det += [f"## {e['title']}", "", "| Фраза | Эталон | Vosk | 2-й проход | Взято | Ошибок слов |", "|---|---|---|---|---|---|"]
            for it in r.get("items", []):
                det.append(f"| {it['id']} | {it['ref']} | {it['first']} | {it['second']} | {'2-й' if it['second_used'] else 'Vosk'} | {it['word_errors']}/{it['words']} |")
            det.append("")
            continue
        det += [f"## {e['title']}", "", "| Фраза | Эталон | Распознано | Ошибок слов |", "|---|---|---|---|"]
        for it in r.get("items", []):
            det.append(f"| {it['id']} | {it['ref']} | {it['hyp']} | {it['word_errors']}/{it['words']} |")
        det.append("")
    with open(os.path.join(out, "stt-details.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(det) + "\n")


def cpu_name() -> str:
    try:
        with open("/proc/cpuinfo") as f:
            for line in f:
                if line.startswith("model name"):
                    return line.split(":", 1)[1].strip()
    except OSError:
        pass
    return platform.processor() or platform.machine()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--child", action="store_true")
    ap.add_argument("kind", nargs="?")
    ap.add_argument("--engine")
    ap.add_argument("--models")
    ap.add_argument("--work")
    ap.add_argument("--out")
    ap.add_argument("--manifest")
    ap.add_argument("--samples")
    ap.add_argument("--only", default="", help="engine ids, comma-separated")
    a = ap.parse_args()
    if a.child:
        print(json.dumps(CHILDREN[a.kind](a), ensure_ascii=False))
        return

    import sherpa_onnx
    cfg = load_cfg()
    only = set(filter(None, a.only.split(",")))
    os.makedirs(a.out, exist_ok=True)
    samples = os.path.join(a.out, "samples")
    manifest = os.path.join(a.work, "data", "manifest.jsonl")
    with open(manifest, encoding="utf-8") as f:
        sets = [json.loads(line)["set"] for line in f]
    fleurs_info = {}
    info_path = os.path.join(a.work, "data", "fleurs-info.json")
    if os.path.isfile(info_path):
        with open(info_path, encoding="utf-8") as f:
            fleurs_info = json.load(f)
    run = None
    if os.environ.get("GITHUB_RUN_ID"):
        run = (f"GitHub Actions №{os.environ.get('GITHUB_RUN_NUMBER')} (id {os.environ['GITHUB_RUN_ID']}), "
               f"{os.environ.get('GITHUB_SERVER_URL')}/{os.environ.get('GITHUB_REPOSITORY')}/actions/runs/{os.environ['GITHUB_RUN_ID']}")
    res = {
        "info": {"date": time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime()), "run": run,
                 "commit": os.environ.get("GITHUB_SHA"), "cpu": cpu_name(), "cores": os.cpu_count(),
                 "python": platform.python_version(), "sherpa_onnx": getattr(sherpa_onnx, "__version__", "?"),
                 "fleurs": fleurs_info},
        "counts": {s: sets.count(s) for s in set(sets)},
        "baseline_rss_mb": spawn(["baseline"]).get("peak_rss_mb", 0),
        "stt": {}, "tts": {},
    }
    for e in cfg["stt"]:
        if only and e["id"] not in only:
            continue
        print(f"STT {e['id']} ...", flush=True)
        r = spawn(["stt", "--engine", e["id"], "--models", a.models, "--manifest", manifest])
        if "error" not in r:
            items = r["items"]
            r["rtf"] = sum(i["decode_s"] for i in items) / max(sum(i["seconds"] for i in items), 1e-9)
            for s in SETS:
                part = [i for i in items if i["set"] == s]
                r[s] = textnorm.rates(part) if part else None
            part = [i for i in items if i["set"] in COMMAND_SETS]
            r["commands"] = textnorm.rates(part) if part else None
            r["phone_bytes"] = phone_bytes(a.models, e)
            print(f"    WER fleurs {pct((r['fleurs'] or {}).get('wer'))} commands {pct((r['commands'] or {}).get('wer'))} RTF {r['rtf']:.3f}", flush=True)
        else:
            print("    " + r["error"][-300:], flush=True)
        res["stt"][e["id"]] = r
    for e in cfg["tts"]:
        if only and e["id"] not in only:
            continue
        print(f"TTS {e['id']} ...", flush=True)
        r = spawn(["tts", "--engine", e["id"], "--models", a.models, "--samples", samples])
        if "error" not in r:
            items = r["items"]
            r["rtf"] = sum(i["synth_s"] for i in items) / max(sum(i["audio_s"] for i in items), 1e-9)
            r["sample_rate"] = items[0]["sample_rate"]
            r["phone_bytes"] = phone_bytes(a.models, e)
            lst = os.path.join(a.work, f"listen-{e['id']}.json")
            with open(lst, "w", encoding="utf-8") as f:
                json.dump([{"wav": i["wav"], "text": i["text"]} for i in items], f, ensure_ascii=False)
            heard = spawn(["listen", "--engine", ROUND_TRIP_STT, "--models", a.models, "--manifest", lst])
            if "error" not in heard:
                r["round_trip_cer"] = textnorm.rates(heard["items"])["cer"]
                for it, h in zip(items, heard["items"]):
                    it["heard"] = h["hyp"]
            print(f"    RTF {r['rtf']:.3f} round-trip CER {pct(r.get('round_trip_cer'))}", flush=True)
            # Keep three samples per voice; the rest were only timed.
            for it in items[3:]:
                os.remove(it["wav"])
        else:
            print("    " + r["error"][-300:], flush=True)
        res["tts"][e["id"]] = r
    with open(os.path.join(a.out, "results.json"), "w", encoding="utf-8") as f:
        json.dump(res, f, ensure_ascii=False, indent=1)
    write_report(cfg, res, a.out)
    print(open(os.path.join(a.out, "REPORT.md"), encoding="utf-8").read())


if __name__ == "__main__":
    main()
