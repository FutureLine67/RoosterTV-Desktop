package com.nuvio.app.features.sports

import kotlinx.serialization.Serializable

/** Only explicit edits are uploaded. Old local-only follows and imported snapshots are not edits. */
@Serializable
internal data class SportsEdits(
    val owner: String,
    val profile: Int,
    val teams: Map<String, SportsFollow?> = emptyMap(),
    val pins: Map<String, Boolean> = emptyMap(),
    val words: Map<String, Boolean> = emptyMap(),
    val exclusions: Map<String, Boolean> = emptyMap(),
    val order: List<String>? = null,
) {
    val preferenceKeys: Set<String> get() = buildSet {
        if (words.isNotEmpty()) add("words")
        if (exclusions.isNotEmpty()) add("excludedGuideTitles")
        if (order != null) add("order")
    }

    fun preference(key: String, before: SportsRowPreferences, after: SportsRowPreferences): SportsEdits {
        fun changes(old: List<String>, new: List<String>): Map<String, Boolean> =
            (old - new.toSet()).associateWith { false } + (new - old.toSet()).associateWith { true }
        return when (key) {
            "words" -> copy(words = words + changes(before.words, after.words))
            "excludedGuideTitles" -> copy(exclusions = exclusions + changes(before.excludedGuideTitles, after.excludedGuideTitles))
            "order" -> copy(order = after.order)
            else -> this
        }
    }
}
