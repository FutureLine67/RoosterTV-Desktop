package com.nuvio.app.features.sports

import com.nuvio.app.features.iptv.IptvChannel
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.player.PlayerLaunch

/** A broadcaster or a single team's name alone is too weak for automatic switching. */
internal fun PlayerLaunch.withGameBackups(
    matches: List<SportsChannelHit>,
    resolve: (IptvChannel) -> PlayerLaunch? = IptvRepository::channelLaunch,
): PlayerLaunch {
    val backups = matches.asSequence()
        .filter { it.confidence == SportsMatchConfidence.STRONG }
        .distinctBy { it.channel.key }
        .mapNotNull { resolve(it.channel) }
        .filter { it.profileId == profileId && it.sourceUrl.isNotBlank() && it.sourceUrl != sourceUrl }
        .distinctBy { it.sourceUrl }
        .toList()
    return copy(liveChannelBackups = backups)
}
