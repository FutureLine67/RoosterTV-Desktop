# AirPlay receiver runtime

This optional runtime is the unmodified upstream UxPlay 1.73.7 command-line
receiver, built for Windows x64. RoosterTV manages it as a child process. It
opens its own GStreamer video window; it is not embedded in the RoosterTV player.
Its principal capability is AirPlay mirroring and audio. Arbitrary AirPlay
media-app URL playback and DRM content are not claimed to work.

No Google Cast receiver is included. RoosterTV Connect receiving is a separate
feature and does not make this PC a Chromecast.

## Dependencies and provenance

- UxPlay v1.73.7: https://github.com/FDH2/UxPlay/releases/tag/v1.73.7
  Source archive SHA-256:
  `65feb8732de666a7161a9e562aa603a7f5fe0ebb890c2a30c5e1a9c85c76309f`.
- Native GStreamer and dependencies are MSYS2 UCRT64 packages. `packages.lock`
  records the exact installed package versions; bundled license notices are
  retained under `licenses/msys2`. Package source recipes are published at
  https://github.com/msys2/MINGW-packages and package metadata at
  https://packages.msys2.org/.
- `dnssd.dll` and the optional Bonjour service executable are from the portable
  uxplay-windows 2.0.0.1736 release:
  https://github.com/leapbtw/uxplay-windows/releases/tag/2.0.0.1736
  Download archive SHA-256:
  `9d3a51c15fc9db857351195e7eb7bbb21700d9ae25d936a54bcf8536b62cca18`.
  Their upstream component notices are retained in `licenses`.
- The DNS-SD public API header is from Apple's open-source mDNSResponder commit
  `641cdf73ef46e1824895cbc44ad8ac7647da2479`.

The UxPlay source archive and GPLv3 license are bundled. Preserve notices and
provide corresponding source for all redistributed components when publishing
installers. This local integration does not alter protocol, authentication or
cryptographic implementations.

## Process contract

Set `PATH` to begin with the runtime directory,
`GST_PLUGIN_PATH` to its `lib/gstreamer-1.0` directory,
`GST_PLUGIN_SYSTEM_PATH` to an empty value, and `GST_REGISTRY_FORK=no`.
Set `GST_REGISTRY` to a private writable cache file. Supply a private empty
configuration file with `-rc`, a newly generated four-digit PIN with `-pin`,
and a private new client register with `-reg`. Without `-reg`, returning
clients can bypass a new PIN by retaining trust from a prior session.
Use `-key` with a private file to keep identity material out of the user's
default home directory.

Example arguments (use actual private paths and a fresh PIN):

```text
uxplay.exe -rc <empty-config> -n RoosterTV-Desktop -nh -pin <PIN> -reg <session-register> -key <private-key-file>
```

No fixed ports are required. `-p 7100` would reserve TCP and UDP ports
7100–7102. Windows discovery requires a working Bonjour service and local
network access. The app must not report receiver readiness just because its
process exists. No service installation or firewall changes occur in the build
or packaging scripts.

## Rebuild

Run `native/receiver/build-windows.ps1 -InstallToolchain` for a first build.
It uses an isolated MSYS2 toolchain and verifies upstream download hashes.
Subsequent runs can omit `-InstallToolchain`. `package_windows.py` copies the
selected GStreamer plugins and their actual PE import dependency closure, then
writes a manifest, ZIP and SHA-256. `prepare-runtime.ps1` verifies that archive
and copies it into desktop resources; it is also run at the end of a build.

`smoke_windows.py` requires the `zeroconf` Python package. It starts the real
packaged receiver with temporary private state, verifies its `_airplay._tcp`
advertisement, stops its owned process, and never plays media. The fresh local
Windows smoke passed on 2026-12-27. Decoder, D3D11 video sink and WASAPI audio
sink inspection also passed. These results do not establish compatibility with
a physical iPhone/Mac or guarantee successful audio/video sessions.

The upstream startup marker is `Initialized server socket(s)`. It proves socket
initialization only; discovery was independently verified in the smoke test.
