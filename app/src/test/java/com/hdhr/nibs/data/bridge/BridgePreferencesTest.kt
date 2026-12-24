package com.hdhr.nibs.data.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgePreferencesTest {

    @Test
    fun `defaults to disabled with empty fields`() {
        val prefs = DefaultBridgePreferences(InMemoryKeyValueStore(), FakeCipher())
        assertFalse(prefs.config.value.enabled)
        assertEquals("", prefs.config.value.serverUrl)
        assertEquals("", prefs.config.value.ingestToken)
        assertFalse(prefs.config.value.isConfigured)
    }

    @Test
    fun `encrypts token on save and decrypts on reload`() {
        val store = InMemoryKeyValueStore()
        val cipher = FakeCipher()
        val prefs = DefaultBridgePreferences(store, cipher)

        prefs.save(
            enabled = true,
            serverUrl = "https://nibs.example.com",
            ingestToken = "my-secret-token-1234",
        )

        assertTrue(prefs.config.value.enabled)
        assertTrue(prefs.config.value.isConfigured)
        assertEquals("enc:my-secret-token-1234", store.getString("ingest_token_enc"))

        val reloaded = DefaultBridgePreferences(store, cipher)
        assertTrue(reloaded.config.value.enabled)
        assertEquals("https://nibs.example.com", reloaded.config.value.serverUrl)
        assertEquals("my-secret-token-1234", reloaded.config.value.ingestToken)
    }

    @Test
    fun `corrupt keystore decryption safely resets token without crashing`() {
        val store = InMemoryKeyValueStore()
        store.putBoolean("enabled", true)
        store.putString("server_url", "https://nibs.example.com")
        store.putString("ingest_token_enc", "corrupt-data")

        val prefs = DefaultBridgePreferences(store, FailingCipher())
        assertFalse(prefs.config.value.enabled)
        assertEquals("", prefs.config.value.ingestToken)
        assertFalse(prefs.config.value.isConfigured)
    }
}

private class InMemoryKeyValueStore : KeyValueStore {
    private val map = mutableMapOf<String, Any>()
    override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
    override fun getString(key: String): String? = map[key] as? String
    override fun putBoolean(key: String, value: Boolean) {
        map[key] = value
    }
    override fun putString(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

private class FakeCipher : SecretCipher {
    override fun encrypt(plaintext: String): String = "enc:$plaintext"
    override fun decrypt(ciphertext: String): String? = ciphertext.removePrefix("enc:")
}

private class FailingCipher : SecretCipher {
    override fun encrypt(plaintext: String): String = ""
    override fun decrypt(ciphertext: String): String? = null
}
