package dev.forcetower.candela.plex

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** A Plex Media Server that answered on the local network. */
data class DiscoveredServer(
    val address: String,
    val port: Int,
    val machineIdentifier: String,
    val name: String?,
) {
    /** As a connection candidate: plain http on the LAN, like Plex's own apps use for GDM finds. */
    fun toConnection() = PlexConnection(protocol = "http", address = address, port = port, uri = "http://$address:$port", local = true)
}

/**
 * Plex's local network discovery (GDM, "G'Day Mate"): a UDP `M-SEARCH` to port 32414, answered by
 * every server on the network with its machine identifier and port. Finds the server's LAN
 * address even when plex.tv doesn't list a reachable one (remote access off, a custom URL only),
 * which is how other Plex apps keep local playback on the local network.
 */
object GdmDiscovery {
    private const val PORT = 32414
    private val TARGETS = listOf("255.255.255.255", "239.0.0.250")
    private val SEARCH = "M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray()

    /** Servers that answer within [timeoutMs]; empty when there is no network or nobody answers. */
    suspend fun discover(timeoutMs: Int = 1_200): List<DiscoveredServer> = withContext(Dispatchers.IO) {
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 250
                for (target in TARGETS) {
                    runCatching { socket.send(DatagramPacket(SEARCH, SEARCH.size, InetAddress.getByName(target), PORT)) }
                }
                val found = linkedMapOf<String, DiscoveredServer>()
                val buffer = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val reply = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    parse(reply, packet.address.hostAddress ?: continue)?.let { found.putIfAbsent("${it.machineIdentifier}@${it.address}", it) }
                }
                found.values.toList()
            }
        }.getOrDefault(emptyList())
    }

    /** Parses one GDM reply (HTTP-style status line and headers) from [address]; null for anything but a media server. */
    fun parse(reply: String, address: String): DiscoveredServer? {
        val lines = reply.split("\r\n", "\n")
        if (lines.firstOrNull()?.contains("200") != true) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }.toMap()
        if (headers["content-type"]?.contains("plex/media-server") != true) return null
        val id = headers["resource-identifier"]?.takeIf { it.isNotEmpty() } ?: return null
        val port = headers["port"]?.toIntOrNull() ?: 32400
        return DiscoveredServer(address, port, id, headers["name"])
    }
}
