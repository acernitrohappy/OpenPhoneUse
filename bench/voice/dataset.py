"""Builds the test speech of the GOLOS voice bench (K32): data/manifest.jsonl with one utterance per line.

    python bench/voice/dataset.py --models DIR --work DIR [--no-fleurs]

1. FLEURS ru (real read speech, CC-BY-4.0): data.json names the files; their SHA-256 is checked when pinned there
   (and printed either way). The first [count] distinct sentences of the test split that are 2-12 s long and
   written only in Cyrillic letters are taken, in file order, so every run uses the same ones.
2. Assistant commands (commands.txt): spoken by the TTS voices in data.json in turn, with white noise at
   [snr_db] (fixed seed). This is synthetic speech: the report keeps it apart from FLEURS.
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


def commands(cfg: dict, engines: dict, models: str, work: str) -> list:
    import voice_engines as ve
    with open(os.path.join(HERE, cfg["file"]), encoding="utf-8") as f:
        phrases = [line.strip() for line in f if line.strip() and not line.startswith("#")]
    out = os.path.join(work, "data", "commands")
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(cfg["seed"])
    loaded = {}
    items = []
    for i, text in enumerate(phrases):
        eid, sid = cfg["voices"][i % len(cfg["voices"])]
        e = engines[eid]
        if eid not in loaded:
            loaded[eid] = ve.make_tts(e, os.path.join(models, os.path.basename(e["asset"])[:-8]))
        audio, sr = ve.synthesize(loaded[eid], e, text, sid)
        peak = float(np.max(np.abs(audio))) or 1.0
        audio = audio / peak * 0.7
        noise = rng.standard_normal(len(audio)).astype(np.float32)
        p_sig = float(np.mean(audio ** 2)) or 1e-9
        noise *= np.sqrt(p_sig / (10 ** (cfg["snr_db"] / 10)) / float(np.mean(noise ** 2)))
        pad = np.zeros(int(sr * 0.3), dtype=np.float32)
        mixed = np.concatenate([pad, audio + noise, pad])
        dest = os.path.join(out, f"cmd{i + 1:02d}-{eid}-{sid}.wav")
        sf.write(dest, np.clip(mixed, -1, 1), sr, subtype="PCM_16")
        items.append({"id": f"commands/{i + 1:02d}", "set": "commands", "wav": dest, "text": text,
                      "voice": f"{eid}#{sid}", "seconds": len(mixed) / sr})
    return items


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--work", required=True)
    ap.add_argument("--no-fleurs", action="store_true", help="only the synthetic commands (offline check)")
    a = ap.parse_args()
    with open(os.path.join(HERE, "data.json"), encoding="utf-8") as f:
        cfg = json.load(f)
    with open(os.path.join(HERE, "engines.json"), encoding="utf-8") as f:
        engines = {e["id"]: e for e in json.load(f)["tts"]}
    items, info = ([], {"skipped": True}) if a.no_fleurs else fleurs(cfg["fleurs"], a.work)
    items += commands(cfg["commands"], engines, a.models, a.work)
    os.makedirs(os.path.join(a.work, "data"), exist_ok=True)
    with open(os.path.join(a.work, "data", "manifest.jsonl"), "w", encoding="utf-8") as f:
        for i in items:
            f.write(json.dumps(i, ensure_ascii=False) + "\n")
    with open(os.path.join(a.work, "data", "fleurs-info.json"), "w", encoding="utf-8") as f:
        json.dump(info, f, ensure_ascii=False, indent=1)
    print(f"{len(items)} utterances: {sum(i['set'] == 'fleurs' for i in items)} FLEURS, "
          f"{sum(i['set'] == 'commands' for i in items)} commands", flush=True)


if __name__ == "__main__":
    main()
