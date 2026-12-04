package com.github.andreyasadchy.xtra.ui.player.cast

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.MulticastSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.Collections

/**
 * One-shot SSDP scan. Call from Dispatchers.IO; it owns its socket and multicast lock
 * only for the duration of this scan and does not run in the background.
 */
internal class DlnaRendererDiscovery(context: Context) {

    private val appContext = context.applicationContext

    fun discover(timeoutMs: Int = DEFAULT_TIMEOUT_MS): List<DlnaSsdp.Response> {
        require(timeoutMs in 500..10_000) { "Discovery timeout must be 0.5–10 seconds" }
        val localAddress = HlsRelayLanAddress.findAdvertisableAddress() ?: return emptyList()
        val networkInterface = Collections.list(NetworkInterface.getNetworkInterfaces())
            .firstOrNull { network ->
                try {
                    network.isUp && Collections.list(network.inetAddresses).any {
                        it == localAddress
                    }
                } catch (_: Exception) {
                    false
                }
            } ?: return emptyList()

        val wifiManager = appContext.getSystemService(WifiManager::class.java)
        val multicastLock = try {
            wifiManager?.createMulticastLock("Xtra-DLNA-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: SecurityException) {
            null
        }

        val found = linkedMapOf<String, DlnaSsdp.Response>()
        try {
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(localAddress, 0))
                socket.soTimeout = 250
                socket.networkInterface = networkInterface
                val group = InetAddress.getByName(DlnaSsdp.MULTICAST_ADDRESS)
                socket.joinGroup(InetSocketAddress(group, DlnaSsdp.PORT), networkInterface)

                try {
                    val request = DlnaSsdp.searchRequest()
                    socket.send(
                        DatagramPacket(
                            request,
                            request.size,
                            group,
                            DlnaSsdp.PORT
                        )
                    )

                    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                    val buffer = ByteArray(MAX_PACKET_BYTES)
                    while (System.nanoTime() < deadline) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        if (packet.length <= 0) continue
                        val source = packet.address as? Inet4Address ?: continue
                        val response = DlnaSsdp.parseResponse(
                            String(packet.data, packet.offset, packet.length, Charsets.US_ASCII),
                            source
                        ) ?: continue
                        found.putIfAbsent(response.uniqueServiceName, response)
                    }
                } finally {
                    try {
                        socket.leaveGroup(InetSocketAddress(group, DlnaSsdp.PORT), networkInterface)
                    } catch (_: Exception) {
                        // Socket close below also drops membership.
                    }
                }
            }
        } catch (_: Exception) {
            // Discovery is best-effort; network changes and multicast filtering are normal.
        } finally {
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: RuntimeException) {
                // Do not let lock cleanup crash playback or the UI.
            }
        }
        return found.values.toList()
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 3_000
        private const val MAX_PACKET_BYTES = 8 * 1024
    }
}
