package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals

class GuideCategoryRowsTest {
    @Test
    fun providerSectionsKeepIdenticalGroupNamesSeparateAndShortcutsGlobal() {
        val one = IptvChannel("a", "First", 1, "One", null, "g:news", "News", 1, "one")
        val two = one.copy(playlistId = "b", playlistName = "Second", name = "Two")
        val state = IptvUiState(channels = listOf(one, two), selectedGroupPlaylistId = "b",
            selectedGroupId = one.groupId, favorites = setOf(one.key))
        val rows = guideCategoryRows(state)
        assertEquals(listOf("Favorites", "Recently watched", "All channels", "First", "News", "Second", "News"),
            rows.map { it.label })
        assertEquals(rows.size, rows.distinctBy { it.key }.size)
        assertEquals(listOf(1, 0, 2, 1, 1, 1, 1), rows.map { it.count })
        assertEquals(listOf(two), state.channelsIn(one.groupId, null))
        assertEquals(listOf(one), state.channelsIn(IptvGroup.FAVORITES, null))
        assertEquals(listOf(one, two), state.channelsIn(IptvGroup.ALL, null))
    }

    @Test
    fun honorsProviderGroupOrderWithoutReorderingChannels() {
        val news = IptvChannel("a", "First", 1, "One", null, "g:news", "News", 1, "one", providerGroupOrder = 8)
        val sports = news.copy(streamId = 2, groupId = "g:sports", groupName = "Sports", providerGroupOrder = 0)
        val state = IptvUiState(channels = listOf(news, sports))
        assertEquals(listOf("Sports", "News"), guideCategoryRows(state).drop(3).map { it.label })
        assertEquals(listOf(news, sports), state.channelsIn(IptvGroup.ALL, null))
    }
}
