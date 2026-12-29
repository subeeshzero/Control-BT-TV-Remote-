package com.control.bt7.adb

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object HotspotTvScanner {

    fun scanForAdbTvs(savedIp: String? = null): List<String> {
        val found = Collections.synchronizedSet(LinkedHashSet<String>())
        val localIps = getLocalIpv4Addresses()
        val candidateIps = LinkedHashSet<String>()

        // Always test the last saved IP first
        if (!savedIp.isNullOrBlank()) {
            candidateIps.add(savedIp.trim())
        }

        // Generate all /24 subnet IPs for active Wi-Fi & Hotspot interfaces
        for (localIp in localIps) {
            val parts = localIp.split(".")
            if (parts.size == 4) {
                val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                for (host in 1..254) {
                    val ip = "$prefix.$host"
                    if (ip != localIp) {
                        candidateIps.add(ip)
                    }
                }
            }
        }

        if (candidateIps.isEmpty()) return emptyList()

        val pool = Executors.newFixedThreadPool(64)
        for (ip in candidateIps) {
            pool.execute {
                if (isPort5555Open(ip)) {
                    found.add(ip)
                }
            }
        }
        pool.shutdown()
        try {
            pool.awaitTermination(3500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        } finally {
            pool.shutdownNow()
        }

        return found.toList()
    }

    private fun isPort5555Open(ip: String): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, AdbClient.ADB_PORT), 320)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun getLocalIpv4Addresses(): List<String> {
        val ips = LinkedHashSet<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                // Skip cellular data interfaces (rmnet/ccmni) so we only scan Hotspot/Wi-Fi LAN!
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") || name.startsWith("tun")) {
                    continue
                }
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (isPrivateLanIp(ip)) {
                            ips.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return ips.toList()
    }

    private fun isPrivateLanIp(ip: String): Boolean {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")
    }
}
