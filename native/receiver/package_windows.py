"""Package the UxPlay CLI and a bounded GStreamer runtime; no installer is run."""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import zipfile

from pe_dependencies import PE

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build/native-receiver"
UCRT = BUILD / "msys64/ucrt64"
OUT = BUILD / "cli-runtime"
PLUGINS = (
    "coreelements", "app", "playback", "typefindfunctions", "audioconvert",
    "audioresample", "videoconvertscale", "autodetect", "wasapi", "wasapi2",
    "directsound", "d3d11", "d3d12", "libav", "videoparsersbad", "audioparsers",
    "rtp", "rtpmanager", "udp", "tcp", "isomp4", "matroska", "hls", "adaptivedemux2",
    "soup", "soup3", "gio", "opengl", "png", "jpeg", "videotestsrc", "volume", "level",
)


def package():
    # Never include caches, client registrations or other files from a prior
    # smoke run in a distributable. Only this generated build directory may
    # be replaced; reject symlinks or a path outside the build workspace.
    if OUT.is_symlink() or OUT.resolve().parent != BUILD.resolve():
        raise RuntimeError("Receiver output is not the expected build directory")
    if OUT.exists():
        shutil.rmtree(OUT)
    OUT.mkdir(parents=True, exist_ok=True)
    plugin_out = OUT / "lib/gstreamer-1.0"
    plugin_out.mkdir(parents=True, exist_ok=True)
    seeds = [(BUILD / "cli-build/uxplay.exe", OUT / "uxplay.exe")]
    seeds += [(BUILD / "runtime" / name, OUT / name) for name in ("dnssd.dll", "mDNSResponder.exe")]
    seeds.append((UCRT / "bin/gst-inspect-1.0.exe", OUT / "gst-inspect-1.0.exe"))
    included_plugins = []
    for name in PLUGINS:
        path = UCRT / "lib/gstreamer-1.0" / f"libgst{name}.dll"
        if path.exists():
            included_plugins.append(name)
            seeds.append((path, plugin_out / path.name))
    for required in ("coreelements", "app", "playback", "libav", "videoparsersbad", "audioconvert", "audioresample", "d3d11"):
        if required not in included_plugins:
            raise RuntimeError(f"Missing required GStreamer plugin: {required}")

    native = {path.name.lower(): path for path in (UCRT / "bin").glob("*.dll")}
    native["dnssd.dll"] = BUILD / "runtime/dnssd.dll"
    system = {path.name.lower() for path in (Path(os.environ["SystemRoot"]) / "System32").glob("*.dll")}
    seen = set()
    pending = list(seeds)
    while pending:
        source, target = pending.pop()
        key = str(target).lower()
        if key in seen:
            continue
        seen.add(key)
        shutil.copy2(source, target)
        for dll in PE(source).imports():
            dependency = native.get(dll.lower())
            if dependency:
                pending.append((dependency, OUT / dependency.name))
            elif dll.lower() not in system and not dll.lower().startswith(("api-ms-", "ext-ms-")):
                raise RuntimeError(f"Unresolved DLL {dll} required by {source.name}")

    licenses = OUT / "licenses"
    shutil.copytree(UCRT / "share/licenses", licenses / "msys2", dirs_exist_ok=True)
    shutil.copy2(BUILD / "UxPlay-1.73.7/LICENSE", licenses / "UxPlay-GPL-3.0.txt")
    shutil.copy2(BUILD / "UxPlay-1.73.7/lib/llhttp/LICENSE-MIT", licenses / "llhttp-MIT.txt")
    shutil.copy2(BUILD / "runtime/LICENSE.rtf", licenses / "uxplay-windows-components.rtf")
    shutil.copy2(ROOT / "native/receiver/README.md", OUT / "README.md")
    shutil.copy2(BUILD / "packages.lock", OUT / "packages.lock")
    sources = OUT / "sources"
    sources.mkdir(exist_ok=True)
    shutil.copy2(BUILD / "uxplay-v1.73.7.tar.gz", sources / "uxplay-v1.73.7.tar.gz")
    manifest = {
        "uxplay": "1.73.7", "platform": "windows-x64",
        "plugins": included_plugins,
        "files": {str(path.relative_to(OUT)).replace("\\", "/"): hashlib.sha256(path.read_bytes()).hexdigest()
                  for path in sorted(OUT.rglob("*")) if path.is_file() and path.name != "manifest.json"},
    }
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    archive = BUILD / "windows-x64.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as output:
        for path in sorted(OUT.rglob("*")):
            if path.is_file():
                output.write(path, path.relative_to(OUT))
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    (BUILD / "windows-x64.sha256").write_text(digest + "\n", encoding="ascii")
    print(json.dumps({"archive": str(archive), "sha256": digest, "bytes": archive.stat().st_size}))


if __name__ == "__main__":
    package()
