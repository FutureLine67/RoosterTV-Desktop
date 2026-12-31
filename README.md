<div align="center">

  # Rooster TV

  <p>
    A free, open-source IPTV media app for Windows, macOS, and Linux.
    <br />
    Bring your own sources. Rooster TV turns them into a library with artwork, ratings, subtitles, and your place saved on every screen.
  </p>

  [Website](https://roostertv.app) · [Releases](https://github.com/FutureLine67/RoosterTV-Desktop/releases)

</div>

## ⚠️ Beta Software - Testers Only

Rooster TV Desktop is in beta and is intended only for testers. It is under development and is not suitable for daily use.

Expect breaking changes with every update. Features, settings, stored data, and compatibility may change or stop working without notice. Do not rely on this build as your primary media app, and report any issues you encounter during testing.

## Get Rooster TV

Use the [RoosterTV downloads page](https://roostertv.app/downloads) or [GitHub releases](https://github.com/FutureLine67/RoosterTV-Desktop/releases).

- [Windows x64 MSI](https://roostertv.app/downloads/windows/latest)
- [macOS for Apple silicon](https://roostertv.app/downloads/macos/latest) or [macOS for Intel](https://roostertv.app/downloads/macos/intel)
- [Linux amd64 DEB](https://roostertv.app/downloads/linux/latest)

On a Mac, check **Apple menu → About This Mac** to identify your chip or processor. Open the matching DMG and drag RoosterTV to Applications. The initial Mac preview has no Developer ID signature or Apple notarization. macOS may block it from opening.

## Build from source

```bash
git clone https://github.com/FutureLine67/RoosterTV-Desktop.git
cd RoosterTV-Desktop
```

### Run the app

```bash
bash ./gradlew :composeApp:run
```

On Windows PowerShell:

```powershell
.\gradlew.bat :composeApp:run
```

### Package the app

Build a release package for the current host:

```bash
bash ./gradlew :composeApp:packageReleaseDistributionForCurrentOS
```

For platform-specific packaging:

Windows PowerShell:

```powershell
.\gradlew.bat :composeApp:packageReleaseMsi --rerun-tasks
```

macOS:

```bash
bash ./gradlew :composeApp:packageReleaseDmg --no-configuration-cache
```

Linux:

```bash
bash ./gradlew :composeApp:packageReleaseDeb
```

The shared app is built with Kotlin Multiplatform and Compose Multiplatform.

### macOS

To build in Xcode, open `RoosterTV-Desktop.xcodeproj`, choose the **RoosterTV Desktop** scheme and **My Mac**, then select **Product → Build**. Choose **Product → Run** to build and launch the macOS app. The target invokes the Gradle desktop build and publishes the DMG to `composeApp/build/compose/release-dmgs/`. The bundled iOS project builds the iPhone and iPad app.

For a local build, have a JDK and Python 3.13 installed, and fetch the native media libraries for your architecture with Git LFS. Gradle uses JDK 25 for the desktop toolchain and can provision it when needed.

The [macOS workflow](.github/workflows/macos-dmg.yml) builds separate DMGs on native Apple silicon and Intel runners. Each job fetches its Git LFS libraries, packages the app with the RoosterTV backend, mounts the image, loads the native player libraries, checks the opening video and launches the app. The workflow requires the repository variable `NUVIO_BACKEND_KEY` for the public client key.

The preview build uses `RoosterTV.app` with the bundle identifier `cc.nolanslab.roostertv.desktop`. This workflow does not use Apple signing credentials. Its DMGs are testing artifacts. Publish them alongside the matching Windows and Linux installers so that all desktop clients find their package on the same release.

## License

[GNU General Public License v3.0](./LICENSE)

## Rooster TV IPTV build

This repository is the IPTV build of Nuvio Desktop for Windows, macOS and Linux. It installs as **Rooster TV** (its own app data and installer identity) and adds a **Live TV** tab for the user's own sources:

- Xtream Codes logins and M3U playlists, with groups, logos and channel numbers
- live channels, favorites, recently played, search, now/next and a guide grid
- XMLTV guides, including the guide each Xtream panel serves
- the provider's movies and series with details, seasons and episodes
- playback through the normal Nuvio player, with a live TS/HLS format option and the M3U user agent forwarded
- settings for sources, guides, hidden groups/channels and a clipboard backup of the setup

Only the IPTV overlay lives in `features/iptv`; the rest stays upstream, so a new Nuvio Desktop release is merged in and the overlay re-checked. Accounts, profiles, sync and Live TV sync use the Rooster TV backend at `https://api.roostertv.app`. The in-app updater points at this fork's releases, not upstream Nuvio. See [PORT_PLAN.md](PORT_PLAN.md) for the touch points and the update checklist.
