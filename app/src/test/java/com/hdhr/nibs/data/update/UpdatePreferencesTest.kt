package com.hdhr.nibs.data.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePreferencesTest {

    @Test
    fun `defaults to unprompted and disabled`() {
        val prefs = DefaultUpdatePreferences(InMemoryUpdateStore())
        assertFalse(prefs.state.value.hasPromptedOnFirstLaunch)
        assertFalse(prefs.state.value.enabled)
    }

    @Test
    fun `setChoice persists opt-in or opt-out and marks prompted`() {
        val store = InMemoryUpdateStore()
        val prefs = DefaultUpdatePreferences(store)

        prefs.setChoice(enabled = false)
        assertTrue(prefs.state.value.hasPromptedOnFirstLaunch)
        assertFalse(prefs.state.value.enabled)

        val reloadedOff = DefaultUpdatePreferences(store)
        assertTrue(reloadedOff.state.value.hasPromptedOnFirstLaunch)
        assertFalse(reloadedOff.state.value.enabled)

        reloadedOff.setChoice(enabled = true)
        val reloadedOn = DefaultUpdatePreferences(store)
        assertTrue(reloadedOn.state.value.hasPromptedOnFirstLaunch)
        assertTrue(reloadedOn.state.value.enabled)
    }
}

private class InMemoryUpdateStore : UpdateStore {
    private val map = mutableMapOf<String, Boolean>()
    override fun getBoolean(key: String, default: Boolean): Boolean = map[key] ?: default
    override fun saveChoice(prompted: Boolean, enabled: Boolean) {
        map["prompted"] = prompted
        map["enabled"] = enabled
    }
}
