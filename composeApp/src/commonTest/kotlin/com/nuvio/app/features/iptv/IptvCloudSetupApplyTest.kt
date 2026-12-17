package com.nuvio.app.features.iptv

import com.nuvio.app.core.sync.LiveTvCloudSetup
import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class IptvCloudSetupApplyTest {
    @AfterTest
    fun reset() {
        IptvStorage.loadState = { null }
        IptvStorage.saveState = {}
        IptvRepository.cloudSetupLoader = { LiveTvCloudSetupClient.load(it) }
    }

    @Test
    fun accountSourcesApplyWhenThisComputerHasNoLocalSetup() = runTest {
        IptvStorage.loadState = { null }
        IptvStorage.saveState = {}
        IptvRepository.cloudSetupLoader = {
            LiveTvCloudSetup(
                playlists = listOf(
                    IptvPlaylist(
                        id = "cloud-1",
                        name = "Account IPTV",
                        kind = IptvSourceKind.XTREAM,
                        server = "https://panel.example",
                        username = "user",
                        password = "pass",
                    ),
                ),
                guides = listOf(
                    IptvEpgSource(id = "guide-1", name = "Account guide", url = "https://example.com/guide.xml"),
                ),
                sportsFollows = emptyList(),
            )
        }

        IptvRepository.reloadForProfile()
        IptvRepository.pullCloudSetup(profileId = 1)

        val state = IptvRepository.uiState.value
        assertEquals(listOf("Account IPTV"), state.playlists.map { it.name })
        assertEquals(listOf("Account guide"), state.epgSources.map { it.name })
    }
}
