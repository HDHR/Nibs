package com.hdhr.nibs.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val htmlUrl: String,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

interface UpdateChecker {
    suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult
}

class GitHubUpdateChecker : UpdateChecker {

    override suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            val conn = try {
                (URL(LATEST_RELEASE_API_URL).openConnection() as? HttpsURLConnection)
                    ?: return@withContext UpdateCheckResult.Error("HTTPS connection required")
            } catch (e: IOException) {
                return@withContext UpdateCheckResult.Error("Could not connect to GitHub")
            }

            try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MILLIS
                conn.readTimeout = TIMEOUT_MILLIS
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "Nibs-Android/$currentVersion")

                when (val code = conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            val sb = StringBuilder()
                            val chunk = CharArray(4096)
                            while (true) {
                                val read = reader.read(chunk)
                                if (read == -1) break
                                if (sb.length + read > MAX_RESPONSE_CHARS) {
                                    return@withContext UpdateCheckResult.Error("Unexpected response size")
                                }
                                sb.append(chunk, 0, read)
                            }
                            sb.toString()
                        }
                        parseReleaseJson(body, currentVersion)
                    }
                    404 -> UpdateCheckResult.Error("No public release found yet")
                    403, 429 -> UpdateCheckResult.Error("GitHub rate limit reached; try again later")
                    else -> UpdateCheckResult.Error("Update check failed (HTTP $code)")
                }
            } catch (e: IOException) {
                UpdateCheckResult.Error("Could not check for updates")
            } catch (e: SecurityException) {
                UpdateCheckResult.Error("Network blocked")
            } finally {
                conn.disconnect()
            }
        }

    companion object {
        const val RELEASES_PAGE_URL = "https://github.com/HDHR/Nibs/releases"
        private const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/HDHR/Nibs/releases/latest"
        private const val ALLOWED_HOST = "github.com"
        private const val ALLOWED_PATH_PREFIX = "/HDHR/Nibs/releases"
        private const val TIMEOUT_MILLIS = 10_000
        private const val MAX_RESPONSE_CHARS = 64 * 1024
        private val SEMVER_REGEX = Regex("""^v?(\d+)\.(\d+)\.(\d+)$""")

        internal fun isNewerVersion(latestTag: String, currentVersion: String): Boolean {
            val latest = parseSemver(latestTag) ?: return false
            val current = parseSemver(currentVersion) ?: return false
            for (i in 0..2) {
                if (latest[i] > current[i]) return true
                if (latest[i] < current[i]) return false
            }
            return false
        }

        private fun parseSemver(raw: String): IntArray? {
            val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
            return intArrayOf(
                match.groupValues[1].toIntOrNull() ?: return null,
                match.groupValues[2].toIntOrNull() ?: return null,
                match.groupValues[3].toIntOrNull() ?: return null,
            )
        }

        internal fun isAllowedReleaseUrl(url: String): Boolean {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (!uri.host.equals(ALLOWED_HOST, ignoreCase = true)) return false
            if (uri.userInfo != null) return false
            val path = uri.path ?: return false
            return path == ALLOWED_PATH_PREFIX || path.startsWith("$ALLOWED_PATH_PREFIX/")
        }

        internal fun parseReleaseJson(jsonBody: String, currentVersion: String): UpdateCheckResult {
            val fields = extractTopLevelStringFields(jsonBody, setOf("tag_name", "html_url"))
                ?: return UpdateCheckResult.Error("Invalid response from GitHub")
            val tagName = fields["tag_name"]?.trim().orEmpty()
            val htmlUrl = fields["html_url"]?.trim().orEmpty()
            if (tagName.isEmpty() || !isAllowedReleaseUrl(htmlUrl)) {
                return UpdateCheckResult.Error("Invalid release link from GitHub")
            }
            return if (isNewerVersion(tagName, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(
                    ReleaseInfo(
                        tagName = tagName,
                        versionName = tagName.removePrefix("v").removePrefix("V"),
                        htmlUrl = htmlUrl,
                    ),
                )
            } else {
                UpdateCheckResult.UpToDate(currentVersion)
            }
        }

        /** Extracts selected top-level string fields without org.json so JVM unit tests use the real parser. */
        private fun extractTopLevelStringFields(
            json: String,
            keys: Set<String>,
        ): Map<String, String>? {
            var i = 0
            val n = json.length
            fun skipWs() {
                while (i < n && json[i].isWhitespace()) i++
            }
            fun readString(): String? {
                if (i >= n || json[i] != '"') return null
                i++
                val sb = StringBuilder()
                while (i < n) {
                    val c = json[i++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (i >= n) return null
                            when (val esc = json[i++]) {
                                '"', '\\', '/' -> sb.append(esc)
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 > n) return null
                                    val hex = json.substring(i, i + 4)
                                    val code = hex.toIntOrNull(16) ?: return null
                                    sb.append(code.toChar())
                                    i += 4
                                }
                                else -> return null
                            }
                        }
                        else -> sb.append(c)
                    }
                }
                return null
            }
            fun skipValue(): Boolean {
                skipWs()
                if (i >= n) return false
                return when (json[i]) {
                    '"' -> readString() != null
                    '{' -> {
                        var depth = 0
                        while (i < n) {
                            when (json[i]) {
                                '"' -> if (readString() == null) return false
                                '{' -> {
                                    depth++
                                    i++
                                }
                                '}' -> {
                                    depth--
                                    i++
                                    if (depth == 0) return true
                                }
                                else -> i++
                            }
                        }
                        false
                    }
                    '[' -> {
                        var depth = 0
                        while (i < n) {
                            when (json[i]) {
                                '"' -> if (readString() == null) return false
                                '[' -> {
                                    depth++
                                    i++
                                }
                                ']' -> {
                                    depth--
                                    i++
                                    if (depth == 0) return true
                                }
                                else -> i++
                            }
                        }
                        false
                    }
                    else -> {
                        while (i < n && json[i] != ',' && json[i] != '}' && !json[i].isWhitespace()) i++
                        true
                    }
                }
            }

            skipWs()
            if (i >= n || json[i] != '{') return null
            i++
            val result = mutableMapOf<String, String>()
            while (true) {
                skipWs()
                if (i >= n) return null
                if (json[i] == '}') return result
                val key = readString() ?: return null
                skipWs()
                if (i >= n || json[i] != ':') return null
                i++
                skipWs()
                if (key in keys && i < n && json[i] == '"') {
                    result[key] = readString() ?: return null
                } else {
                    if (!skipValue()) return null
                }
                skipWs()
                if (i >= n) return null
                when (json[i]) {
                    ',' -> i++
                    '}' -> return result
                    else -> return null
                }
            }
        }
    }
}
