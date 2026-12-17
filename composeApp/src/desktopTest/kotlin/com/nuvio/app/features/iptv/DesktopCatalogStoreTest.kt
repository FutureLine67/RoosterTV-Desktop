package com.nuvio.app.features.iptv

import java.nio.file.Files
import java.util.Properties
import kotlin.test.*

class DesktopCatalogStoreTest {
    @Test
    fun refreshSurvivesRestartWithoutMixingProfilesOrFallingBackToOldContent() {
        val directory = Files.createTempDirectory("catalog-roundtrip")
        val legacy = directory.resolve("iptv_catalog_p1.properties")
        val current = directory.resolve("iptv_catalog_p1.json.gz")
        try {
            val previous = Properties().apply { setProperty("catalog", "{}") }
            Files.newOutputStream(legacy).use { previous.store(it, null) }
            val store = DesktopCatalogStore(directory)
            assertEquals(IptvLocalCatalog(), store.load(1))
            val kind = IptvVodKind.SERIES
            val snapshot = IptvLocalCatalog(
                vodItems = (1L..10000L).map {
                    IptvVodItem("p", "Provider", "4k", kind, it, "Tv $it", null, description = "スポーツ • résumé",
                        backdrop = "https://example.org/$it.jpg", added = it)
                },
                vodCategories = listOf(IptvVodCategory("4k", "4K Series", kind, "p", "Provider"))
            )
            store.save(1, snapshot)
            val next = DesktopCatalogStore(directory)
            assertNull(next.load(2))
            assertEquals(snapshot, next.load(1))
            next.save(1, snapshot.copy(vodItems = snapshot.vodItems.take(1)))
            assertEquals(1, store.load(1)?.vodItems?.size)
            Files.write(current, byteArrayOf(0, 1, 2))
            assertNull(next.load(1))
        } finally {
            Files.deleteIfExists(legacy)
            Files.deleteIfExists(current)
            Files.deleteIfExists(directory)
        }
    }
}
