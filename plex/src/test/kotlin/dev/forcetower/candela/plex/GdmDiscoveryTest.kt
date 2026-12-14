package dev.forcetower.candela.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GdmDiscoveryTest {
    @Test fun parsesAMediaServerReply() {
        val reply = "HTTP/1.0 200 OK\r\nContent-Type: plex/media-server\r\nResource-Identifier: abc123\r\n" +
            "Name: Living Room\r\nPort: 32400\r\nUpdated-At: 1700000000\r\nVersion: 1.43.6\r\n\r\n"
        val server = GdmDiscovery.parse(reply, "192.168.0.20")!!
        assertEquals(DiscoveredServer("192.168.0.20", 32400, "abc123", "Living Room"), server)
        assertEquals("http://192.168.0.20:32400", server.toConnection().uri)
        assertEquals(true, server.toConnection().local)
    }

    @Test fun ignoresOtherReplies() {
        assertNull(GdmDiscovery.parse("HTTP/1.0 200 OK\r\nContent-Type: plex/media-player\r\nResource-Identifier: x\r\n\r\n", "10.0.0.2"))
        assertNull(GdmDiscovery.parse("HTTP/1.0 404 Not Found\r\n\r\n", "10.0.0.2"))
        assertNull(GdmDiscovery.parse("HTTP/1.0 200 OK\r\nContent-Type: plex/media-server\r\n\r\n", "10.0.0.2"))
    }
}
