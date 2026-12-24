package com.hdhr.nibs.data.bridge

import java.net.URI

object BridgeUrlValidator {
    fun validate(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter your VPS HTTPS server URL."))
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid server URL format."))
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Server URL must start with https://."))
        }
        if (uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Server URL must include a host name."))
        }
        if (uri.userInfo != null) {
            return Result.failure(IllegalArgumentException("Server URL must not embed credentials."))
        }
        return Result.success(trimmed.trimEnd('/'))
    }
}
