package com.hdhr.nibs.data.prefs

import android.content.Context
import com.hdhr.nibs.data.format.CopyFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface CopyPreferences {
    val copyFormat: StateFlow<CopyFormat>
    fun setCopyFormat(format: CopyFormat)
}

class SharedPrefsCopyPreferences(context: Context) : CopyPreferences {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _copyFormat = MutableStateFlow(readStoredFormat())
    override val copyFormat: StateFlow<CopyFormat> = _copyFormat.asStateFlow()

    override fun setCopyFormat(format: CopyFormat) {
        prefs.edit().putString(KEY_COPY_FORMAT, format.name).apply()
        _copyFormat.value = format
    }

    private fun readStoredFormat(): CopyFormat {
        val raw = prefs.getString(KEY_COPY_FORMAT, CopyFormat.WITH_RP.name)
        return CopyFormat.entries.firstOrNull { it.name == raw } ?: CopyFormat.WITH_RP
    }

    companion object {
        private const val PREFS_NAME = "nibs_prefs"
        private const val KEY_COPY_FORMAT = "copy_format"
    }
}
