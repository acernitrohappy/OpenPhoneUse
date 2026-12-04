"""Downloads the engines of engines.json, checks size and SHA-256, unpacks them (GOLOS K32 voice bench).

    python bench/voice/fetch.py --models DIR [--only id1,id2]

An archive whose size or SHA-256 differs from engines.json is deleted and the run stops: nothing unchecked is
unpacked. Unpacking uses tarfile's "data" filter (no links out of the folder, no absolute paths, no devices).
"""
import argparse
import hashlib
import json
import os
import sys
import tarfile
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def sha256_of(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def download(url: str, path: str) -> None:
    tmp = path + ".part"
    with urllib.request.urlopen(url, timeout=120) as r, open(tmp, "wb") as f:
        while True:
            block = r.read(1 << 20)
            if not block:
                break
            f.write(block)
    os.replace(tmp, path)


def fetch(e: dict, release: str, models: str) -> str:
    """The unpacked folder of [e], downloading and checking it first when needed."""
    name = os.path.basename(e["asset"])
    folder = os.path.join(models, name[: -len(".tar.bz2")])
    if os.path.isfile(os.path.join(folder, ".verified")):
        return folder
    archive = os.path.join(models, name)
    if not os.path.isfile(archive):
        print(f"download {name} ({e['size'] / 1e6:.1f} MB)", flush=True)
        download(release + e["asset"], archive)
    size, digest = os.path.getsize(archive), sha256_of(archive)
    if size != e["size"] or digest != e["sha256"]:
        os.remove(archive)
        sys.exit(f"{name}: size {size} sha256 {digest} != engines.json {e['size']} {e['sha256']} - deleted, stopping")
    print(f"ok  {name} sha256 {digest}", flush=True)
    with tarfile.open(archive, "r:bz2") as t:
        t.extractall(models, filter="data")
    os.remove(archive)
    missing = [f for f in e["files"].values() if not os.path.isfile(os.path.join(folder, f))]
    if missing:
        sys.exit(f"{name}: files missing after unpacking: {missing}")
    with open(os.path.join(folder, ".verified"), "w") as f:
        f.write(digest + "\n")
    return folder


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--only", default="")
    a = ap.parse_args()
    with open(os.path.join(HERE, "engines.json"), encoding="utf-8") as f:
        cfg = json.load(f)
    only = set(filter(None, a.only.split(",")))
    if only:
        # GOLOS K41: a two-pass scheme needs both its engines, and the test commands need their TTS voices.
        for e in cfg["stt"]:
            if e["id"] in only and e["kind"] == "two-pass":
                only |= {e["first"], e["second"]}
        with open(os.path.join(HERE, "data.json"), encoding="utf-8") as f:
            only |= {v[0] for v in json.load(f)["commands"]["voices"]}
    os.makedirs(a.models, exist_ok=True)
    for e in cfg["stt"] + cfg["tts"]:
        if e["kind"] == "two-pass":
            continue  # made of other engines
        if not only or e["id"] in only:
            fetch(e, cfg["release"], a.models)


if __name__ == "__main__":
    main()
