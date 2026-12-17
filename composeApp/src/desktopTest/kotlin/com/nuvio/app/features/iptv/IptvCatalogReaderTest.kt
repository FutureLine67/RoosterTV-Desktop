package com.nuvio.app.features.iptv

import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class IptvCatalogReaderTest {
    @Test
    fun guideMatchesConfiguredChannelIdsAndDecodesTitles() = runTest {
        val body = ByteReadChannel(
            """
            <tv>
              <programme channel="local" start="20261211120000 -0600" stop="20261211130000 -0600">
                <title>Sports &amp; News</title>
              </programme>
              <programme channel="different" start="202612111200" stop="202612111300">
                <title>Other station</title>
              </programme>
            </tv>
            """.trimIndent(),
        )
        val guide = readDesktopIptvGuide(body, setOf("local"))
        assertEquals(setOf("local"), guide.programmes.keys)
        assertEquals("Sports & News", guide.programmes.getValue("local").single().title)
    }

    @Test
    fun readsThroughTheLastRowIncludingUncategorizedChannels() = runTest {
        val body = ByteReadChannel(
            """[{"stream_id":1,"category_id":"3"},{"stream_id":2,"name":"Local Sports"}]""",
        )
        val rows = readDesktopIptvCatalog(Json, body)
        assertEquals(listOf("1", "2"), rows.map { it.getValue("stream_id").jsonPrimitive.content })
    }
}
