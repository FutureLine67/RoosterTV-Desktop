package com.nuvio.app.features.iptv

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeToSequence
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader

@OptIn(ExperimentalSerializationApi::class)
internal suspend fun readDesktopIptvCatalog(json: Json, channel: ByteReadChannel): List<JsonObject> =
    runInterruptible(Dispatchers.IO) {
        channel.toInputStream().use { stream ->
            json.decodeToSequence<JsonElement>(stream).mapNotNull { it as? JsonObject }.toList()
        }
    }

internal suspend fun readDesktopIptvGuide(
    channel: ByteReadChannel,
    allowedChannelIds: Set<String>,
): GuideBundle = runInterruptible(Dispatchers.IO) {
    val factory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    val programmes = HashMap<String, MutableList<IptvProgramme>>()
    channel.toInputStream().use { stream ->
        val xml = factory.createXMLStreamReader(stream)
        try {
            while (xml.hasNext()) {
                if (xml.next() != XMLStreamConstants.START_ELEMENT || xml.localName != "programme") continue
                val id = xml.getAttributeValue(null, "channel") ?: continue
                if (id !in allowedChannelIds) continue
                val rows = programmes.getOrPut(id) { ArrayList() }
                if (rows.size >= IptvApi.MAX_GUIDE_PROGRAMMES_PER_CHANNEL) continue
                xml.readProgramme()?.let { rows += it }
            }
        } finally {
            xml.close()
        }
    }
    GuideBundle(programmes.filterValues { it.isNotEmpty() }.mapValues { (_, rows) -> rows.sortedBy { it.startMs } })
}

private fun XMLStreamReader.readProgramme(): IptvProgramme? {
    val start = getAttributeValue(null, "start")?.let(IptvApi::parseXmltvTime) ?: return null
    val stop = getAttributeValue(null, "stop")?.let(IptvApi::parseXmltvTime) ?: return null
    if (start <= 0 || stop <= start) return null
    var title: String? = null
    var description: String? = null
    while (hasNext()) {
        when (next()) {
            XMLStreamConstants.END_ELEMENT -> if (localName == "programme") break
            XMLStreamConstants.START_ELEMENT -> when (localName) {
                "title" -> if (title == null) title = elementText.trim()
                "desc" -> if (description == null) description = elementText.trim()
            }
        }
    }
    return IptvProgramme(start, stop, title?.ifBlank { null } ?: "No information", description?.ifBlank { null })
}
