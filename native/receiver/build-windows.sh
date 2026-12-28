#!/usr/bin/env bash
set -euo pipefail
export PATH="/ucrt64/bin:/usr/bin:$PATH"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BUILD="$ROOT/build/native-receiver"
export BONJOUR_SDK_HOME="$(cygpath -m "$BUILD/bonjour")"
dlltool -d "$BUILD/bonjour/dnssd.def" -D dnssd.dll -l "$BUILD/bonjour/Lib/x64/dnssd.lib"
cmake -S "$BUILD/UxPlay-1.73.7" -B "$BUILD/cli-build" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.5
cmake --build "$BUILD/cli-build" --parallel 4
pacman -Q > "$BUILD/packages.lock"
