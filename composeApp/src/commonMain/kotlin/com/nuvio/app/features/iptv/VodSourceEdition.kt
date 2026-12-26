package com.nuvio.app.features.iptv

/** Provider labels describe the catalog edition, even when audio track metadata is unavailable. */
internal object VodSourceEdition {
    private val labels = mapOf(
        "en" to "English", "eng" to "English",
        "fr" to "French", "fre" to "French", "fra" to "French",
        "es" to "Spanish", "spa" to "Spanish",
        "de" to "German", "ger" to "German", "deu" to "German",
        "it" to "Italian", "ita" to "Italian",
        "pl" to "Polish", "pol" to "Polish",
        "pt" to "Portuguese", "por" to "Portuguese",
        "sc" to "Nordic edition", "multi" to "Multilingual edition",
        "msub" to "Multilingual subtitles"
    )
    private val suffix = Regex("""(?:\s*[-_]\s*|\s+|\s*\()(${labels.keys.joinToString("|")})\)?\s*$""", RegexOption.IGNORE_CASE)
    private val region = Regex("""\s*\((US|UK)\)\s*$""", RegexOption.IGNORE_CASE)

    fun label(title: String): String? = suffix.find(title)?.groupValues?.get(1)?.lowercase()?.let(labels::get)

}
