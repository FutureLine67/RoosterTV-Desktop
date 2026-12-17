#!/bin/bash
set -euo pipefail
arch=${1:?Pass arm64 or x86_64}
version=$(sed -n 's/^VERSION_NAME=//p' composeApp/Configuration/DesktopVersion.properties)
dmg="composeApp/build/compose/release-dmgs/RoosterTV-macOS-$arch-$version.dmg"
hdiutil verify "$dmg"
mount=$(mktemp -d)
hdiutil attach -readonly -nobrowse -mountpoint "$mount" "$dmg"
trap 'hdiutil detach "$mount"' EXIT
app="$mount/RoosterTV.app/Contents"
exe="$app/MacOS/RoosterTV"
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Info.plist")" = cc.nolanslab.roostertv.desktop
test -x "$exe"
lipo "$exe" -verify_arch "$arch"
native=$(find "$app" -name libplayer_bridge.dylib -print -quit)
test -n "$native"
for library in "$native" "$(dirname "$native")"/{libmpv.2,libnuvio_engine}.dylib; do
  lipo "$library" -verify_arch "$arch"
done
python3 scripts/check-macos-libmpv.py "$(dirname "$native")"
python3 - "$app" "$native" <<'PY'
import ctypes, sys, zipfile
from pathlib import Path
app, bridge = map(Path, sys.argv[1:])
ctypes.CDLL(str(bridge))
ctypes.CDLL(str(bridge.with_name("libnuvio_engine.dylib")))
intro = Path("composeApp/src/desktopMain/resources/brand/rooster-tv-opening.mp4")
for jar in app.rglob("*.jar"):
    with zipfile.ZipFile(jar) as z:
        if "brand/"+intro.name in z.namelist():
            assert z.read("brand/"+intro.name) == intro.read_bytes()
            print("Verified RoosterTV opening video and macOS player libraries")
            break
else:
    raise SystemExit("Opening video missing")
PY
"$exe" >"$RUNNER_TEMP/rooster-start.log" 2>&1 &
pid=$!
sleep 25
if ! kill -0 "$pid" 2>/dev/null; then
  grep -E 'Exception|Error|Caused by:|^[[:space:]]+at ' "$RUNNER_TEMP/rooster-start.log" | tail -40 || true
  exit 1
fi
kill "$pid"
wait "$pid" || true
shasum -a 256 "$dmg"
