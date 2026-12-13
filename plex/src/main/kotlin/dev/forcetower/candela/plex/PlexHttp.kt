package dev.forcetower.candela.plex

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class PlexException(message: String, val code: Int? = null, cause: Throwable? = null) : IOException(message, cause)

/** Identifies this app to Plex (sent as X-Plex-* headers on every request). */
data class PlexClientIdentity(
    val clientIdentifier: String,
    val product: String = "Candela",
    val version: String = "1.0",
    val platform: String = "Android",
    val platformVersion: String = "",
    val device: String = "",
    val deviceName: String = "",
) {
    fun headers(token: String? = null): Map<String, String> = buildMap {
        put("Accept", "application/json")
        put("X-Plex-Client-Identifier", clientIdentifier)
        put("X-Plex-Product", product)
        put("X-Plex-Version", version)
        put("X-Plex-Platform", platform)
        if (platformVersion.isNotEmpty()) put("X-Plex-Platform-Version", platformVersion)
        if (device.isNotEmpty()) put("X-Plex-Device", device)
        if (deviceName.isNotEmpty()) put("X-Plex-Device-Name", deviceName)
        put("X-Plex-Provides", "player")
        if (token != null) put("X-Plex-Token", token)
    }
}

internal val PlexJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

internal suspend fun OkHttpClient.executeForBody(request: Request): String = withContext(Dispatchers.IO) {
    val response: Response = try {
        newCall(request).execute()
    } catch (e: IOException) {
        throw PlexException("Network error: ${e.message}", cause = e)
    }
    response.use {
        val body = it.body.string()
        if (!it.isSuccessful) throw PlexException("HTTP ${it.code} for ${request.url.encodedPath}", it.code)
        body
    }
}

internal fun Request.Builder.plexHeaders(identity: PlexClientIdentity, token: String?): Request.Builder = apply {
    identity.headers(token).forEach { (k, v) -> header(k, v) }
}
