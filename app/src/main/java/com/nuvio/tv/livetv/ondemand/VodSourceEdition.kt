package com.nuvio.tv.livetv.ondemand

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

    fun baseTitle(title: String): String? {
        val match = suffix.find(title) ?: return null
        val base = title.substring(0, match.range.first)
        return if (match.groupValues[1].equals("msub", true)) base.replace(region, "") else base
    }

    fun normalizedKeys(base: String): List<String> =
        (labels.keys + listOf("usmsub", "ukmsub")).map { base + it }
}
