"""Prepare bundled offline voices (TeraTTSv2 + Silero Stress + RUAccent). Development tool; never runs in the Android app.

Usage: python tools/prepare_tts.py [--offline]
Downloads are pinned by SHA-256. Keep .tts-cache to build without a network.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import urllib.request
import zipfile

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".tts-cache"
FILES = json.loads((Path(__file__).with_name("tts-downloads.json")).read_text())
TERATTS = json.loads((Path(__file__).with_name("teratts-downloads.json")).read_text())
TERATTS_CACHE = CACHE / "teratts"

CURL = shutil.which("curl.exe") or shutil.which("curl")

def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def download_file(url: str, temporary: Path) -> None:
    if CURL:
        for attempt in range(1, 13):
            cmd = [
                CURL,
                "-fSL",
                "--http1.1",
                "--retry", "3",
                "--retry-delay", "2",
                "--speed-limit", "4096",
                "--speed-time", "30",
                "--connect-timeout", "30",
                "-C", "-",
                "-o", str(temporary),
                url,
            ]
            result = subprocess.run(cmd, capture_output=True, text=True)
            if result.returncode == 0:
                return
            if attempt == 12:
                raise RuntimeError(f"curl failed ({result.returncode}): {result.stderr[-500:].strip()}")
            print(f"Retry {attempt}/12 for {temporary.name} (exit {result.returncode})", flush=True)
        return

    with urllib.request.urlopen(url, timeout=180) as response, temporary.open("wb") as out:
        shutil.copyfileobj(response, out, 1 << 20)


def fetch(target: Path, url: str, size: int, sha256: str, offline: bool) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    if not target.exists():
        if offline:
            raise SystemExit(f"Missing {target}; run once without --offline.")
        temporary = target.with_name(target.name + ".part")
        print(f"Downloading {target.relative_to(CACHE)} ({size / 1e6:.1f} MB)", flush=True)
        try:
            download_file(url, temporary)
        except Exception:
            if temporary.exists() and temporary.stat().st_size == 0:
                temporary.unlink()
            raise
        actual = digest(temporary)
        if actual != sha256:
            temporary.unlink(missing_ok=True)
            raise SystemExit(f"SHA-256 mismatch for {target.name}: got {actual}, expected {sha256}")
        temporary.replace(target)
    if target.stat().st_size != size or digest(target) != sha256:
        raise SystemExit(f"Invalid cached file: {target}. Remove it and retry.")


def build_slim_sherpa_aar(src_aar: Path, dst_aar: Path) -> None:
    """Strip bundled libonnxruntime.so from sherpa-onnx AAR so onnxruntime-android owns it."""
    if dst_aar.exists() and dst_aar.stat().st_mtime >= src_aar.stat().st_mtime:
        return
    temporary = dst_aar.with_name(dst_aar.name + ".part")
    with zipfile.ZipFile(src_aar, "r") as zin, zipfile.ZipFile(temporary, "w", zipfile.ZIP_DEFLATED) as zout:
        for info in zin.infolist():
            if info.filename.endswith("/libonnxruntime.so"):
                continue
            zout.writestr(info, zin.read(info.filename))
    temporary.replace(dst_aar)
    print(f"Built slim AAR: {dst_aar.name}", flush=True)


def write_accents_bin(src_gz: Path, dst_bin: Path) -> None:
    """Write sorted mmap-friendly binary table (BMTA) for RUAccent accents dictionary."""
    if dst_bin.exists() and dst_bin.stat().st_mtime >= src_gz.stat().st_mtime:
        return
    with gzip.open(src_gz, "rt", encoding="utf-8") as f:
        data = json.load(f)
    data["о"] = "+о"

    records = []
    for key, accented in data.items():
        key_bytes = key.encode("utf-8")
        if len(key_bytes) > 255:
            continue
        positions = []
        plain_index = 0
        for ch in accented:
            if ch == "+":
                if plain_index <= 255:
                    positions.append(plain_index)
            else:
                plain_index += 1
        if not positions:
            continue
        records.append((key_bytes, bytes([len(positions)] + positions)))

    records.sort(key=lambda item: item[0])
    count = len(records)
    header_size = 8 + count * 4
    offsets = bytearray(count * 4)
    body = bytearray()
    for i, (key_bytes, pos_bytes) in enumerate(records):
        struct.pack_into("<I", offsets, i * 4, header_size + len(body))
        body.append(len(key_bytes))
        body.extend(key_bytes)
        body.extend(pos_bytes)

    dst_bin.parent.mkdir(parents=True, exist_ok=True)
    temporary = dst_bin.with_name(dst_bin.name + ".part")
    with temporary.open("wb") as out:
        out.write(b"BMTA")
        out.write(struct.pack("<I", count))
        out.write(offsets)
        out.write(body)
    temporary.replace(dst_bin)
    print(f"Built {dst_bin.name}: {count} entries ({dst_bin.stat().st_size / 1e6:.1f} MB)", flush=True)


def write_string_map_bin(src_gz: Path, dst_bin: Path) -> None:
    """Write sorted mmap-friendly string->string binary table (BMTM)."""
    if dst_bin.exists() and dst_bin.stat().st_mtime >= src_gz.stat().st_mtime:
        return
    with gzip.open(src_gz, "rt", encoding="utf-8") as f:
        data = json.load(f)

    write_string_table(data, dst_bin)


def write_string_table(data: dict[str, str], dst_bin: Path) -> None:
    records = []
    for key, val in data.items():
        kb = key.encode("utf-8")
        vb = val.encode("utf-8")
        if len(kb) <= 255 and len(vb) <= 255:
            records.append((kb, vb))

    records.sort(key=lambda item: item[0])
    count = len(records)
    header_size = 8 + count * 4
    offsets = bytearray(count * 4)
    body = bytearray()
    for i, (kb, vb) in enumerate(records):
        struct.pack_into("<I", offsets, i * 4, header_size + len(body))
        body.append(len(kb))
        body.extend(kb)
        body.append(len(vb))
        body.extend(vb)

    dst_bin.parent.mkdir(parents=True, exist_ok=True)
    temporary = dst_bin.with_name(dst_bin.name + ".part")
    with temporary.open("wb") as out:
        out.write(b"BMTM")
        out.write(struct.pack("<I", count))
        out.write(offsets)
        out.write(body)
    temporary.replace(dst_bin)
    print(f"Built {dst_bin.name}: {count} entries ({dst_bin.stat().st_size / 1e6:.1f} MB)", flush=True)


def copy_if_changed(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists() and dst.stat().st_size == src.stat().st_size and dst.stat().st_mtime >= src.stat().st_mtime:
        return
    shutil.copy2(src, dst)


def stage_silero(wheel: Path, dest: Path) -> None:
    converter = Path(__file__).with_name("convert_silero.py")
    revision = digest(wheel) + ":" + digest(converter)
    marker = dest / ".version"
    names = ("context.onnx", "word.onnx", "tokens.bin", "ngrams.bin", "forms.bin",
             "exceptions.bin", "phrases.bin")
    if marker.is_file() and marker.read_text() == revision and all(
        (dest / name).is_file() and (dest / name).stat().st_size for name in names
    ):
        return
    try:
        from convert_silero import convert
    except ImportError as error:
        raise SystemExit("Install torch==2.10.0 and onnx for Silero export. See README.md.") from error
    dest.mkdir(parents=True, exist_ok=True)
    marker.unlink(missing_ok=True)
    convert(wheel, dest, write_string_table)
    marker.write_text(revision, encoding="ascii")


def stage_voice_styles(src: Path, dest: Path) -> None:
    def read(voice: str, stem: str) -> np.ndarray:
        path = src / voice / f"{stem}.npy"
        data = np.load(path).astype("<f4", copy=False)
        shape = (1, 8, 16) if stem == "style_dp" else (1, 50, 256)
        if data.shape != shape or not np.isfinite(data).all():
            raise SystemExit(f"Invalid voice style: {path}")
        return data

    def write(path: Path, data: np.ndarray) -> None:
        payload = data.astype("<f4", copy=False).tobytes()
        if not path.is_file() or path.read_bytes() != payload:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(payload)

    def blend(voice: str, stem: str, weights: dict[str, float]) -> np.ndarray:
        base = read(voice, stem)
        result = base.copy()
        for donor, weight in weights.items():
            result += np.float32(weight) * (read(donor, stem) - base)
        if stem == "style_ttl":
            result /= np.linalg.norm(result, axis=-1, keepdims=True)
        if not np.isfinite(result).all():
            raise SystemExit(f"Invalid blend for {voice}/{stem}")
        return result

    for voice in ("ru_f1", "ru_f2", "ru_m1", "ru_m5"):
        for stem in ("style_ttl", "style_dp"):
            write(dest / voice / f"{stem}.bin", read(voice, stem))

    external = json.loads((CACHE / "supertonic-3-F3.json").read_text(encoding="utf-8"))
    f3 = np.asarray(external["style_ttl"]["data"], dtype="<f4")
    if f3.shape != (1, 50, 256) or not np.isfinite(f3).all():
        raise SystemExit("Invalid Supertonic F3 style")

    def narration(voice: str, key: str, *, encoder: dict[str, float],
                  sampler: dict[str, float], duration: dict[str, float]) -> None:
        folder = dest / voice / key
        for filename, weights, share in (("style_ttl.bin", encoder, .34), ("style_sampler.bin", sampler, .46)):
            data = blend(voice, "style_ttl", weights)
            if voice == "ru_f2":
                data = data * (1 - share) + f3 * share
                data /= np.linalg.norm(data, axis=-1, keepdims=True)
                if not np.isfinite(data).all():
                    raise SystemExit("Invalid Elena style")
            write(folder / filename, data)
        write(folder / "style_dp.bin", blend(voice, "style_dp", duration))

    narration("ru_f1", "f115", encoder={"ru_f2": .53},
              sampler={"eng_f5": .23, "ru_f2": .29}, duration={"ru_f2": .32})
    narration("ru_f2", "f2ext3", encoder={"eng_f3": .5},
              sampler={"eng_f3": .59, "eng_f4_whisper": -.13}, duration={"eng_f3": .35})
    for name in ("style_ttl.bin", "style_sampler.bin", "style_dp.bin"):
        (dest / "ru_f2" / "f220" / name).unlink(missing_ok=True)
    narration("ru_m5", "m512", encoder={"ru_m1": .28},
              sampler={"eng_m4": .3, "ru_m1": .13}, duration={"ru_m1": .4})


def stage_teratts_assets(wheel: Path) -> None:
    dest = CACHE / "assets" / "tts" / "teratts"
    dest.mkdir(parents=True, exist_ok=True)
    marker = dest / ".ready"
    marker.unlink(missing_ok=True)

    # 1. Core ONNX models
    for name in (
        "duration_predictor.onnx",
        "text_encoder.onnx",
        "sampler_distilled_cfg3_8step.onnx",
        "vocoder.onnx",
    ):
        copy_if_changed(TERATTS_CACHE / "models" / name, dest / "models" / name)

    # 2. unicode_indexer.bin (65536 little-endian int32s)
    indexer_src = TERATTS_CACHE / "unicode_indexer.json"
    indexer_dst = dest / "unicode_indexer.bin"
    if not indexer_dst.exists() or indexer_dst.stat().st_mtime < indexer_src.stat().st_mtime:
        table = json.loads(indexer_src.read_text(encoding="utf-8"))
        assert len(table) == 65536
        indexer_dst.write_bytes(struct.pack("<65536i", *table))

    # 3. Russian voice styles converted from .npy to raw float32 .bin
    styles_src = TERATTS_CACHE / "styles"
    styles_dst = dest / "styles"
    if styles_dst.is_dir():
        for existing_dir in styles_dst.iterdir():
            if existing_dir.is_dir() and not existing_dir.name.startswith("ru_"):
                shutil.rmtree(existing_dir)
    stage_voice_styles(styles_src, styles_dst)

    # 4. RUAccent compact dictionaries + char accent model
    dict_src = TERATTS_CACHE / "ruaccent" / "dictionary"
    dict_dst = dest / "ruaccent" / "dictionary"
    write_accents_bin(dict_src / "accents.json.gz", dict_dst / "accents.bin")
    write_string_map_bin(dict_src / "yo_words.json.gz", dict_dst / "yo_words.bin")
    for name in ("model.onnx", "vocab.txt", "config.json"):
        copy_if_changed(
            TERATTS_CACHE / "ruaccent" / "nn" / "nn_accent" / name,
            dest / "ruaccent" / "nn" / "nn_accent" / name,
        )

    # 5. Remove legacy piper-ru & supertonic-3 assets so APK only bundles TeraTTSv2
    for legacy_name in ("piper-ru", "supertonic-3"):
        legacy = CACHE / "assets" / "tts" / legacy_name
        if legacy.exists():
            shutil.rmtree(legacy)

    stage_silero(wheel, dest / "silero")
    (dest / "revision.txt").write_text(TERATTS["commit"], encoding="ascii")
    marker.write_text(TERATTS["commit"], encoding="ascii")
    print(f"Offline TeraTTSv2 assets ready: {dest}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true")
    # Older build scripts passed this flag. Only the assets used by the app are now listed.
    parser.add_argument("--skip-large-ruaccent", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    CACHE.mkdir(exist_ok=True)

    # Always ensure sherpa-onnx AAR is present (used for user-imported local models).
    sherpa_entry = next(e for e in FILES if e["file"] == "sherpa-onnx-1.13.8.aar")
    fetch(CACHE / sherpa_entry["file"], sherpa_entry["url"], sherpa_entry["bytes"], sherpa_entry["sha256"], args.offline)
    build_slim_sherpa_aar(CACHE / sherpa_entry["file"], CACHE / "sherpa-onnx-1.13.8-slim.aar")

    with ThreadPoolExecutor(max_workers=2) as pool:
        futures = {
            pool.submit(
                fetch,
                TERATTS_CACHE / entry["path"],
                entry["url"],
                entry["bytes"],
                entry["sha256"],
                args.offline,
            ): entry["path"]
            for entry in TERATTS["files"]
        }
        for future in as_completed(futures):
            future.result()

    style = next(e for e in FILES if e["file"] == "supertonic-3-F3.json")
    fetch(CACHE / style["file"], style["url"], style["bytes"], style["sha256"], args.offline)
    silero = next(e for e in FILES if e["file"].startswith("silero_stress-"))
    wheel = CACHE / silero["file"]
    fetch(wheel, silero["url"], silero["bytes"], silero["sha256"], args.offline)
    stage_teratts_assets(wheel)


if __name__ == "__main__":
    main()
