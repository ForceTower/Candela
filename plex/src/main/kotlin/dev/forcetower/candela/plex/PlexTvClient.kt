package dev.forcetower.candela.plex

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** plex.tv account API: PIN sign-in and server discovery. */
class PlexTvClient(
    private val http: OkHttpClient,
    private val identity: PlexClientIdentity,
    private val baseUrl: HttpUrl = "https://clients.plex.tv".toHttpUrl(),
) {
    /** Creates a sign-in PIN. Show [authUrl] to the user, then [awaitAuthToken]. */
    suspend fun createPin(): PlexPin {
        val url = baseUrl.newBuilder().addPathSegments("api/v2/pins").addQueryParameter("strong", "true").build()
        val request = Request.Builder().url(url).plexHeaders(identity, null).post(ByteArray(0).toRequestBody()).build()
        return PlexJson.decodeFromString(PlexPin.serializer(), http.executeForBody(request))
    }

    suspend fun checkPin(id: Long): PlexPin {
        val url = baseUrl.newBuilder().addPathSegments("api/v2/pins/$id").build()
        val request = Request.Builder().url(url).plexHeaders(identity, null).get().build()
        return PlexJson.decodeFromString(PlexPin.serializer(), http.executeForBody(request))
    }

    /** Polls the PIN until the user approves it, returning the account token (null on timeout). */
    suspend fun awaitAuthToken(pin: PlexPin, timeoutMs: Long = 10 * 60_000L, intervalMs: Long = 2_000L): String? =
        withTimeoutOrNull(timeoutMs) {
            var token: String? = null
            while (token.isNullOrEmpty()) {
                token = try {
                    checkPin(pin.id).authToken
                } catch (_: PlexException) {
                    null // transient network failure: keep polling
                }
                if (token.isNullOrEmpty()) delay(intervalMs)
            }
            token
        }

    /** Browser URL where the user approves [pin]. */
    fun authUrl(pin: PlexPin): String {
        fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
        return "https://app.plex.tv/auth#?clientID=${enc(identity.clientIdentifier)}" +
            "&code=${enc(pin.code)}&context%5Bdevice%5D%5Bproduct%5D=${enc(identity.product)}"
    }

    suspend fun user(token: String): PlexUser {
        val url = baseUrl.newBuilder().addPathSegments("api/v2/user").build()
        val request = Request.Builder().url(url).plexHeaders(identity, token).get().build()
        return PlexJson.decodeFromString(PlexUser.serializer(), http.executeForBody(request))
    }

    suspend fun servers(token: String): List<PlexResource> {
        val url = baseUrl.newBuilder().addPathSegments("api/v2/resources")
            .addQueryParameter("includeHttps", "1")
            .addQueryParameter("includeRelay", "1")
            .addQueryParameter("includeIPv6", "1")
            .build()
        val request = Request.Builder().url(url).plexHeaders(identity, token).get().build()
        val body = http.executeForBody(request)
        return PlexJson.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(PlexResource.serializer()),
            body,
        ).filter { it.isServer }
    }

    /**
     * Probes the server's connections concurrently and returns the best reachable one:
     * local direct connections first, then remote direct, then relay (bandwidth-limited).
     */
    /**
     * Probes the server's connections and returns the best one that answers: local before remote
     * before relay. [lan] adds the server's addresses found by [GdmDiscovery], for networks where
     * plex.tv lists no reachable local address.
     */
    suspend fun selectConnection(resource: PlexResource, lan: List<DiscoveredServer> = emptyList(), timeoutMs: Long = 4_000L): ServerConnection? {
        val token = resource.accessToken ?: return null
        val discovered = lan.filter { it.machineIdentifier == resource.clientIdentifier }.map { it.toConnection() }
        val candidates = (resource.connections + discovered).distinctBy { it.uri }.sortedWith(
            compareBy<PlexConnection>({ it.relay }, { !it.local }, { it.ipv6 }, { it.protocol != "https" }),
        )
        if (candidates.isEmpty()) return null
        val probeClient = http.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        return coroutineScope {
            val probes = candidates.map { connection ->
                async {
                    val ok = runCatching {
                        val request = Request.Builder().url(connection.uri.trimEnd('/') + "/identity")
                            .plexHeaders(identity, token).get().build()
                        probeClient.executeForBody(request)
                    }.isSuccess
                    connection to ok
                }
            }
            // Respect priority order: take the first candidate (by priority) that answered.
            probes.map { it.await() }.firstOrNull { it.second }?.first?.let { connection ->
                ServerConnection(
                    baseUrl = connection.uri.trimEnd('/'),
                    token = token,
                    machineIdentifier = resource.clientIdentifier,
                    name = resource.name,
                    isRelay = connection.relay,
                    isLocal = connection.local,
                )
            }
        }
    }
}

/** A resolved connection to one Plex Media Server. */
data class ServerConnection(
    val baseUrl: String,
    val token: String,
    val machineIdentifier: String,
    val name: String,
    val isRelay: Boolean = false,
    val isLocal: Boolean = false,
)
