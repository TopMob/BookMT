"""Regenerate tools/teratts-downloads.json. Development tool only.

Pins every TeraTTSv2 file the app bundles by byte size and SHA-256.
LFS files use the hash published by Hugging Face; small files are hashed locally.
"""
import hashlib
import json
from pathlib import Path
import re
import urllib.request

REPO = "TeraSpace/TeraTTSv2"
REVISION = "main"
API = f"https://huggingface.co/api/models/{REPO}/tree/{REVISION}?recursive=true&expand=true"
RESOLVE = f"https://huggingface.co/{REPO}/resolve/{{commit}}/{{path}}"

WANTED = re.compile(
    r"^(LICENSE|LICENSE-OPENRAIL|RUACCENT_NOTICE\.txt|unicode_indexer\.json"
    r"|models/(text_encoder|duration_predictor|sampler_distilled_cfg3_8step|vocoder)\.onnx"
    r"|styles/[^/]+/style_(ttl|dp)\.npy"
    r"|ruaccent/dictionary/[^/]+\.json\.gz"
    r"|ruaccent/nn/nn_accent/(model\.onnx|vocab\.txt|config\.json)"
    r"|ruaccent/nn/nn_stress_usage_predictor/[^/]+"
    r"|ruaccent/nn/nn_yo_homograph_resolver/[^/]+"
    r"|ruaccent/nn/nn_omograph/turbo3\.1/[^/]+)$"
)


def fetch_json(url):
    request = urllib.request.Request(url, headers={"User-Agent": "bookmt-dev"})
    with urllib.request.urlopen(request, timeout=120) as response:
        link = response.headers.get("Link", "")
        return json.load(response), link


def main():
    commit = fetch_json(f"https://huggingface.co/api/models/{REPO}/revision/{REVISION}")[0]["sha"]
    entries, url = [], API
    while url:
        page, link = fetch_json(url)
        entries.extend(page)
        match = re.search(r'<([^>]+)>;\s*rel="next"', link)
        url = match.group(1) if match else None

    files = []
    for entry in entries:
        if entry.get("type") != "file" or not WANTED.match(entry["path"]):
            continue
        path = entry["path"]
        download = RESOLVE.format(commit=commit, path=path)
        lfs = entry.get("lfs")
        if lfs:
            sha, size = lfs["oid"], lfs["size"]
        else:
            with urllib.request.urlopen(download, timeout=120) as response:
                data = response.read()
            sha, size = hashlib.sha256(data).hexdigest(), len(data)
        files.append({"path": path, "url": download, "bytes": size, "sha256": sha})
        print(path, size, flush=True)

    files.sort(key=lambda item: item["path"])
    out = Path(__file__).with_name("teratts-downloads.json")
    out.write_text(json.dumps({"commit": commit, "files": files}, indent=2) + "\n", encoding="utf-8")
    print(f"{len(files)} files, {sum(f['bytes'] for f in files) / 1e6:.1f} MB -> {out}")


if __name__ == "__main__":
    main()
