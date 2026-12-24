package com.hdhr.nibs.data.bridge

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BridgeConfig(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val ingestToken: String = "",
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && ingestToken.isNotBlank()
}

interface KeyValueStore {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getString(key: String): String?
    fun putBoolean(key: String, value: Boolean)
    fun putString(key: String, value: String)
    fun remove(key: String)
}

interface BridgePreferences {
    val config: StateFlow<BridgeConfig>
    fun save(enabled: Boolean, serverUrl: String, ingestToken: String)
}

class DefaultBridgePreferences(
    private val store: KeyValueStore,
    private val cipher: SecretCipher,
) : BridgePreferences {

    private val _config = MutableStateFlow(loadConfig())
    override val config: StateFlow<BridgeConfig> = _config.asStateFlow()

    override fun save(enabled: Boolean, serverUrl: String, ingestToken: String) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanToken = ingestToken.trim()
        store.putBoolean(KEY_ENABLED, enabled)
        store.putString(KEY_SERVER_URL, cleanUrl)
        if (cleanToken.isEmpty()) {
            store.remove(KEY_INGEST_TOKEN_ENC)
        } else {
            store.putString(KEY_INGEST_TOKEN_ENC, cipher.encrypt(cleanToken))
        }
        _config.value = BridgeConfig(
            enabled = enabled,
            serverUrl = cleanUrl,
            ingestToken = cleanToken,
        )
    }

    private fun loadConfig(): BridgeConfig {
        val enabled = store.getBoolean(KEY_ENABLED, false)
        val serverUrl = store.getString(KEY_SERVER_URL).orEmpty()
        val encrypted = store.getString(KEY_INGEST_TOKEN_ENC)
        if (encrypted.isNullOrEmpty()) {
            return BridgeConfig(enabled = false, serverUrl = serverUrl, ingestToken = "")
        }
        val decrypted = cipher.decrypt(encrypted)
        if (decrypted.isNullOrEmpty()) {
            // Corrupt or invalidated Keystore entry: safely disable forwarding without crashing launch.
            store.putBoolean(KEY_ENABLED, false)
            store.remove(KEY_INGEST_TOKEN_ENC)
            return BridgeConfig(enabled = false, serverUrl = serverUrl, ingestToken = "")
        }
        return BridgeConfig(
            enabled = enabled,
            serverUrl = serverUrl,
            ingestToken = decrypted,
        )
    }

    companion object {
        private const val PREFS_NAME = "nibs_bridge_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_INGEST_TOKEN_ENC = "ingest_token_enc"

        fun create(context: Context): DefaultBridgePreferences {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val store = object : KeyValueStore {
                override fun getBoolean(key: String, default: Boolean): Boolean =
                    prefs.getBoolean(key, default)
                override fun getString(key: String): String? = prefs.getString(key, null)
                override fun putBoolean(key: String, value: Boolean) {
                    prefs.edit().putBoolean(key, value).apply()
                }
                override fun putString(key: String, value: String) {
                    prefs.edit().putString(key, value).apply()
                }
                override fun remove(key: String) {
                    prefs.edit().remove(key).apply()
                }
            }
            return DefaultBridgePreferences(store, KeystoreSecretCipher())
        }
    }
}
