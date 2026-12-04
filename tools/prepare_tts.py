"""Prepare bundled offline voices. Development tool; never runs in the Android app.

Usage: python tools/prepare_tts.py [--offline]
Downloads are pinned by SHA-256. Keep .tts-cache to build without a network.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import shutil
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".tts-cache"
FILES = json.loads((Path(__file__).with_name("tts-downloads.json")).read_text())

PIPER_VOICES = (
    (
        "vits-piper-ru_RU-irina-medium.tar.bz2",
        "vits-piper-ru_RU-irina-medium",
        "ru_RU-irina-medium.onnx",
        "irina-tokens.txt",
        "irina-MODEL_CARD",
        True,  # extract shared espeak-ng-data once
    ),
    (
        "vits-piper-ru_RU-ruslan-medium.tar.bz2",
        "vits-piper-ru_RU-ruslan-medium",
        "ru_RU-ruslan-medium.onnx",
        "ruslan-tokens.txt",
        "ruslan-MODEL_CARD",
        False,
    ),
)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def safe_extract_file(archive, member, dest_path):
    if not member.isfile() or member.size > 200 * 1024 * 1024:
        raise SystemExit(f"Unexpected archive entry: {member.name}")
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    temporary = dest_path.with_name(dest_path.name + ".part")
    with archive.extractfile(member) as source, temporary.open("wb") as out:
        shutil.copyfileobj(source, out)
    temporary.replace(dest_path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    CACHE.mkdir(exist_ok=True)
    for entry in FILES:
        target = CACHE / entry["file"]
        if not target.exists():
            if args.offline:
                raise SystemExit(f"Missing {target}; run once without --offline.")
            temporary = target.with_suffix(target.suffix + ".part")
            print(f"Downloading {entry['file']}", flush=True)
            with urllib.request.urlopen(entry["url"], timeout=180) as response, temporary.open("wb") as out:
                shutil.copyfileobj(response, out)
            if digest(temporary) != entry["sha256"]:
                temporary.unlink()
                raise SystemExit(f"SHA-256 mismatch: {target.name}")
            temporary.replace(target)
        if target.stat().st_size != entry["bytes"] or digest(target) != entry["sha256"]:
            raise SystemExit(f"Invalid cached file: {target}. Remove it and retry.")

    # Clean out any legacy supertonic assets so APK stays lean.
    legacy = CACHE / "assets" / "tts" / "supertonic-3"
    if legacy.exists():
        shutil.rmtree(legacy)

    destination = CACHE / "assets" / "tts" / "piper-ru"
    destination.mkdir(parents=True, exist_ok=True)
    marker = destination / ".ready"
    marker.unlink(missing_ok=True)

    for archive_name, prefix, onnx_name, tokens_out, card_out, extract_espeak in PIPER_VOICES:
        with tarfile.open(CACHE / archive_name, "r:bz2") as archive:
            safe_extract_file(archive, archive.getmember(f"{prefix}/{onnx_name}"), destination / onnx_name)
            safe_extract_file(archive, archive.getmember(f"{prefix}/tokens.txt"), destination / tokens_out)
            safe_extract_file(archive, archive.getmember(f"{prefix}/MODEL_CARD"), destination / card_out)
            if extract_espeak:
                espeak_prefix = f"{prefix}/espeak-ng-data/"
                espeak_dest = destination / "espeak-ng-data"
                if espeak_dest.exists():
                    shutil.rmtree(espeak_dest)
                for member in archive.getmembers():
                    if not member.name.startswith(espeak_prefix) or not member.isfile():
                        continue
                    rel = PurePosixPath(member.name[len(espeak_prefix):])
                    if rel.is_absolute() or ".." in rel.parts:
                        raise SystemExit(f"Unsafe archive path: {member.name}")
                    safe_extract_file(archive, member, espeak_dest.joinpath(*rel.parts))

    combined = ":".join(entry["sha256"] for entry in FILES[1:])
    marker.write_text(combined, encoding="ascii")
    print(f"Offline TTS assets ready: {destination}")


if __name__ == "__main__":
    main()
