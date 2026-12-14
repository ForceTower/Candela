package dev.forcetower.candela.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.forcetower.candela.player.DolbyAudioDecoder
import dev.forcetower.candela.player.DolbyVisionMode
import dev.forcetower.candela.player.PlaybackSettings
import dev.forcetower.candela.player.TrackMemory
import dev.forcetower.candela.plex.ServerConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "candela")

data class Account(val token: String, val userName: String?, val thumb: String?)

/** Persisted app state: client identity, Plex account, selected server and playback settings. */
class SettingsStore(private val context: Context) {
    private object Keys {
        val clientId = stringPreferencesKey("client_id")
        val accountToken = stringPreferencesKey("account_token")
        val accountName = stringPreferencesKey("account_name")
        val accountThumb = stringPreferencesKey("account_thumb")
        val serverMachineId = stringPreferencesKey("server_machine_id")
        val serverName = stringPreferencesKey("server_name")
        val serverUrl = stringPreferencesKey("server_url")
        val serverToken = stringPreferencesKey("server_token")
        val serverRelay = booleanPreferencesKey("server_relay")
        val serverLocal = booleanPreferencesKey("server_local")
        val dolbyVisionMode = stringPreferencesKey("dolby_vision_mode")
        val dolbyAudioDecoder = stringPreferencesKey("dolby_audio_decoder")
        val audioLanguage = stringPreferencesKey("audio_language")
        val subtitleLanguage = stringPreferencesKey("subtitle_language")
        val softwareFallback = booleanPreferencesKey("software_video_fallback")
        val skipIntros = booleanPreferencesKey("skip_intros")
        val skipCredits = booleanPreferencesKey("skip_credits")
        val upNextSeconds = intPreferencesKey("up_next_seconds")
        val episodeEnd = stringPreferencesKey("episode_end")
        val subtitleMode = stringPreferencesKey("subtitle_mode")
        val subtitleSize = stringPreferencesKey("subtitle_size")
        val subtitleColor = stringPreferencesKey("subtitle_color")
        val subtitleEdge = stringPreferencesKey("subtitle_edge")
        val defaultZoom = stringPreferencesKey("default_zoom")

        fun tracks(key: String) = stringPreferencesKey("$TRACKS_PREFIX$key")
    }

    private companion object {
        const val TRACKS_PREFIX = "tracks:"
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun clientId(): String {
        context.dataStore.data.first()[Keys.clientId]?.let { return it }
        val id = "candela-" + UUID.randomUUID().toString()
        context.dataStore.edit { it[Keys.clientId] = id }
        return id
    }

    val account: Flow<Account?> = context.dataStore.data.map { p ->
        p[Keys.accountToken]?.let { Account(it, p[Keys.accountName], p[Keys.accountThumb]) }
    }

    val server: Flow<ServerConnection?> = context.dataStore.data.map { p ->
        val url = p[Keys.serverUrl] ?: return@map null
        val token = p[Keys.serverToken] ?: return@map null
        ServerConnection(
            baseUrl = url,
            token = token,
            machineIdentifier = p[Keys.serverMachineId].orEmpty(),
            name = p[Keys.serverName] ?: "Plex",
            isRelay = p[Keys.serverRelay] ?: false,
            isLocal = p[Keys.serverLocal] ?: false,
        )
    }

    val playbackSettings: Flow<PlaybackSettings> = context.dataStore.data.map { p ->
        PlaybackSettings(
            dolbyVisionMode = p[Keys.dolbyVisionMode]?.let { runCatching { DolbyVisionMode.valueOf(it) }.getOrNull() }
                ?: DolbyVisionMode.AUTO,
            dolbyAudioDecoder = p[Keys.dolbyAudioDecoder]?.let { runCatching { DolbyAudioDecoder.valueOf(it) }.getOrNull() }
                ?: DolbyAudioDecoder.AUTO,
            preferredAudioLanguage = p[Keys.audioLanguage],
            preferredSubtitleLanguage = p[Keys.subtitleLanguage],
            softwareVideoFallback = p[Keys.softwareFallback] ?: true,
        )
    }

    val playerPreferences: Flow<PlayerPreferences> = context.dataStore.data.map(::readPlayer)

    private fun readPlayer(p: Preferences): PlayerPreferences {
        val defaults = PlayerPreferences()
        return PlayerPreferences(
            skipIntros = p[Keys.skipIntros] ?: defaults.skipIntros,
            skipCredits = p[Keys.skipCredits] ?: defaults.skipCredits,
            upNextSeconds = p[Keys.upNextSeconds] ?: defaults.upNextSeconds,
            episodeEnd = enumOr(p[Keys.episodeEnd], defaults.episodeEnd),
            subtitleMode = enumOr(p[Keys.subtitleMode], defaults.subtitleMode),
            subtitleSize = enumOr(p[Keys.subtitleSize], defaults.subtitleSize),
            subtitleColor = enumOr(p[Keys.subtitleColor], defaults.subtitleColor),
            subtitleEdge = enumOr(p[Keys.subtitleEdge], defaults.subtitleEdge),
            defaultZoom = enumOr(p[Keys.defaultZoom], defaults.defaultZoom),
        )
    }

    suspend fun updatePlayer(transform: (PlayerPreferences) -> PlayerPreferences) {
        context.dataStore.edit { p ->
            val next = transform(readPlayer(p))
            p[Keys.skipIntros] = next.skipIntros
            p[Keys.skipCredits] = next.skipCredits
            p[Keys.upNextSeconds] = next.upNextSeconds
            p[Keys.episodeEnd] = next.episodeEnd.name
            p[Keys.subtitleMode] = next.subtitleMode.name
            p[Keys.subtitleSize] = next.subtitleSize.name
            p[Keys.subtitleColor] = next.subtitleColor.name
            p[Keys.subtitleEdge] = next.subtitleEdge.name
            p[Keys.defaultZoom] = next.defaultZoom.name
        }
    }

    /** Audio / subtitle choices kept for a show or movie ([key] includes the server). */
    suspend fun trackMemory(key: String): TrackMemory? =
        context.dataStore.data.first()[Keys.tracks(key)]?.let { runCatching { json.decodeFromString<TrackMemory>(it) }.getOrNull() }

    suspend fun saveTrackMemory(key: String, memory: TrackMemory) {
        context.dataStore.edit { it[Keys.tracks(key)] = json.encodeToString(memory) }
    }

    /** How many shows and movies have remembered track choices. */
    val trackMemoryCount: Flow<Int> = context.dataStore.data.map { p -> p.asMap().keys.count { it.name.startsWith(TRACKS_PREFIX) } }

    suspend fun forgetTrackMemory(key: String) {
        context.dataStore.edit { it.remove(Keys.tracks(key)) }
    }

    suspend fun clearTrackMemory() {
        context.dataStore.edit { p -> p.asMap().keys.filter { it.name.startsWith(TRACKS_PREFIX) }.forEach { p.remove(it) } }
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    suspend fun saveAccount(account: Account?) {
        context.dataStore.edit { p ->
            if (account == null) {
                p.remove(Keys.accountToken)
                p.remove(Keys.accountName)
                p.remove(Keys.accountThumb)
            } else {
                p[Keys.accountToken] = account.token
                account.userName?.let { p[Keys.accountName] = it } ?: p.remove(Keys.accountName)
                account.thumb?.let { p[Keys.accountThumb] = it } ?: p.remove(Keys.accountThumb)
            }
        }
    }

    suspend fun saveServer(server: ServerConnection?) {
        context.dataStore.edit { p ->
            if (server == null) {
                listOf(Keys.serverMachineId, Keys.serverName, Keys.serverUrl, Keys.serverToken).forEach { p.remove(it) }
                p.remove(Keys.serverRelay)
                p.remove(Keys.serverLocal)
            } else {
                p[Keys.serverMachineId] = server.machineIdentifier
                p[Keys.serverName] = server.name
                p[Keys.serverUrl] = server.baseUrl
                p[Keys.serverToken] = server.token
                p[Keys.serverRelay] = server.isRelay
                p[Keys.serverLocal] = server.isLocal
            }
        }
    }

    suspend fun updatePlayback(transform: (PlaybackSettings) -> PlaybackSettings) {
        val next = transform(playbackSettings.first())
        context.dataStore.edit { p ->
            p[Keys.dolbyVisionMode] = next.dolbyVisionMode.name
            p[Keys.dolbyAudioDecoder] = next.dolbyAudioDecoder.name
            next.preferredAudioLanguage?.let { p[Keys.audioLanguage] = it } ?: p.remove(Keys.audioLanguage)
            next.preferredSubtitleLanguage?.let { p[Keys.subtitleLanguage] = it } ?: p.remove(Keys.subtitleLanguage)
            p[Keys.softwareFallback] = next.softwareVideoFallback
        }
    }
}
