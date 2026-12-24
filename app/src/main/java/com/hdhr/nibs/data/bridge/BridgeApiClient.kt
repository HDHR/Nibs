package com.hdhr.nibs.data.bridge

import com.hdhr.nibs.data.db.PendingForwardEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

sealed interface SendResult {
    data object Success : SendResult
    data class RetryableError(val message: String) : SendResult
    data class RejectedError(val message: String) : SendResult
    data class PermanentError(val message: String) : SendResult
}

interface BridgeApiClient {
    suspend fun sendTransaction(config: BridgeConfig, item: PendingForwardEntity): SendResult
    suspend fun sendTest(config: BridgeConfig): SendResult
}

class HttpBridgeApiClient : BridgeApiClient {

    override suspend fun sendTransaction(
        config: BridgeConfig,
        item: PendingForwardEntity,
    ): SendResult {
        val body = JSONObject()
            .put("idempotencyKey", item.idempotencyKey)
            .put("merchant", sanitizeMerchant(item.merchant))
            .put("amountIdr", item.amountIdr)
            .put("postedAtMillis", item.postedAtMillis)
            .put("localDate", item.localDate)
            .toString()
        return post(config, "/api/v1/transactions", body)
    }

    override suspend fun sendTest(config: BridgeConfig): SendResult =
        post(config, "/api/v1/test", "{}")

    private suspend fun post(
        config: BridgeConfig,
        path: String,
        jsonBody: String,
    ): SendResult = withContext(Dispatchers.IO) {
        val validatedUrl = BridgeUrlValidator.validate(config.serverUrl).getOrElse {
            return@withContext SendResult.PermanentError(it.message ?: "Invalid server URL")
        }
        if (config.ingestToken.contains('\r') || config.ingestToken.contains('\n')) {
            return@withContext SendResult.PermanentError("Invalid ingest token")
        }
        val endpoint = "$validatedUrl$path"
        val conn = try {
            (URL(endpoint).openConnection() as? HttpsURLConnection)
                ?: return@withContext SendResult.PermanentError("HTTPS connection required")
        } catch (e: IOException) {
            return@withContext SendResult.RetryableError("Connection failed")
        } catch (e: IllegalArgumentException) {
            return@withContext SendResult.PermanentError("Invalid server URL")
        }

        try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.connectTimeout = TIMEOUT_MILLIS
            conn.readTimeout = TIMEOUT_MILLIS
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer ${config.ingestToken}")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")

            conn.outputStream.use { out ->
                out.write(jsonBody.toByteArray(Charsets.UTF_8))
            }

            classifyResponseCode(conn.responseCode)
        } catch (e: IOException) {
            SendResult.RetryableError("Network error")
        } catch (e: IllegalArgumentException) {
            SendResult.PermanentError("Invalid request")
        } catch (e: SecurityException) {
            SendResult.PermanentError("Network blocked")
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 10_000
        private const val MAX_MERCHANT_CODE_POINTS = 200

        internal fun classifyResponseCode(code: Int): SendResult = when {
            code in 200..299 -> SendResult.Success
            code == 400 || code == 413 || code == 422 -> SendResult.RejectedError("HTTP $code")
            code in 300..399 || code == 401 || code == 403 || code == 404 || code == 405 ->
                SendResult.PermanentError("HTTP $code")
            else -> SendResult.RetryableError("HTTP $code")
        }

        internal fun sanitizeMerchant(merchant: String): String {
            val trimmed = merchant.trim()
            if (trimmed.codePointCount(0, trimmed.length) <= MAX_MERCHANT_CODE_POINTS) {
                return trimmed
            }
            val endIndex = trimmed.offsetByCodePoints(0, MAX_MERCHANT_CODE_POINTS)
            return trimmed.substring(0, endIndex)
        }
    }
}
