package dev.forcetower.candela.plex

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlexClientTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val identity = PlexClientIdentity(clientIdentifier = "test-client", version = "0.1", deviceName = "Test")

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.close()

    private fun serverClient() = PlexServerClient(
        http,
        identity,
        ServerConnection(server.url("/").toString().trimEnd('/'), "secret-token", "machine", "Test Server"),
    )

    @Test fun parsesSectionsAndSendsPlexHeaders() = runTest {
        server.enqueue(json(fixture("sections.json")))
        val sections = serverClient().sections()
        assertEquals(listOf("Movies", "Anime", "TV Shows"), sections.map { it.title })
        assertEquals(listOf("movie", "show", "show"), sections.map { it.type })

        val request = server.takeRequest()
        assertEquals("/library/sections", request.url.encodedPath)
        assertEquals("secret-token", request.headers["X-Plex-Token"])
        assertEquals("test-client", request.headers["X-Plex-Client-Identifier"])
        assertEquals("application/json", request.headers["Accept"])
    }

    @Test fun parsesDolbyVisionEpisodeWithStreams() = runTest {
        server.enqueue(json(fixture("episode_dv_p7.json")))
        val item = serverClient().metadata("7561")
        assertNotNull(item)
        item!!
        assertEquals("episode", item.type)
        assertEquals("S8 · E1", item.subtitle)
        assertEquals(listOf("credits", "intro"), item.markers.map { it.type })
        assertTrue(item.markers.first().final)
        assertEquals(105567L, item.markers.first { it.isIntro }.endTimeOffset)
        val part = item.media.single().parts.single()
        val video = part.streams.first { it.isVideo }
        assertTrue(video.doviPresent)
        assertEquals(7, video.doviProfile)
        assertEquals(6, video.doviBlCompatId)
        assertTrue(video.doviElPresent)
        val truehd = part.streams.first { it.codec == "truehd" }
        assertEquals(8, truehd.channels)
        assertEquals("dolby truehd + dolby atmos", truehd.profile)
        val subtitles = part.streams.filter { it.isSubtitle }
        assertEquals(listOf("pgs", "srt"), subtitles.map { it.codec })
        assertTrue(subtitles[1].isExternal)

        val client = serverClient()
        assertEquals(server.url("/library/parts/12918/1764897897/file.mkv").toString(), client.partUrl(part))
        assertEquals(server.url("/library/streams/900").toString(), client.streamUrl(subtitles[1]))
    }

    @Test fun reportsTimelineWithQueryParameters() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("").build())
        val item = PlexMetadata(ratingKey = "42", key = "/library/metadata/42", type = "movie", title = "X")
        serverClient().reportTimeline(item, PlexServerClient.PlaybackState.PAUSED, 61_000, 7_200_000)
        val url = server.takeRequest().url
        assertEquals("/:/timeline", url.encodedPath)
        assertEquals("42", url.queryParameter("ratingKey"))
        assertEquals("paused", url.queryParameter("state"))
        assertEquals("61000", url.queryParameter("time"))
        assertEquals("7200000", url.queryParameter("duration"))
    }

    @Test fun imageUrlUsesPhotoTranscoder() {
        val url = serverClient().imageUrl("/library/metadata/1/thumb/123", 300, 450)!!
        assertTrue(url.contains("/photo/:/transcode?"))
        assertTrue(url.contains("width=300"))
        assertTrue(url.contains("url=%2Flibrary%2Fmetadata%2F1%2Fthumb%2F123"))
        assertNull(serverClient().imageUrl(null, 1, 1))
    }

    @Test fun serversAreFilteredAndConnectionSelectionPrefersReachableLocal() = runTest {
        val tv = PlexTvClient(http, identity, server.url("/"))
        val reachable = server.url("/").toString().trimEnd('/')
        val resources = fixture("resources.json").replace("{{REACHABLE}}", reachable)
        server.enqueue(json(resources))
        val servers = tv.servers("account-token")
        assertEquals(listOf("Mac mini", "Odd Server"), servers.map { it.name })

        // The unreachable local connection (port 9) fails; the reachable one wins over the relay.
        server.enqueue(json("""{"MediaContainer":{"size":0,"machineIdentifier":"abc"}}"""))
        val connection = tv.selectConnection(servers.first(), timeoutMs = 1_000)
        assertNotNull(connection)
        assertEquals(reachable, connection!!.baseUrl)
        assertEquals("server-token", connection.token)
    }

    @Test fun authUrlEncodesPin() {
        val tv = PlexTvClient(http, identity)
        val url = tv.authUrl(PlexPin(id = 1, code = "ab cd"))
        assertTrue(url.startsWith("https://app.plex.tv/auth#?clientID=test-client"))
        assertTrue(url.contains("code=ab+cd"))
    }

    private fun json(body: String) = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "application/json").body(body).build()

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/$name")!!.bufferedReader().readText()
}
