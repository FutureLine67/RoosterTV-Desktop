package com.nuvio.app.connect

import kotlinx.coroutines.awaitCancellation
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

private const val connectService = "_roostertv-connect._tcp.local."

internal data class DesktopLanReceiver(
    val name: String,
    val endpoint: InetSocketAddress,
    val pin: String?,
    val transport: String?,
    val supportsReverseAccount: Boolean = false,
    val supportsRokuAccount: Boolean = false,
)

internal fun desktopLanAddresses(): List<Inet4Address> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress || it.isLinkLocalAddress }
        .distinct()

internal fun discoverDesktopLanReceivers(): List<DesktopLanReceiver> =
    desktopLanAddresses().flatMap { address ->
        runCatching {
            JmDNS.create(address).use { discovery ->
                discovery.list(connectService, 1_500)
                    .filter { it.port in 1..65535 && it.getPropertyString("v") == "1" }
                    .flatMap { service ->
                        service.inet4Addresses.filter { it.isSiteLocalAddress || it.isLinkLocalAddress }
                            .map { DesktopLanReceiver(service.name, InetSocketAddress(it, service.port), service.getPropertyString("pin"),
                                service.getPropertyString("transport"), service.getPropertyString("account") == "reverse-v1",
                                service.getPropertyString("account") == "roku-proof-v1") }
                    }
            }
        }.getOrDefault(emptyList())
    }.distinctBy { it.endpoint }.sortedBy { it.name.lowercase() }

internal suspend fun advertiseDesktopLanReceiver(address: Inet4Address, port: Int, pin: String) {
    JmDNS.create(address).use { discovery ->
        discovery.registerService(
            ServiceInfo.create(connectService, "RoosterTV Desktop", port, 0, 0, mapOf("v" to "1", "pin" to pin))
        )
        awaitCancellation()
    }
}
