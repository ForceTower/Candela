package dev.forcetower.candela.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.forcetower.candela.player.DolbyAudioDecoder
import dev.forcetower.candela.player.DolbyVisionMode
import dev.forcetower.candela.player.PlaybackSettings
import dev.forcetower.candela.plex.ServerConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    }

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
