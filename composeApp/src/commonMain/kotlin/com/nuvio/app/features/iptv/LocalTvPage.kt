package com.nuvio.app.features.iptv

import androidx.compose.runtime.*
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.player.PlayerLaunch
import com.roostertv.local.*
import io.github.jan.supabase.auth.auth

@Composable
internal fun LocalTvPage(play: (PlayerLaunch) -> Unit) {
    val account by ProfileRepository.state.collectAsState()
    val profile = account.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    LaunchedEffect(profile) { IptvRepository.ensureLoaded() }
    val state by IptvRepository.uiState.collectAsState()
    val feeds = remember(state.channels, state.hiddenGroups, state.hiddenChannels) {
        state.channelsIn(IptvGroup.ALL, null).map {
            Feed(it, it.name, it.logo, listOfNotNull(it.epgChannelId, it.groupName).joinToString(" "))
        }
    }
    LocalPanel(profile, feeds,
        request = { zip -> loadLocal(profile, zip, SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken) },
        guideNow = { channel, at ->
            val (now, next) = state.nowAndNext(channel, at)
            listOfNotNull(now?.title?.let { "Now $it" }, next?.title?.let { "Next $it" })
                .joinToString(" · ").takeIf { it.isNotBlank() }
        },
        play = { ch ->
            if (profile == ProfileRepository.activeProfileId &&
                IptvRepository.uiState.value.channelsIn(IptvGroup.ALL, null).any { it == ch }) {
                IptvRepository.channelLaunch(ch)?.let(play)
            }
        })
}
