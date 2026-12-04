"""Builds the test speech of the GOLOS voice bench (K32, K41): data/manifest.jsonl with one utterance per line.

    python bench/voice/dataset.py --models DIR --work DIR [--no-fleurs] [--no-golos]

1. FLEURS ru (real read speech, CC-BY-4.0), set "fleurs": data.json names the files; their SHA-256 is checked when
   pinned there (and printed either way). The first [count] distinct sentences of the test split that are 2-12 s
   long and written only in Cyrillic letters are taken, in file order, so every run uses the same ones.
2. Golos crowd test (SberDevices, real voices, requests to a voice assistant; GOLOS K41), set "golos": one Parquet
   file of a Hugging Face mirror at a fixed commit, size and SHA-256 checked. Utterances are sorted by their file
   name and picked by category (apps, time and numbers, addresses, names and messages, other commands) up to the
   quota of each, so every run uses the same ones. Every [noisy_every]-th also goes into set "golos-noisy" mixed
   with noise at a random 10-15 dB SNR (fixed seed): babble made of other Golos voices, or pink noise.
3. Assistant commands (commands-k41.txt), set "synth": spoken by the TTS voices in data.json in turn, with white or
   pink noise at 10-15 dB SNR (fixed seed). This is synthetic speech: the report keeps it apart.
"""
import argparse
import csv
import io
import json
import os
import re
import sys
import tarfile
import urllib.request

import numpy as np
import soundfile as sf

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from fetch import sha256_of, download  # noqa: E402

CYRILLIC = re.compile(r"^[а-яё ]+$")


def fleurs(cfg: dict, work: str) -> list:
    raw = os.path.join(work, "fleurs-raw")
    os.makedirs(raw, exist_ok=True)
    base = cfg["repo"] + cfg["revision"] + "/"
    info = {"revision": cfg["revision"], "pinned": True}
    try:  # The commit behind the revision, printed for pinning data.json.
        with urllib.request.urlopen("https://huggingface.co/api/datasets/google/fleurs/revision/" + cfg["revision"], timeout=60) as r:
            info["commit"] = json.load(r).get("sha")
    except Exception as ex:  # noqa: BLE001
        info["commit"] = f"unknown ({ex.__class__.__name__})"
    paths = {}
    for key in ("tsv", "audio"):
        p = os.path.join(raw, os.path.basename(cfg[key]))
        if not os.path.isfile(p):
            print(f"download {cfg[key]}", flush=True)
            download(base + cfg[key], p)
        digest = sha256_of(p)
        want = cfg.get(key + "_sha256")
        info[key + "_sha256"] = digest
        if want is None:
            info["pinned"] = False
            print(f"NOT PINNED {cfg[key]} sha256 {digest} size {os.path.getsize(p)}", flush=True)
        elif want != digest:
            os.remove(p)
            sys.exit(f"{cfg[key]}: sha256 {digest} != data.json {want} - deleted, stopping")
        else:
            print(f"ok  {cfg[key]} sha256 {digest}", flush=True)
        paths[key] = p
    print(f"FLEURS revision {cfg['revision']} commit {info['commit']}", flush=True)

    rows = []
    with open(paths["tsv"], encoding="utf-8", newline="") as f:
        for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            if len(row) < 6:
                continue
            _id, name, raw_text, text, _, samples = row[:6]
            try:
                seconds = int(samples) / 16000
            except ValueError:
                continue
            rows.append((name, raw_text, text.strip(), seconds))
    rows.sort()
    chosen, seen = {}, set()
    for name, raw_text, text, seconds in rows:
        if len(chosen) >= cfg["count"]:
            break
        if text in seen or not CYRILLIC.match(text) or not cfg["min_s"] <= seconds <= cfg["max_s"]:
            continue
        seen.add(text)
        chosen[name] = text
    out = os.path.join(work, "data", "fleurs")
    os.makedirs(out, exist_ok=True)
    items = []
    # Only the chosen members are read; names are checked, nothing is extracted by its own path.
    with tarfile.open(paths["audio"], "r|gz") as t:
        for m in t:
            name = os.path.basename(m.name)
            if not m.isfile() or name not in chosen:
                continue
            data = t.extractfile(m).read()
            audio, sr = sf.read(io.BytesIO(data), dtype="float32")
            dest = os.path.join(out, re.sub(r"[^A-Za-z0-9_.-]", "_", name))
            sf.write(dest, audio, sr, subtype="PCM_16")
            items.append({"id": "fleurs/" + name, "set": "fleurs", "wav": dest, "text": chosen[name],
                          "seconds": len(audio) / sr})
    items.sort(key=lambda i: i["id"])
    if len(items) < cfg["count"]:
        print(f"warning: only {len(items)} FLEURS utterances found", flush=True)
    return items, info


def add_noise(audio: np.ndarray, noise: np.ndarray, snr_db: float) -> np.ndarray:
    """[audio] + [noise] (looped or cut to its length) scaled to [snr_db] below the speech power."""
    if len(noise) < len(audio):
        noise = np.tile(noise, int(np.ceil(len(audio) / max(len(noise), 1))))
    noise = noise[: len(audio)].astype(np.float32)
    p_sig = float(np.mean(audio ** 2)) or 1e-9
    p_noise = float(np.mean(noise ** 2)) or 1e-9
    return audio + noise * np.sqrt(p_sig / (10 ** (snr_db / 10)) / p_noise)


def pink(n: int, rng) -> np.ndarray:
    """Pink (1/f) noise: white noise shaped in the frequency domain."""
    spec = np.fft.rfft(rng.standard_normal(n))
    f = np.arange(len(spec))
    f[0] = 1
    return np.fft.irfft(spec / np.sqrt(f), n).astype(np.float32)


def read_commands(path: str) -> list:
    """(category, reference, spoken) from commands-k41.txt: "reference | spoken", "# [category]" before a group."""
    out, cat = [], "other"
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            m = re.match(r"^#\s*\[(\w+)\]", line)
            if m:
                cat = m.group(1)
                continue
            if not line or line.startswith("#"):
                continue
            ref, _, spoken = (p.strip() for p in line.partition("|"))
            out.append((cat, ref, spoken or ref))
    return out


def commands(cfg: dict, engines: dict, models: str, work: str) -> list:
    import voice_engines as ve
    phrases = read_commands(os.path.join(HERE, cfg["file"]))
    out = os.path.join(work, "data", "commands")
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(cfg["seed"])
    lo, hi = cfg["snr_db"]
    loaded = {}
    items = []
    for i, (cat, text, spoken) in enumerate(phrases):
        eid, sid = cfg["voices"][i % len(cfg["voices"])]
        e = engines[eid]
        if eid not in loaded:
            loaded[eid] = ve.make_tts(e, os.path.join(models, os.path.basename(e["asset"])[:-8]))
        audio, sr = ve.synthesize(loaded[eid], e, spoken, sid)
        peak = float(np.max(np.abs(audio))) or 1.0
        audio = audio / peak * 0.7
        snr = float(rng.uniform(lo, hi))
        kind = "pink" if i % 2 else "white"
        noise = pink(len(audio), rng) if kind == "pink" else rng.standard_normal(len(audio)).astype(np.float32)
        pad = np.zeros(int(sr * 0.3), dtype=np.float32)
        mixed = np.concatenate([pad, add_noise(audio, noise, snr), pad])
        dest = os.path.join(out, f"cmd{i + 1:02d}-{eid}-{sid}.wav")
        sf.write(dest, np.clip(mixed, -1, 1), sr, subtype="PCM_16")
        items.append({"id": f"synth/{i + 1:02d}", "set": "synth", "cat": cat, "wav": dest, "text": text,
                      "voice": f"{eid}#{sid}", "noise": f"{kind} {snr:.1f} dB", "seconds": len(mixed) / sr})
    return items


# Categories of Golos requests, tried in this order; a request goes to the first that matches.
GOLOS_CATS = [
    ("apps", r"\b(ютуб\w*|ютюб\w*|вотсап\w*|ватсап\w*|вацап\w*|телеграм\w*|инстаграм\w*|спотифай|яндекс\w*|гугл\w*|"
             r"вайбер\w*|скайп\w*|тик ток|тикток\w*|фейсбук\w*|вконтакте|кинопоиск\w*|окко|айфон\w*|андроид\w*|"
             r"блютуз\w*|вайфай|нетфликс\w*|зум\w*|смс|приложени\w*)\b"),
    ("time", r"\b(час|часа|часов|минут\w*|секунд\w*|утра|вечера|будильник\w*|таймер\w*|ноль|один|одна|два|две|три|"
             r"четыре|пять|шесть|семь|восемь|девять|десять|\w+надцать|двадцать|тридцать|сорок|пятьдесят|"
             r"шестьдесят|семьдесят|восемьдесят|девяносто|сто|двести|триста|тысяч\w*|завтра|понедельник\w*|"
             r"вторник\w*|сред[уаы]|четверг\w*|пятниц\w*|суббот\w*|воскресень\w*)\b"),
    ("address", r"\b(улиц\w*|проспект\w*|переул\w*|площад\w*|шоссе|бульвар\w*|набережн\w*|метро|станци\w*|"
                r"аэропорт\w*|вокзал\w*|адрес\w*|маршрут\w*|доехать|добраться|дом|квартир\w*)\b"),
    ("names", r"\b(позвони\w*|набери|набрать|напиши|написать|отправ\w*|сообщени\w*|контакт\w*|звонок|"
              r"мам\w*|пап\w*)\b"),
    ("other", r"^(включи|выключи|открой|поставь|найди|покажи|сделай|запусти|расскажи|скажи|какая|какой|сколько)\b"),
]


def golos_category(text: str):
    for cat, pattern in GOLOS_CATS:
        if re.search(pattern, text):
            return cat
    return None


def golos(cfg: dict, work: str) -> list:
    import pyarrow.parquet as pq
    raw = os.path.join(work, "golos-raw")
    os.makedirs(raw, exist_ok=True)
    p = os.path.join(raw, os.path.basename(cfg["file"]))
    if not os.path.isfile(p):
        print(f"download {cfg['file']} ({cfg['size'] / 1e6:.0f} MB)", flush=True)
        download(cfg["repo"] + cfg["revision"] + "/" + cfg["file"], p)
    size, digest = os.path.getsize(p), sha256_of(p)
    if size != cfg["size"] or digest != cfg["sha256"]:
        os.remove(p)
        sys.exit(f"{cfg['file']}: size {size} sha256 {digest} != data.json {cfg['size']} {cfg['sha256']} - deleted, stopping")
    print(f"ok  {cfg['file']} sha256 {digest}", flush=True)
    table = pq.read_table(p, columns=["audio", "transcription"]).to_pylist()
    rows = sorted(
        ((r["audio"].get("path") or "", r["transcription"] or "", r["audio"]["bytes"]) for r in table),
        key=lambda r: r[0],
    )
    quota = dict(cfg["quota"])
    chosen, rest, seen = [], [], set()
    for path, text, data in rows:
        t = " ".join(text.lower().replace("ё", "е").split())
        cat = golos_category(t) if len(t.split()) >= cfg["min_words"] and t not in seen else None
        if cat is None or quota.get(cat, 0) <= 0:
            if len(rest) < 200:
                rest.append(data)
            continue
        audio, sr = sf.read(io.BytesIO(data), dtype="float32")
        if audio.ndim > 1:
            audio = audio.mean(axis=1)
        if sr != 16000 or not cfg["min_s"] <= len(audio) / sr <= cfg["max_s"]:
            continue
        seen.add(t)
        quota[cat] -= 1
        chosen.append((path, text.strip(), cat, audio, sr))
        if sum(quota.values()) <= 0:
            break
    left = {k: v for k, v in quota.items() if v > 0}
    if left:
        print(f"warning: Golos categories not filled: {left}", flush=True)
    out = os.path.join(work, "data", "golos")
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(cfg["seed"])
    babble_src = [sf.read(io.BytesIO(d), dtype="float32")[0] for d in rest[:60]]
    lo, hi = cfg["snr_db"]
    items = []
    for i, (path, text, cat, audio, sr) in enumerate(chosen):
        name = re.sub(r"[^A-Za-z0-9_.-]", "_", os.path.basename(path) or f"golos{i:03d}.wav")
        dest = os.path.join(out, f"{i + 1:03d}-{name}")
        sf.write(dest, audio, sr, subtype="PCM_16")
        base = {"text": text, "cat": cat, "source": path, "seconds": len(audio) / sr}
        items.append({"id": f"golos/{i + 1:03d}", "set": "golos", "wav": dest, **base})
        if i % cfg["noisy_every"] == 0:
            snr = float(rng.uniform(lo, hi))
            if i % (2 * cfg["noisy_every"]) == 0 and len(babble_src) >= 3:
                picks = rng.choice(len(babble_src), 3, replace=False)
                parts = [babble_src[k] for k in picks]
                n = max(len(x) for x in parts)
                noise = sum(np.pad(x, (0, n - len(x)), mode="wrap") for x in parts)
                kind = "babble"
            else:
                noise, kind = pink(len(audio), rng), "pink"
            noisy = np.clip(add_noise(audio, noise, snr), -1, 1)
            ndest = os.path.join(out, f"{i + 1:03d}-noisy-{name}")
            sf.write(ndest, noisy, sr, subtype="PCM_16")
            items.append({"id": f"golos-noisy/{i + 1:03d}", "set": "golos-noisy", "wav": ndest,
                          "noise": f"{kind} {snr:.1f} dB", **base})
    counts = {}
    for it in items:
        if it["set"] == "golos":
            counts[it["cat"]] = counts.get(it["cat"], 0) + 1
    print(f"Golos: {sum(counts.values())} utterances {counts}, "
          f"{sum(i['set'] == 'golos-noisy' for i in items)} with noise", flush=True)
    return items


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--work", required=True)
    ap.add_argument("--no-fleurs", action="store_true", help="skip FLEURS (offline check)")
    ap.add_argument("--no-golos", action="store_true", help="skip Golos (offline check)")
    a = ap.parse_args()
    with open(os.path.join(HERE, "data.json"), encoding="utf-8") as f:
        cfg = json.load(f)
    with open(os.path.join(HERE, "engines.json"), encoding="utf-8") as f:
        engines = {e["id"]: e for e in json.load(f)["tts"]}
    items, info = ([], {"skipped": True}) if a.no_fleurs else fleurs(cfg["fleurs"], a.work)
    if not a.no_golos:
        items += golos(cfg["golos"], a.work)
    items += commands(cfg["commands"], engines, a.models, a.work)
    os.makedirs(os.path.join(a.work, "data"), exist_ok=True)
    with open(os.path.join(a.work, "data", "manifest.jsonl"), "w", encoding="utf-8") as f:
        for i in items:
            f.write(json.dumps(i, ensure_ascii=False) + "\n")
    with open(os.path.join(a.work, "data", "fleurs-info.json"), "w", encoding="utf-8") as f:
        json.dump(info, f, ensure_ascii=False, indent=1)
    sets = {}
    for i in items:
        sets[i["set"]] = sets.get(i["set"], 0) + 1
    print(f"{len(items)} utterances: {sets}", flush=True)


if __name__ == "__main__":
    main()
