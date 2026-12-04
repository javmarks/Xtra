package com.github.andreyasadchy.xtra.ui.player.cast

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

/**
 * Finds a phone-owned IPv4 address suitable for advertising the temporary DLNA relay.
 * Never advertises wildcard, loopback, link-local, or non-IPv4 addresses.
 */
internal object HlsRelayLanAddress {

    internal data class Candidate(
        val interfaceName: String,
        val isUp: Boolean,
        val isLoopback: Boolean,
        val isVirtual: Boolean,
        val address: InetAddress
    )

    fun findAdvertisableAddress(): Inet4Address? {
        val candidates = mutableListOf<Candidate>()
        val interfaces = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (_: Exception) {
            return null
        }

        interfaces.forEach { networkInterface ->
            val up = try { networkInterface.isUp } catch (_: Exception) { false }
            val loopback = try { networkInterface.isLoopback } catch (_: Exception) { true }
            val virtual = try { networkInterface.isVirtual } catch (_: Exception) { true }
            if (up && !loopback && !virtual) {
                try {
                    Collections.list(networkInterface.inetAddresses).forEach { address ->
                        candidates += Candidate(
                            networkInterface.name.orEmpty(),
                            up,
                            loopback,
                            virtual,
                            address
                        )
                    }
                } catch (_: Exception) {
                    // An interface disappearing during enumeration is harmless.
                }
            }
        }
        return selectAddress(candidates)
    }

    internal fun selectAddress(candidates: List<Candidate>): Inet4Address? {
        val eligible = candidates.filter { candidate ->
            candidate.isUp &&
                !candidate.isLoopback &&
                !candidate.isVirtual &&
                candidate.address is Inet4Address &&
                candidate.address.isSiteLocalAddress &&
                !candidate.address.isLinkLocalAddress &&
                !candidate.address.isAnyLocalAddress &&
                !candidate.address.isLoopbackAddress
        }
        return eligible.sortedBy { candidate ->
            when {
                candidate.interfaceName.equals("wlan0", ignoreCase = true) -> 0
                candidate.interfaceName.startsWith("wlan", ignoreCase = true) -> 1
                candidate.interfaceName.equals("eth0", ignoreCase = true) -> 2
                else -> 3
            }
        }.firstOrNull()?.address as? Inet4Address
    }

    fun baseUrl(address: Inet4Address, port: Int): String {
        require(port in 1..65535) { "Relay port must be valid" }
        return "http://${address.hostAddress}:$port"
    }
}
