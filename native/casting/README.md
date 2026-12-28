# Native desktop senders

The Kotlin desktop picker talks to `bridge.py` over private child-process pipes.
PyChromecast handles Chromecast discovery, loading and remote commands. pyatv
handles AirPlay discovery, normal device PIN pairing, streaming and controls.
This is a sender implementation; it does not advertise a Chromecast receiver.

Use the Chromecast or AirPlay button in Rooster TV Connect while an HTTPS stream
is playing. Select a receiver on the local network and choose **Connect and
play**. Enter the receiver's AirPlay PIN when prompted. The native window has
play, pause, stop, seek and disconnect controls. Closing the window preserves
the connection until Disconnect or application exit. Reopen it from Connect.

For Cast devices behind emulator NAT or without multicast discovery, enter a
numeric private IPv4 address in **Cast IP (optional)** and refresh. This uses
standard Cast ports (8008/8009). HTTP media hosted at a literal private IPv4
address is also supported for local files; public media still requires HTTPS.

Pairing credentials remain in memory for the application session. Streams that
require request headers are rejected, since passing their URL alone cannot
reproduce the provider request. The local player is paused only after the
receiver reports playback of the dispatched media. An incoming Connect session
or active AirPlay receiver must be ended before using the native sender.

## Build and test

Python 3.14 was used for the Windows build. `prepareNativeCastRuntime` creates an
isolated build environment and packages the helper with PyInstaller; an installed
Rooster TV needs no Python installation. Override the build interpreter with
`-PnativeCastPython=/path/to/python`. The runtime archive is built for the host OS
and architecture, so each distribution must be built on its target platform.

```
python native/casting/build_runtime.py --output build/native-cast
build/native-cast/venv/Scripts/python.exe -m unittest discover -s native/casting
```

The artifact contains dependency versions, license/notice files and package
metadata. PyChromecast and pyatv are MIT licensed; PyInstaller permits packaging
applications under its bootloader exception. Retain bundled dependency notices.

Automated tests cover request validation, pipe framing/recovery, error redaction,
session preconditions, disconnection and archive path confinement. They do not
substitute for a real Chromecast/Apple TV playback test. Device codecs, receiver
firmware, AirPlay features and supported remote commands vary. Unsupported
commands return an error; no success is synthesized. DRM playback and screen
mirroring sending are outside this media-sender integration.

For development diagnostics, `-Droostertv.cast.helper=/absolute/path/to/rooster-cast`
selects a separately built helper. The default always uses the bundled runtime.
