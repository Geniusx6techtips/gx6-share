// Share GX6 — LAN discovery over UDP broadcast (pure JVM).
// Presence beacons while Receive is on; a QUERY from a searching
// phone gets a unicast PRESENCE reply. No internet, no account.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

class Discovery(
    private val deviceId: String,
    private val deviceName: () -> String,
    private val httpPort: Int = ShareConst.HTTP_PORT,
    private val receiving: () -> Boolean,
    private val onDevice: (DiscoveredDevice) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var socket: DatagramSocket? = null
    @Volatile var broadcasting = false

    fun start() {
        if (running.get()) return
        try {
            val sock = DatagramSocket(ShareConst.UDP_PORT)
            sock.broadcast = true
            sock.reuseAddress = true
            socket = sock
            running.set(true)
            Thread({
                val buf = ByteArray(2048)
                while (running.get()) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val from = packet.address.hostAddress ?: continue
                        val parsed = DiscoveryMsg.parse(
                            packet.data, packet.length, from, System.currentTimeMillis()
                        ) ?: continue
                        val (kind, device) = parsed
                        if (device.id == deviceId) continue
                        if (kind == "PRESENCE") {
                            onDevice(device)
                        } else if (kind == "QUERY" && receiving()) {
                            sendTo(packet.address, "PRESENCE")
                            onDevice(device)
                        }
                    } catch (e: Exception) {
                        if (!running.get()) break
                    }
                }
            }, "gx6-share-discovery").apply { isDaemon = true }.start()
            Thread({
                while (running.get()) {
                    if (broadcasting && receiving()) broadcast("PRESENCE")
                    try { Thread.sleep(3000) } catch (_: InterruptedException) {}
                }
            }, "gx6-share-beacon").apply { isDaemon = true }.start()
        } catch (e: Exception) {
            // Discovery is best-effort; manual IP entry always works.
            running.set(false)
        }
    }

    fun stop() {
        running.set(false)
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    fun query() = broadcast("QUERY")

    private fun broadcast(kind: String) {
        val sock = socket ?: return
        val data = DiscoveryMsg.encode(kind, deviceId, deviceName(), httpPort)
        for (addr in broadcastAddresses()) {
            try {
                sock.send(DatagramPacket(data, data.size, addr, ShareConst.UDP_PORT))
            } catch (_: Exception) {}
        }
    }

    private fun sendTo(addr: InetAddress, kind: String) {
        val sock = socket ?: return
        val data = DiscoveryMsg.encode(kind, deviceId, deviceName(), httpPort)
        try {
            sock.send(DatagramPacket(data, data.size, addr, ShareConst.UDP_PORT))
        } catch (_: Exception) {}
    }

    companion object {
        fun broadcastAddresses(): List<InetAddress> {
            val out = ArrayList<InetAddress>()
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in iface.interfaceAddresses) {
                        addr.broadcast?.let { out.add(it) }
                    }
                }
            } catch (_: Exception) {}
            if (out.isEmpty()) {
                try { out.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
            }
            return out
        }

        /** This device's LAN IPv4, preferring Wi-Fi style interfaces. */
        fun localIpv4(): String? {
            var fallback: String? = null
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr.isLoopbackAddress || addr.hostAddress?.contains(':') == true) continue
                        val ip = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan") || iface.name.startsWith("eth")) return ip
                        if (fallback == null && addr.isSiteLocalAddress) fallback = ip
                    }
                }
            } catch (_: Exception) {}
            return fallback
        }
    }
}
