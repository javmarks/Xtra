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
    var lastDiagnostic: String = "Discovery has not run"
        private set

    fun discover(timeoutMs: Int = DEFAULT_TIMEOUT_MS): List<DlnaSsdp.Response> {
        require(timeoutMs in 500..10_000) { "Discovery timeout must be 0.5–10 seconds" }
        val localAddress = HlsRelayLanAddress.findAdvertisableAddress() ?: run {
            lastDiagnostic = "No usable Wi-Fi IPv4 address found"
            return emptyList()
        }
        val networkInterface = Collections.list(NetworkInterface.getNetworkInterfaces())
            .firstOrNull { network ->
                try {
                    network.isUp && Collections.list(network.inetAddresses).any {
                        it == localAddress
                    }
                } catch (_: Exception) {
                    false
                }
            } ?: run {
                lastDiagnostic = "No active network interface for the phone's LAN address"
                return emptyList()
            }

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
        var receivedPackets = 0
        var rejectedPackets = 0
        var socketFailure: Exception? = null
        try {
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(localAddress, 0))
                socket.soTimeout = 250
                socket.networkInterface = networkInterface
                val group = InetAddress.getByName(DlnaSsdp.MULTICAST_ADDRESS)
                socket.joinGroup(InetSocketAddress(group, DlnaSsdp.PORT), networkInterface)

                try {
                    DlnaSsdp.SEARCH_TARGETS.forEach { target ->
                        val request = DlnaSsdp.searchRequest(target)
                        socket.send(DatagramPacket(request, request.size, group, DlnaSsdp.PORT))
                    }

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
                        receivedPackets++
                        val source = packet.address as? Inet4Address
                        val response = source?.let {
                            DlnaSsdp.parseResponse(
                                String(packet.data, packet.offset, packet.length, Charsets.US_ASCII),
                                it
                            )
                        }
                        if (response == null) {
                            rejectedPackets++
                            continue
                        }
                        found.putIfAbsent(response.location.toString(), response)
                    }
                } finally {
                    try {
                        socket.leaveGroup(InetSocketAddress(group, DlnaSsdp.PORT), networkInterface)
                    } catch (_: Exception) {
                        // Socket close below also drops membership.
                    }
                }
            }
        } catch (error: Exception) {
            socketFailure = error
        } finally {
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: RuntimeException) {
                // Do not let lock cleanup crash playback or the UI.
            }
        }
        lastDiagnostic = when {
            socketFailure != null -> "SSDP network scan failed (${socketFailure?.javaClass?.simpleName ?: "network error"})"
            found.isNotEmpty() -> "Received $receivedPackets SSDP replies; accepted ${found.size} device response(s)"
            receivedPackets == 0 -> "No SSDP replies received; multicast discovery may be blocked or the TV receiver is not advertising on this Wi-Fi network"
            else -> "Received $receivedPackets SSDP packet(s), but rejected $rejectedPackets as unsupported or invalid responses"
        }
        return found.values.toList()
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 3_000
        private const val MAX_PACKET_BYTES = 8 * 1024
    }
}
