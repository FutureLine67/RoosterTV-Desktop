package com.nuvio.app.features.iptv

import com.nuvio.app.core.storage.DesktopCache
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Keep the full guide and all VOD artwork out of the in-memory preferences map. */
@OptIn(ExperimentalSerializationApi::class)
internal class DesktopCatalogStore(private val root: Path) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun snapshot(profile: Int) = root.resolve("iptv_catalog_p$profile.json.gz")

    fun load(profile: Int): IptvLocalCatalog? {
        val file = snapshot(profile)
        if (Files.exists(file)) {
            return try {
                GZIPInputStream(Files.newInputStream(file).buffered(), 65536).use {
                    json.decodeFromStream<IptvLocalCatalog>(it)
                }
            } catch (_: Exception) {
                // A damaged snapshot must not bring back channels from an obsolete playlist.
                null
            }
        }
        // Older installs stored a single JSON string. Read once without holding on to the extra copy.
        val legacy = root.resolve("iptv_catalog_p$profile.properties")
        if (!Files.exists(legacy)) return null
        val properties = Properties()
        Files.newInputStream(legacy).buffered().use { properties.load(it) }
        return properties.getProperty("catalog")?.let { json.decodeFromString<IptvLocalCatalog>(it) }
    }

    @Synchronized
    fun save(profile: Int, catalog: IptvLocalCatalog) {
        DesktopCache.writeAtomically(snapshot(profile)) { pending ->
            val output = object : GZIPOutputStream(Files.newOutputStream(pending).buffered(), 65536) {
                init { def.setLevel(Deflater.BEST_SPEED) }
            }
            output.use { json.encodeToStream(catalog, it) }
        }
    }
}
