"""Fetch the offline speech-recognition models bundled in the APK (feature #2, live interpreter).

The models are NOT committed (~80 MB). Run this once before building the app:
    python tools/fetch_models.py
Source: the Vosk project's model page, https://alphacephei.com/vosk/models (both Apache-2.0).
Each zip is checked (no absolute paths or '..'), extracted into app/android/app/src/main/assets/<name>/, and given the
`uuid` file Vosk's StorageService uses to decide when to re-unpack the model on the phone.
"""
import io
import os
import shutil
import sys
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "android", "app", "src", "main", "assets")
MODELS = {
    # asset folder: (zip name, expected size in MB, roughly)
    "vosk-hi": ("vosk-model-small-hi-0.22", 42),
    "vosk-en": ("vosk-model-small-en-us-0.15", 39),
}
UA = {"User-Agent": "DeviceMeshBuild/1.0"}


def fetch(name: str) -> bytes:
    url = f"https://alphacephei.com/vosk/models/{name}.zip"
    print("downloading", url)
    return urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=300).read()


def safe_members(z: zipfile.ZipFile, top: str):
    for m in z.infolist():
        n = m.filename
        if n.startswith("/") or ".." in n.split("/") or ":" in n:
            sys.exit(f"refusing suspicious path in zip: {n}")
        if not n.startswith(top + "/"):
            sys.exit(f"unexpected file outside {top}/: {n}")
        yield m


def main():
    os.makedirs(ASSETS, exist_ok=True)
    for folder, (name, mb) in MODELS.items():
        dest = os.path.join(ASSETS, folder)
        if os.path.exists(os.path.join(dest, "uuid")):
            print("already present:", folder)
            continue
        data = fetch(name)
        if abs(len(data) / 1024 / 1024 - mb) > 5:
            sys.exit(f"{name}: unexpected size {len(data)} bytes")
        shutil.rmtree(dest, ignore_errors=True)
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for m in safe_members(z, name):
                rel = m.filename[len(name) + 1:]
                if not rel or m.is_dir():
                    continue
                out = os.path.join(dest, *rel.split("/"))
                os.makedirs(os.path.dirname(out), exist_ok=True)
                with z.open(m) as src, open(out, "wb") as f:
                    shutil.copyfileobj(src, f)
        with open(os.path.join(dest, "uuid"), "w") as f:
            f.write(name + "\n")  # changes only when the model changes
        print("installed", folder, "from", name)


if __name__ == "__main__":
    main()
