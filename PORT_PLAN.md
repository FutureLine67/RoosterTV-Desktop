# Rooster TV Desktop

This repository is a fork of [Nuvio Desktop](https://github.com/NuvioMedia/NuvioDesktop) that adds
the IPTV feature set of NuvioPlusIPTV to the desktop app, the same way the mobile and Android TV
forks do. It builds for Windows, macOS and Linux, and installs and updates as **Rooster TV**. Everything from Nuvio stays upstream: the fork only carries the IPTV overlay, so a new
Nuvio release is merged in and the overlay re-checked instead of rebuilding an app from scratch.

## What this fork adds

A **Live TV** tab next to Home, sourced only from the user's own providers:

- **Xtream Codes** panels: username/password login (or a pasted `get.php` link), live channels and
  groups, provider guide (`xmltv.php`), account status (expiry, connections), movies and series with
  details, seasons and episodes.
- **M3U playlists**: groups from `group-title`, channel numbers, logos, `tvg-id` guide matching,
  an optional user agent that is used for catalog and guide requests and passed to playback, and
  movie/series entries when the playlist has them.
- **XMLTV guides**: the guide each Xtream panel serves, plus extra links added by hand, with a
  forced reload and a throttle so a guide is not downloaded on every refresh.
- **Live TV browsing**: groups merged across sources by name, favorites, recently played, channel
  search, now/next with progress, a per-channel programme list, and a 12-hour guide grid with a
  shared horizontal scroll.
- **Manage visibility**: hide a group or a channel from the lists and restore it from settings.
- **Movies and Series**: category browsing, search, name/year/rating sorting, posters, details
  (plot, cast, director, genres, seasons, episodes) and one-click play.
- **Playback** through the normal Nuvio player: Xtream live/movie/series links or the exact M3U
  link, with a live format setting (Auto/TS/HLS), the M3U user agent forwarded to the player, and
  the channel remembered as recently played only when it is actually started.
- **Settings**: add/remove sources and guides, refresh now, reload guides, stream format, hidden
  items, and a clipboard backup/restore of the whole setup.
- **Sports**: the same league set as the Rooster TV edge feed, games for a week of days, live
  scores, followed teams kept on the computer, and the channels in the user's playlists whose
  guide names the teams, ready to play.
- **Separate desktop app**: the installer is `RoosterTV` with its own upgrade ID, menu group and
  window title, and the app data lives in `RoosterTV`, so installing it never replaces or shares
  the real Nuvio Desktop setup. Windows, macOS and Linux use the same product name.
- **Backend**: the app signs in to the Rooster TV backend at `https://api.roostertv.app`,
  set with `NUVIO_SUPABASE_URL` and `NUVIO_SUPABASE_ANON_KEY` in `local.properties`.
- **Updates**: the in-app updater looks at this fork's `FutureLine67/roostertv` releases instead
  of upstream Nuvio, so installing this build never offers the upstream app. Until that
  repository has releases, the check simply finds no update.

Not ported yet (the later phases of the mobile fork): catch-up and recordings,
multiview, VPN, Stalker portals, parental controls and reminders, and the logo library.

## Where the feature lives

The whole feature is one package so upstream files stay almost untouched:

```
composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/
├── IptvModels.kt        models, persistence payload, storage/time hooks, link parsing
├── IptvApi.kt           Xtream + M3U + XMLTV clients (bounded reads, one shared client)
├── IptvRepository.kt    state, refresh pipeline, persistence, guide merge, launches
├── IptvTabScreen.kt     the tab: header, groups, channels, now/next, guide list and grid
├── IptvVodScreens.kt    movies/series browser and the details overlay
└── IptvSettings.kt      sources, format, guides, hidden items, backup/restore
```

The wiring touch points (the only upstream files that carry IPTV code):

| File | Change |
| --- | --- |
| `AppScreenTab.kt` | `LiveTv` entry and the native-tab fallback mapping |
| `AppShellComponents.kt` | `onLiveTvPlay` action, `AppTabHost` branch, desktop sidebar item |
| `MainTabsDestination.kt` | floating navigation item of the desktop top bar |
| `MainAppContent.kt` | play callback (external player or `PlayerLaunchStore` + `PlayerRoute`) |
| `composeResources/values/strings.xml` | `compose_nav_live_tv` |
| `desktopMain/.../Main.kt` | installs the desktop storage and local-time hooks, window title |
| `desktopMain/.../DesktopStorage.kt` | separate `RoosterTV` app-data folder |
| `composeApp/build.gradle.kts` | Windows package/menu name, vendor, MSI upgrade ID |

## Updating from Nuvio Desktop

1. Run **Merge Nuvio Desktop Update** (`.github/workflows/merge-nuvio-desktop-update.yml`) with
   the release tag to merge. It keeps the fork's side of conflicting files, like the mobile fork.
2. Merge the branch it merged into (default `main`) and compile:

   ```
   gradlew --console=plain :composeApp:compileKotlinDesktop
   gradlew --console=plain :composeApp:run
   ```

3. Check the Live TV tab: sidebar and top bar items, channels and groups, search, now/next,
   guide list and grid, hide/restore, movies and series, details, playback, settings and
   backup, and that it still installs as `RoosterTV`.
4. Package for users when it is ready:

   ```
   gradlew --console=plain :composeApp:packageReleaseMsi
   ```

## Update checklist

When a Nuvio release lands, confirm these still compile (the overlay depends on them):

- `PlayerLaunch` fields (including `sourceHeaders`), `PlayerLaunchStore.put`, `PlayerRoute`
- `ProfileRepository.activeProfileId`
- `NuvioAsyncImage(model, contentDescription, modifier, contentScale)`
- `MaterialTheme.nuvio` colour tokens (`surfaceCard`, `overlaySelected`, `textMuted`, `accent`, …)
- `createApiHttpClient()` and `readBoundedResponseBody(channel, length, max)`
- `AppScreenTab`, `AppTabActions`, `AppTabHost`, `DesktopHoverSidebar`, `FloatingNavigationItem`
- `DesktopStorage.store(name).getString/putString`
- `LocalClipboardManager` (backup/restore)

If an upstream change touches one of them, move the overlay with it; do not patch the whole app.
