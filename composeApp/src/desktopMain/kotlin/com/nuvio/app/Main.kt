package com.nuvio.app

import com.nuvio.app.features.autosync.AutoSyncPreferencesDesktop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.configureSwingGlobalsForCompose
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.storage.DesktopJnaBootstrap
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.ProvideDesktopWindowInsets
import com.nuvio.app.core.ui.platformTouchScroll
import com.nuvio.app.features.discordrpc.DiscordPresenceManager
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.configureDesktopQuickJsLibrary
import com.nuvio.app.features.iptv.DesktopCatalogStore
import com.nuvio.app.features.iptv.IptvApi
import com.nuvio.app.features.iptv.IptvArchive
import com.nuvio.app.features.iptv.DesktopCatchupUrlBuilder
import com.nuvio.app.features.iptv.IptvStorage
import com.nuvio.app.features.iptv.IptvTime
import com.nuvio.app.features.iptv.readDesktopIptvCatalog
import com.nuvio.app.features.iptv.readDesktopIptvGuide
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.desktop.DesktopAppFullscreenController
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopWindowGeometry
import com.nuvio.app.features.player.desktop.DesktopWindowModeStorage
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.player.desktop.applyNativeDesktopWindowChrome
import com.nuvio.app.features.player.desktop.configureMacosWindowBeforePeer
import com.nuvio.app.features.player.desktop.installDesktopAppFullscreenShortcuts
import com.nuvio.app.features.player.desktop.macosTitleBarDoubleClick
import com.nuvio.app.features.player.desktop.MacosAppMenuBar
import com.nuvio.app.features.player.desktop.preloadNativePlayerBridgeAsync
import com.nuvio.app.features.player.desktop.registerDesktopAppFullscreenToggle
import com.nuvio.app.features.player.desktop.trackMaximizedBoundsForCurrentScreen
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.sports.SportsStorage
import com.nuvio.app.features.calendar.events.CalendarBells
import com.nuvio.app.features.sports.SportsTime
import com.nuvio.app.features.settings.AppIconRepository
import com.nuvio.app.features.settings.LocalAppIconPreview
import com.nuvio.app.features.settings.WindowsAppShortcutIconUpdater
import com.nuvio.app.features.settings.applyDesktopRendererPreference
import com.nuvio.app.features.settings.transparentPreviewResource
import com.nuvio.app.features.settings.windowIcons
import com.nuvio.app.features.settings.windowsIconPreview
import java.awt.Desktop
import java.awt.Color as AwtColor
import java.security.MessageDigest
import javax.swing.JComponent

/**
 * Desktop platform pieces for the Live TV tab: the setup file lives next to the other
 * desktop preferences, and guide times are shown in the computer's local time zone.
 */
private fun installIptvPlatform() {
    IptvArchive.format = DesktopCatchupUrlBuilder::build
    IptvApi.readCatalogRows = ::readDesktopIptvCatalog
    IptvApi.readGuideRows = ::readDesktopIptvGuide
    fun iptvHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> (byte.toInt() and 255).toString(16).padStart(2, '0') }.take(32)
    }
    fun iptvOwner(): String? = when (val auth = AuthRepository.state.value) {
        AuthState.Loading -> null
        is AuthState.Authenticated -> if (auth.isAnonymous) "guest" else iptvHash(auth.userId)
        AuthState.Unauthenticated -> "guest"
    }
    fun iptvProfile() = ProfileRepository.state.value.activeProfile?.id?.takeIf { it.isNotBlank() }?.let(::iptvHash)
    fun iptvStore() = iptvOwner()?.let { owner -> iptvProfile()?.let { profile ->
        DesktopStorage.store("iptv_${owner}_$profile")
    } }
    IptvStorage.loadState = {
        iptvStore()?.getString("state")
    }
    IptvStorage.loadLegacyState = {
        DesktopStorage.store("iptv_p${ProfileRepository.activeProfileId}").getString("state")
            ?: if (ProfileRepository.activeProfileId == 1) DesktopStorage.store("iptv").getString("state") else null
    }
    IptvStorage.saveState = { payload -> iptvStore()?.putString("state", payload) }
    IptvStorage.saveStateAcknowledged = { payload -> iptvStore()?.putStringCommitted("state", payload) == true }
    fun iptvCatalog() = iptvOwner()?.let { owner -> iptvProfile()?.let { profile ->
        DesktopCatalogStore(DesktopStorage.rootDir.resolve("iptv_${owner}_$profile"))
    } }
    IptvStorage.loadCatalog = { profile ->
        if (profile == ProfileRepository.activeProfileId) iptvCatalog()?.load(profile) else null
    }
    IptvStorage.saveCatalog = { profile, data ->
        if (profile == ProfileRepository.activeProfileId) iptvCatalog()?.save(profile, data)
    }
    val zone = java.time.ZoneId.systemDefault()
    val clock = java.time.format.DateTimeFormatter.ofPattern("h:mm a")
    val calendar = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")
    CalendarBells.load = { profile -> DesktopStorage.store("calendar_bells_p$profile").getString("state") }
    CalendarBells.save = { profile, payload -> DesktopStorage.store("calendar_bells_p$profile").putString("state", payload) }
    fun sportsStore() = DesktopStorage.store("sports_p${ProfileRepository.activeProfileId}")
    SportsStorage.loadFollows = {
        sportsStore().getString("follows")
            ?: if (ProfileRepository.activeProfileId == 1) {
                // The first profile keeps the file older builds wrote.
                DesktopStorage.store("sports").getString("follows")
            } else {
                null
            }
    }
    SportsStorage.saveFollows = { payload -> sportsStore().putString("follows", payload) }
    val isoDay = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val shortDay = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)
    com.nuvio.app.features.sports.SportsRegions.country = { java.util.Locale.getDefault().country }
    SportsTime.nowMs = { System.currentTimeMillis() }
    SportsTime.todayIso = { java.time.LocalDate.now(zone).format(isoDay) }
    SportsTime.shiftIso = { date, offset ->
        runCatching { java.time.LocalDate.parse(date, isoDay).plusDays(offset.toLong()).format(isoDay) }
            .getOrDefault(date)
    }
    SportsTime.isoOf = { epochMs ->
        java.time.Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().format(isoDay)
    }
    SportsTime.easternDays = { date -> easternDaysForLocalDay(date, zone) }
    SportsTime.dayLabel = { date ->
        runCatching { java.time.LocalDate.parse(date, isoDay).format(shortDay) }.getOrDefault(date)
    }
    SportsTime.clock = { epochMs ->
        java.time.Instant.ofEpochMilli(epochMs).atZone(zone).format(clock)
    }
    IptvTime.time = { epochMs ->
        java.time.Instant.ofEpochMilli(epochMs).atZone(zone).format(clock)
    }
    IptvTime.day = { epochMs ->
        java.time.Instant.ofEpochMilli(epochMs).atZone(zone).format(calendar)
    }
}

private val NuvioDesktopNativeBackground = AwtColor(0x0D, 0x0D, 0x0D)
private const val MacosDarkAquaAppearance = "NSAppearanceNameDarkAqua"

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // On Linux, initialize GTK BEFORE AWT/Compose/Skia to prevent GdkDisplayManager
    // type registration conflict (Skiko partially loads GDK without full GTK init).
    if (System.getProperty("os.name", "").lowercase().contains("linux")) {
        runCatching { NativePlayerBridge.initGtkEarly() }
    }
    applyDesktopRendererPreference()
    SentryInitializer.start()
    DesktopJnaBootstrap.configure()
    configureDesktopQuickJsLibrary()
    configureDesktopChrome()
    configureLinuxSwingGlobalsBeforeAwt()
    installDesktopOpenUriHandler()
    handleDesktopLaunchArgs(args)
    preloadNativePlayerBridgeAsync()
    // Load cached profile data synchronously so the profile color is available
    // on the very first Compose frame (matching Android's SharedPreferences behavior).
    ProfileRepository.loadCachedProfiles()
    AppIconRepository.ensureLoaded()
    AutoSyncPreferencesDesktop.initialize()
    DiscordPresenceManager.start()
    installIptvPlatform()

    application {
        val appIconState by AppIconRepository.state.collectAsState()
        val smokePlayerUrl = (
            System.getProperty("nuvio.desktop.smokePlayerUrl")
                ?: System.getenv("NUVIO_DESKTOP_SMOKE_PLAYER_URL")
            )
            ?.takeIf { it.isNotBlank() }
        val wasFullscreenOnLastExit = remember { DesktopWindowModeStorage.loadWasFullscreen() }
        val wasMaximizedOnLastExit = remember { DesktopWindowModeStorage.loadWasMaximized() }
        val savedGeometry = remember { DesktopWindowModeStorage.loadWindowedGeometry() }
        val restoresMaximizedWindowPlacement = DesktopHostOs.current != DesktopHostOs.MACOS
        val windowedPlacement = if (restoresMaximizedWindowPlacement && (wasMaximizedOnLastExit != false || savedGeometry == null)) {
            WindowPlacement.Maximized
        } else {
            WindowPlacement.Floating
        }
        val initialPlacement = if (wasFullscreenOnLastExit && DesktopHostOs.current != DesktopHostOs.WINDOWS) {
            WindowPlacement.Fullscreen
        } else {
            windowedPlacement
        }
        val windowState = rememberWindowState(
            width = savedGeometry?.width?.dp ?: 1280.dp,
            height = savedGeometry?.height?.dp ?: 820.dp,
            position = savedGeometry?.let { WindowPosition.Absolute(x = it.x.dp, y = it.y.dp) }
                ?: WindowPosition.PlatformDefault,
            // Windows fullscreen is emulated natively (see DesktopAppFullscreenController)
            // rather than driven by WindowPlacement, so it's restored separately below.
            placement = initialPlacement,
        )
        val fullscreenController = remember { DesktopAppFullscreenController(windowedPlacement) }
        val closeApplication = {
            P2pStreamingEngine.shutdown()
            DiscordPresenceManager.shutdown()
            SentryInitializer.close()
            exitApplication()
        }

        SwingWindow(
            onCloseRequest = closeApplication,
            title = if (smokePlayerUrl == null) "Rooster TV" else "Rooster TV Player Smoke",
            state = windowState,
            icon = remember(appIconState.selected) { windowsIconPreview(appIconState.selected) }
                ?: painterResource(appIconState.selected.transparentPreviewResource),
            init = ::configureMacosWindowBeforePeer,
        ) {
            MacosAppMenuBar(
                onCloseRequest = closeApplication,
                onMinimizeRequest = { windowState.isMinimized = true },
            )
            SideEffect {
                window.background = NuvioDesktopNativeBackground
                window.rootPane.background = NuvioDesktopNativeBackground
                window.contentPane.background = NuvioDesktopNativeBackground
                (window.contentPane as? JComponent)?.isOpaque = true
            }
            LaunchedEffect(window, appIconState.selected) {
                val images = appIconState.selected.windowIcons()
                if (images.isNotEmpty()) window.iconImages = images
                WindowsAppShortcutIconUpdater.refreshCachedIcon(appIconState.selected)
            }

            LaunchedEffect(window) {
                applyNativeDesktopWindowChrome(window)
                installLinuxExtendedMouseButtons()
                installWindowsTouchScroll()
                // Windows fullscreen is emulated natively and isn't reflected by
                // WindowPlacement, so it must be re-applied once the window peer exists.
                fullscreenController.applyRestoredFullscreenState(window, windowState, wasFullscreenOnLastExit)
            }
            LaunchedEffect(windowState) {
                // Covers OS-driven placement changes too (e.g. the native macOS
                // green-button fullscreen toggle), not just our own shortcuts.
                if (DesktopHostOs.current != DesktopHostOs.WINDOWS) {
                    snapshotFlow { windowState.placement }
                        .collect { placement ->
                            DesktopWindowModeStorage.saveWasFullscreen(placement == WindowPlacement.Fullscreen)
                        }
                }
            }
            LaunchedEffect(windowState) {
                // Only persist geometry while windowed: fullscreen/native-Windows-fullscreen
                // coordinates aren't a meaningful "windowed position" to restore later.
                snapshotFlow {
                    if (windowState.isMinimized) null else Triple(windowState.placement, windowState.position, windowState.size)
                }.collect { geometry ->
                    val (placement, position, size) = geometry ?: return@collect
                    if (fullscreenController.isFullscreen(window, windowState)) return@collect
                    if (restoresMaximizedWindowPlacement) {
                        DesktopWindowModeStorage.saveWasMaximized(placement == WindowPlacement.Maximized)
                    }
                    if (placement == WindowPlacement.Floating && position.isSpecified) {
                        DesktopWindowModeStorage.saveWindowedGeometry(
                            DesktopWindowGeometry(
                                x = position.x.value,
                                y = position.y.value,
                                width = size.width.value,
                                height = size.height.value,
                            ),
                        )
                    }
                }
            }
            DisposableEffect(window, windowState) {
                val unregisterFullscreenToggle = registerDesktopAppFullscreenToggle(
                    handler = { targetWindow ->
                        if (targetWindow == null || targetWindow === window) {
                            fullscreenController.toggle(window, windowState)
                            DesktopWindowModeStorage.saveWasFullscreen(
                                fullscreenController.isFullscreen(window, windowState),
                            )
                        }
                    },
                    isFullscreen = { targetWindow ->
                        (targetWindow == null || targetWindow === window) &&
                            fullscreenController.isFullscreen(window, windowState)
                    },
                )
                val uninstallFullscreenShortcuts = installDesktopAppFullscreenShortcuts(window)
                val untrackMaximizedBounds = window.trackMaximizedBoundsForCurrentScreen()
                onDispose {
                    fullscreenController.dispose(window)
                    uninstallFullscreenShortcuts()
                    untrackMaximizedBounds()
                    unregisterFullscreenToggle()
                }
            }

            if (smokePlayerUrl == null) {
                LaunchedEffect(Unit) {
                    com.nuvio.app.connect.receiver.DesktopLanPreviewRuntime.startIfEnabled()
                }
                DisposableEffect(Unit) {
                    onDispose { com.nuvio.app.connect.receiver.DesktopLanPreviewRuntime.shutdown() }
                }
                ClickableHandCursor(window)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .platformTouchScroll()
                        .macosTitleBarDoubleClick(window = window, windowState = windowState),
                ) {
                    ProvideDesktopWindowInsets(
                        isFullscreen = windowState.placement == WindowPlacement.Fullscreen,
                    ) {
                        CompositionLocalProvider(
                            LocalLaunchIcon provides appIconState.selected,
                            LocalAppIconPreview provides ::windowsIconPreview,
                        ) {
                            MiddleClickAutoscroll { App() }
                        }
                    }
                }
            } else {
                // The player surface reads LocalNuvioPlatformDensity, which only
                // NuvioTheme provides — the bare smoke harness must supply it too.
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = smokePlayerUrl,
                        modifier = Modifier.fillMaxSize(),
                        onControllerReady = {},
                        onSnapshot = {},
                        onError = {},
                    )
                }
            }
        }
    }
}

private fun configureDesktopChrome() {
    if (System.getProperty("os.name").contains("mac", ignoreCase = true)) {
        System.setProperty("apple.awt.application.appearance", MacosDarkAquaAppearance)
        // AWT only installs a window's JMenuBar in the macOS screen menu bar when this is set
        // before AWT starts; otherwise it would be drawn inside our full-window-content window.
        System.setProperty("apple.laf.useScreenMenuBar", "true")
    }
}

// application {} applies Compose's Swing globals, which on Linux include Skiko's
// display-scale detection (it sets sun.java2d.uiScale). AWT reads that property
// once, when its graphics environment starts, and installDesktopOpenUriHandler()
// starts it before application {} runs, which left the UI at 1x on HiDPI Linux
// desktops (#514). Apply the globals before anything touches AWT.
@OptIn(ExperimentalComposeUiApi::class)
private fun configureLinuxSwingGlobalsBeforeAwt() {
    if (DesktopHostOs.current != DesktopHostOs.LINUX) return
    if (System.getProperty("compose.application.configure.swing.globals") != "true") return
    // Skiko's detection overwrites sun.java2d.uiScale, so keep an explicitly
    // set scale (the documented #514 workaround) working by skipping it.
    configureSwingGlobalsForCompose(
        useAutoDpiOnLinux = System.getProperty("sun.java2d.uiScale") == null &&
            System.getProperty("skiko.linux.autodpi", "true") == "true",
    )
}

private fun installDesktopOpenUriHandler() {
    if (!Desktop.isDesktopSupported()) return
    val desktop = runCatching { Desktop.getDesktop() }.getOrNull() ?: return
    if (!desktop.isSupported(Desktop.Action.APP_OPEN_URI)) return

    runCatching {
        desktop.setOpenURIHandler { event ->
            event.uri
                ?.toString()
                ?.trim()
                ?.takeIf(::isDesktopAppUrl)
                ?.let(::handleAppUrl)
        }
    }
}

private fun handleDesktopLaunchArgs(args: Array<String>) {
    args.asSequence()
        .map(String::trim)
        .filter(::isDesktopAppUrl)
        .forEach(::handleAppUrl)
}

private fun isDesktopAppUrl(value: String): Boolean =
    value.startsWith("nuvio://", ignoreCase = true) ||
        value.startsWith("stremio://", ignoreCase = true)
