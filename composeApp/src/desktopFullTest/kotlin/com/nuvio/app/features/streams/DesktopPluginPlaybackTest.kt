package com.nuvio.app.features.streams

import com.nuvio.app.features.player.desktop.DesktopPlaybackUserAgent
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.player.sanitizePlaybackHeaders
import com.nuvio.app.features.plugins.PluginScraper
import com.nuvio.app.features.plugins.runtime.PluginRuntime
import com.nuvio.app.features.servers.ServerStreamSource
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Platform
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Exercise the actual desktop JavaScript runtime and decoder with the project's own tiny MP4. */
class DesktopPluginPlaybackTest {
    @Test
    fun pluginOnDemandAndEmbeddedSourcesCoexistAndDecodeWithHeaders() = runBlocking {
        val host = System.getProperty("os.name")
        assumeTrue(host.startsWith("Windows") || host.startsWith("Mac"))
        val movie = listOf(File("src/androidHostTest/resources/autosync/video_tx3g.mp4"),
            File("composeApp/src/androidHostTest/resources/autosync/video_tx3g.mp4")).first(File::isFile).readBytes()
        val requests = AtomicInteger()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/episode.mp4") { exchange ->
            exchange.use {
                if (it.requestHeaders.getFirst("X-Playback-Test") != "episode-4-22" ||
                    it.requestHeaders.getFirst("User-Agent") != "RoosterTest/1.0") {
                    it.sendResponseHeaders(403, -1)
                } else {
                    requests.incrementAndGet()
                    it.responseHeaders.set("Content-Type", "video/mp4")
                    it.sendResponseHeaders(200, movie.size.toLong())
                    it.responseBody.use { out -> out.write(movie) }
                }
            }
        }
        http.start()
        try {
            PluginRuntime.setSearchPaused(false)
            val base = "http://127.0.0.1:${http.address.port}"
            val plugin = PluginScraper(
                id = "rooster-fixture-${http.address.port}", repositoryUrl = "$base/manifest.json", name = "Fixture",
                description = "", version = "1", filename = "test.js", supportedTypes = listOf("tv"),
                enabled = true, manifestEnabled = true, code = """
                    module.exports.getStreams = async function(id, type, season, episode) {
                        if (String(id) !== "1402" || type !== "tv") return [];
                        return [{title: "Episode", url: "$base/episode.mp4", headers: {
                            "X-Playback-Test": "episode-" + season + "-" + episode,
                            "User-Agent": "RoosterTest/1.0", "Range": "bytes=8888-"
                        }}];
                    };
                """.trimIndent(),
            )
            val original = StreamItem(name = "Episode", addonName = "Catalog", addonId = "embedded", url = "$base/catalog")
            val demand = ServerStreamSource("iptv:on-demand", "On Demand", false) {
                listOf(original.copy(addonId = "iptv:on-demand", addonName = "On Demand", url = "$base/provider"))
            }
            val targets = StreamSearchTargets(
                type = "series", videoId = "tmdb:1402:4:22", season = 4, episode = 22, streamAddons = emptyList(),
                serverSources = mergeCatalogSources(listOf(original), emptyList(), listOf(demand)),
                pluginProviderGroups = listOf(plugin).toPluginProviderGroups(emptyList(), false),
                debridConfiguration = "",
            )
            val results = withTimeout(15000) { StreamSearchSessions.search(1, targets, true).toList() }
            assertEquals(setOf("embedded", "iptv:on-demand"),
                results.filterIsInstance<StreamLoadCompletion.Addon>().map { it.group.addonId }.toSet())
            val result = results.filterIsInstance<StreamLoadCompletion.PluginScraper>().single()
            assertTrue(result.error == null, result.error)
            val stream = result.streams.single()
            val headers = DesktopPlaybackUserAgent.withDefaultUserAgent(
                sanitizePlaybackHeaders(stream.behaviorHints.proxyHeaders?.request))
            assertEquals("episode-4-22", headers["X-Playback-Test"])
            assertFalse(headers.containsKey("Range"))
            decode(requireNotNull(stream.playableDirectUrl), headers)
            assertTrue(requests.get() > 0)
            val reopened = withTimeout(3000) { StreamSearchSessions.search(1, targets, false).toList() }
            assertEquals(results, reopened)
        } finally {
            http.stop(0)
            StreamSearchSessions.clear()
        }
    }

    @Test
    fun onlyPublicIdsCanExpandEmbeddedSearchAndTemporaryTicketsAreNotReusable() {
        assertTrue(canCombineEmbeddedSources("tt1234567:4:22"))
        assertTrue(canCombineEmbeddedSources("tmdb:1402:4:22"))
        assertFalse(canCombineEmbeddedSources("private:https://example.test/movie"))
        assertTrue(isTemporaryRoosterStream("https://example.test/functions/v1/livetv-cloud/v1/stream?ticket=example"))
        assertFalse(isTemporaryRoosterStream("https://example.test/movie.mp4?ticket=example"))
        assertEquals(mapOf("Referer" to "https://example.test"), sanitizePlaybackHeaders(
            mapOf("X-Bad" to "one\r\ntwo", "Bad: Name" to "x", "Referer" to "https://example.test")))
    }

    @Suppress("FunctionName")
    private interface Mpv : Library {
        fun mpv_create(): Pointer?
        fun mpv_initialize(handle: Pointer): Int
        fun mpv_set_option_string(handle: Pointer, name: String, value: String): Int
        fun mpv_command(handle: Pointer, command: Array<String?>): Int
        fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
        fun mpv_get_property_string(handle: Pointer, name: String): Pointer?
        fun mpv_free(value: Pointer)
        fun mpv_terminate_destroy(handle: Pointer)
    }

    private interface CLibrary : Library {
        fun setlocale(category: Int, locale: String): Pointer?
    }

    private fun decode(url: String, headers: Map<String, String>) {
        NativePlayerBridge.ensureLoaded()
        val name = if (System.getProperty("os.name").startsWith("Mac")) "libmpv.2.dylib" else "libmpv-2.dll"
        val dll = requireNotNull(NativePlayerBridge.nativeLibraryDirectory).resolve(name)
        val mpv = Native.load(dll.absolutePath, Mpv::class.java)
        if (System.getProperty("os.name").startsWith("Mac")) {
            // Match startMpvWithSource in player_bridge.mm. The JVM can select a
            // non-C native locale; libmpv requires LC_NUMERIC=C on Darwin (4).
            val libc = Native.load(Platform.C_LIBRARY_NAME, CLibrary::class.java)
            requireNotNull(libc.setlocale(4, "C")) { "Cannot initialize the native numeric locale" }
        }
        val handle = requireNotNull(mpv.mpv_create()) { "mpv_create failed after native locale setup" }
        try {
            val fields = headers.entries.joinToString(",") { "${it.key}: ${it.value}" }
            for ((key, value) in mapOf("config" to "no", "vo" to "null", "ao" to "null",
                "http-header-fields" to fields, "keep-open" to "yes")) {
                assertTrue(mpv.mpv_set_option_string(handle, key, value) >= 0, key)
            }
            assertTrue(mpv.mpv_initialize(handle) >= 0)
            assertTrue(mpv.mpv_command(handle, arrayOf("loadfile", url, null)) >= 0)
            val deadline = System.nanoTime() + 10_000_000_000L
            while (System.nanoTime() < deadline) {
                when (mpv.mpv_wait_event(handle, 0.1).getInt(0)) {
                    1, 7 -> error("MPV ended before decoding a frame")
                    21 -> {
                        val width = requireNotNull(mpv.mpv_get_property_string(handle, "video-out-params/w"))
                        try { assertTrue(width.getString(0).toInt() > 0) } finally { mpv.mpv_free(width) }
                        return
                    }
                }
            }
            error("MPV did not start playback")
        } finally {
            mpv.mpv_terminate_destroy(handle)
        }
    }
}
