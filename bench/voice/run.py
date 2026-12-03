"""GOLOS K32 voice bench: speech recognition accuracy and speed, speech synthesis speed, samples to listen to.

    python bench/voice/fetch.py   --models M
    python bench/voice/dataset.py --models M --work W
    python bench/voice/run.py     --models M --work W --out OUT

Every engine runs in its own process (one at a time), so its load time and peak memory are its own. Results go to
OUT/results.json, OUT/REPORT.md (tables), OUT/stt-details.md (every hypothesis) and OUT/samples/ (3 phrases per
voice, WAV). Numbers come from the machine the bench runs on (x86 CI runner, 2 threads per engine like the app);
a phone's ARM CPU is slower, see the K32 report.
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


def phone_bytes(models: str, e: dict) -> int:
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
        out.append({"id": it["id"], "set": it["set"], "ref": it["text"], "hyp": hyp, "seconds": it["seconds"],
                    "decode_s": dt, **textnorm.counts(it["text"], hyp)})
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


def stt_table(cfg, res) -> list:
    lines = [
        "| Движок | Режим | WER FLEURS | CER FLEURS | WER команды* | Команды точно* | RTF | Загрузка, с | Пик ОЗУ, МБ | На телефоне, МБ | Архив, МБ | Лицензия | Коммерция |",
        "|---|---|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
        mode = "стрим" if e["kind"].startswith("online") else "фраза целиком"
        if "error" in r:
            lines.append(f"| {e['title']} | {mode} | ошибка: {r['error'][:80]!r} | | | | | | | | {mb(e['size'])} | {e['license']} | {e['commercial']} |")
            continue
        f, c = r.get("fleurs") or {}, r.get("commands") or {}
        lines.append(
            f"| {e['title']} | {mode} | {pct(f.get('wer'))} | {pct(f.get('cer'))} | {pct(c.get('wer'))} | "
            f"{pct(c.get('exact'))} | {r['rtf']:.3f} | {r['load_s']:.1f} | {r['peak_rss_mb']:.0f} | "
            f"{mb(r['phone_bytes'])} | {mb(e['size'])} | {e['license']} | {e['commercial']} |")
    return lines


def tts_table(cfg, res) -> list:
    lines = [
        "| Движок | RTF | Загрузка, с | Пик ОЗУ, МБ | Частота, Гц | Разборчивость (CER обратного распознавания) | На телефоне, МБ | Архив, МБ | Лицензия | Коммерция | GPL в рантайме |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for e in cfg["tts"]:
        r = res["tts"].get(e["id"], {})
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
        "# GOLOS K32 — стенд голоса: результаты",
        "",
        f"- Прогон: {info.get('run') or 'локально'}; коммит {info.get('commit') or '—'}; {info['date']}",
        f"- Машина: {info['cpu']}, {info['cores']} ядер; Python {info['python']}; sherpa-onnx {info['sherpa_onnx']}; 2 потока на движок, как в приложении",
        f"- Данные: FLEURS ru test (CC-BY-4.0), {res['counts'].get('fleurs', 0)} фраз живой речи"
        + (f", ревизия {fl.get('revision')} (коммит {fl.get('commit')}), SHA-256 " + ("закреплён и проверен" if fl.get('pinned') else "НЕ закреплён (напечатан в журнале)") if not fl.get('skipped') else ", пропущено (--no-fleurs)")
        + f"; команды: {res['counts'].get('commands', 0)} фраз, озвучены синтезом + шум 20 дБ (*синтетика, оценка словаря команд, не живой голос)",
        f"- Базовый процесс (Python + sherpa-onnx без модели): {res.get('baseline_rss_mb', 0):.0f} МБ ОЗУ — входит в «Пик ОЗУ»",
        "",
        "## Распознавание речи (STT)",
        "",
        "WER/CER — доля ошибок в словах/буквах после нормализации (регистр, ё→е, цифры→слова, без знаков). RTF — время распознавания / длительность звука (меньше — быстрее; 0,1 = в 10 раз быстрее реального времени).",
        "",
        *stt_table(cfg, res),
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

    det = ["# GOLOS K32 — каждая фраза", ""]
    for e in cfg["stt"]:
        r = res["stt"].get(e["id"], {})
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
            for s in ("fleurs", "commands"):
                part = [i for i in items if i["set"] == s]
                r[s] = textnorm.rates(part) if part else None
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
