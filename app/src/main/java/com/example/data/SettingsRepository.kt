package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.BridgeMode
import com.example.model.ProxyConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.bridgeDataStore: DataStore<Preferences> by preferencesDataStore(name = "vpn_bridge_prefs")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val MODE = stringPreferencesKey("bridge_mode")
        val HTTP_PORT = intPreferencesKey("http_port")
        val SOCKS_ENABLED = booleanPreferencesKey("socks_enabled")
        val SOCKS_PORT = intPreferencesKey("socks_port")
        val KILL_SWITCH = booleanPreferencesKey("kill_switch")
        val AUTH_ENABLED = booleanPreferencesKey("auth_enabled")
        val AUTH_USERNAME = stringPreferencesKey("auth_username")
        val AUTH_PASSWORD = stringPreferencesKey("auth_password")
        val CUSTOM_WIFI_ENABLED = booleanPreferencesKey("custom_wifi_enabled")
        val CUSTOM_WIFI_NAME = stringPreferencesKey("custom_wifi_name")
        val CUSTOM_WIFI_PASSWORD = stringPreferencesKey("custom_wifi_password")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    val configFlow: Flow<ProxyConfig> = context.bridgeDataStore.data.map { prefs ->
        val modeName = prefs[Keys.MODE]
        val mode = BridgeMode.entries.firstOrNull { it.name == modeName } ?: BridgeMode.WIFI_DIRECT
        ProxyConfig(
            mode = mode,
            httpPort = (prefs[Keys.HTTP_PORT] ?: 8080).coerceIn(1024, 65535),
            socksEnabled = prefs[Keys.SOCKS_ENABLED] ?: true,
            socksPort = (prefs[Keys.SOCKS_PORT] ?: 1080).coerceIn(1024, 65535),
            killSwitchEnabled = prefs[Keys.KILL_SWITCH] ?: false,
            authEnabled = prefs[Keys.AUTH_ENABLED] ?: false,
            authUsername = prefs[Keys.AUTH_USERNAME] ?: "",
            authPassword = prefs[Keys.AUTH_PASSWORD] ?: "",
            customWifiEnabled = prefs[Keys.CUSTOM_WIFI_ENABLED] ?: false,
            customWifiName = prefs[Keys.CUSTOM_WIFI_NAME] ?: "",
            customWifiPassword = prefs[Keys.CUSTOM_WIFI_PASSWORD] ?: "",
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
        )
    }

    suspend fun saveConfig(config: ProxyConfig) {
        context.bridgeDataStore.edit { prefs ->
            prefs[Keys.MODE] = config.mode.name
            prefs[Keys.HTTP_PORT] = config.httpPort.coerceIn(1024, 65535)
            prefs[Keys.SOCKS_ENABLED] = config.socksEnabled
            prefs[Keys.SOCKS_PORT] = config.socksPort.coerceIn(1024, 65535)
            prefs[Keys.KILL_SWITCH] = config.killSwitchEnabled
            prefs[Keys.AUTH_ENABLED] = config.authEnabled
            prefs[Keys.AUTH_USERNAME] = config.authUsername.trim()
            prefs[Keys.AUTH_PASSWORD] = config.authPassword
            prefs[Keys.CUSTOM_WIFI_ENABLED] = config.customWifiEnabled
            prefs[Keys.CUSTOM_WIFI_NAME] = config.customWifiName.trim()
            prefs[Keys.CUSTOM_WIFI_PASSWORD] = config.customWifiPassword
            prefs[Keys.DARK_THEME] = config.darkTheme
        }
    }

    suspend fun setMode(mode: BridgeMode) {
        context.bridgeDataStore.edit { prefs ->
            prefs[Keys.MODE] = mode.name
        }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.bridgeDataStore.edit { prefs ->
            prefs[Keys.DARK_THEME] = enabled
        }
    }
}
