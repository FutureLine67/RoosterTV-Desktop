package com.nuvio.app.connect

import kotlinx.coroutines.awaitCancellation
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

private const val CONNECT_SERVICE = "_roostertv-connect._tcp.local."

internal fun desktopLanAddresses(): List<Inet4Address> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .distinct()

internal fun discoverDesktopLanReceivers(): List<InetSocketAddress> =
    desktopLanAddresses().take(3).flatMap { address ->
        runCatching {
            JmDNS.create(address).use { discovery ->
                discovery.list(CONNECT_SERVICE, 1_500)
                    .filter { it.port in 1..65535 && it.getPropertyString("v") == "1" }
                    .flatMap { service ->
                        service.inet4Addresses.filter { it.isSiteLocalAddress }
                            .map { InetSocketAddress(it, service.port) }
                    }
            }
        }.getOrDefault(emptyList())
    }.distinct().take(4)

internal suspend fun advertiseDesktopLanReceiver(address: Inet4Address, port: Int) {
    JmDNS.create(address).use { discovery ->
        discovery.registerService(ServiceInfo.create(CONNECT_SERVICE, "RoosterTV Desktop", port, 0, 0, mapOf("v" to "1")))
        awaitCancellation()
    }
}
