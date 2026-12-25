#!/usr/bin/env python3
"""Download the 32-bit armv7 sherpa-onnx TTS engine APK and extract its voice model.

Usage:
  python tools/tts/fetch_tts_engine.py --out E:/肥鱼不乐园/tts-engine/xiaoya.apk
  python tools/tts/fetch_tts_engine.py --out E:/肥鱼不乐园/tts-engine/xiaoya.apk --extract

The APK contains the Chinese Piper voice ``vits-piper-zh_CN-xiao_ya-medium``.
``--extract`` writes its model files to assets/tts/xiao_ya/ next to this repo.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import sys
import urllib.request
import zipfile

URL = (
    "https://hf-mirror.com/csukuangfj2/sherpa-onnx-apk/resolve/main/"
    "tts-engine-new/2.0.4/sherpa-onnx-2.0.4-armeabi-v7a-zho-tts-engine-"
    "vits-piper-zh_CN-xiao_ya-medium.apk"
)
SHA256 = "f295bd6118b659aec5590c37f5086043400b42221e4b0d649dbe0af51313ecf4"
ASSET_PREFIX = "assets/vits-piper-zh_CN-xiao_ya-medium/"
DEFAULT_OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "assets", "tts", "xiao_ya")


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def download(url: str, dst: str) -> None:
    os.makedirs(os.path.dirname(os.path.abspath(dst)), exist_ok=True)
    tmp = dst + ".part"
    req = urllib.request.Request(url, headers={"User-Agent": "watchagent-tts-fetch/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as out:
        total = int(resp.headers.get("Content-Length") or 0)
        done = 0
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            done += len(chunk)
            if total:
                print(f"\r{done * 100 // total:3d}% {done}/{total}", end="", flush=True)
    print()
    os.replace(tmp, dst)


def extract(apk: str, dst: str) -> None:
    os.makedirs(dst, exist_ok=True)
    with zipfile.ZipFile(apk) as z:
        names = [n for n in z.namelist() if n.startswith(ASSET_PREFIX) and not n.endswith("/")]
        if not names:
            raise SystemExit("no voice model found under " + ASSET_PREFIX)
        for n in names:
            target = os.path.join(dst, os.path.basename(n))
            with z.open(n) as src, open(target, "wb") as out:
                shutil.copyfileobj(src, out)
            print("extracted", target)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="E:/肥鱼不乐园/tts-engine/xiaoya.apk", help="APK destination path")
    ap.add_argument("--extract", action="store_true", help="extract voice model to assets/tts/xiao_ya/")
    ap.add_argument("--extract-dir", default=DEFAULT_OUT)
    args = ap.parse_args()

    if os.path.exists(args.out):
        digest = sha256_file(args.out)
        if digest != SHA256:
            print(f"existing file sha256 mismatch: {digest}; re-downloading", file=sys.stderr)
            os.remove(args.out)
    if not os.path.exists(args.out):
        print("downloading", URL)
        try:
            download(URL, args.out)
        except Exception as e:
            raise SystemExit(f"download failed: {e}")
    digest = sha256_file(args.out)
    if digest != SHA256:
        raise SystemExit(f"sha256 mismatch: got {digest}, expected {SHA256}")
    print("APK OK:", args.out, digest)
    if args.extract:
        extract(args.out, args.extract_dir)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
