package com.hdhr.nibs.data.update

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UpdatePrefsState(
    val hasPromptedOnFirstLaunch: Boolean = false,
    val enabled: Boolean = false,
)

interface UpdateStore {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun saveChoice(prompted: Boolean, enabled: Boolean)
}

interface UpdatePreferences {
    val state: StateFlow<UpdatePrefsState>
    fun setChoice(enabled: Boolean)
}

class DefaultUpdatePreferences(
    private val store: UpdateStore,
) : UpdatePreferences {

    private val _state = MutableStateFlow(
        UpdatePrefsState(
            hasPromptedOnFirstLaunch = store.getBoolean(KEY_PROMPTED, false),
            enabled = store.getBoolean(KEY_ENABLED, false),
        ),
    )
    override val state: StateFlow<UpdatePrefsState> = _state.asStateFlow()

    override fun setChoice(enabled: Boolean) {
        store.saveChoice(prompted = true, enabled = enabled)
        _state.value = UpdatePrefsState(
            hasPromptedOnFirstLaunch = true,
            enabled = enabled,
        )
    }

    companion object {
        private const val PREFS_NAME = "nibs_update_prefs"
        private const val KEY_PROMPTED = "prompted"
        private const val KEY_ENABLED = "enabled"

        fun create(context: Context): DefaultUpdatePreferences {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val store = object : UpdateStore {
                override fun getBoolean(key: String, default: Boolean): Boolean =
                    prefs.getBoolean(key, default)

                override fun saveChoice(prompted: Boolean, enabled: Boolean) {
                    prefs.edit()
                        .putBoolean(KEY_PROMPTED, prompted)
                        .putBoolean(KEY_ENABLED, enabled)
                        .apply()
                }
            }
            return DefaultUpdatePreferences(store)
        }
    }
}
