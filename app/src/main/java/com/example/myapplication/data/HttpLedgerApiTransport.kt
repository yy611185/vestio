package com.example.myapplication.data

import com.example.myapplication.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

class LedgerHttpException(val status: Int, detail: String) : IOException(detail)

class HttpLedgerApiTransport(address: String, private val token: String? = null) : LedgerApiTransport {
    private val base = serverAddress(address)

    override fun request(method: String, path: String, body: JSONObject?): ByteArray {
        require(path.startsWith("${LedgerPaths.ROOT}/"))
        val connection = URI("$base$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8_000
            connection.readTimeout = 90_000
            connection.instanceFollowRedirects = false
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                // Buffered request bodies let HttpURLConnection expose 401 response details.
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val response = connection.errorStream?.use { it.readBytes().decodeToString() }
                throw LedgerHttpException(status, errorDetail(response) ?: "服务器返回 HTTP $status")
            }
            return if (status == 204) ByteArray(0) else connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun errorDetail(body: String?): String? {
        val detail = body?.let { runCatching { JSONObject(it).opt("detail") }.getOrNull() }
        return when (detail) {
            is String -> detail.takeIf { it.isNotBlank() }
            is JSONArray -> (0 until detail.length()).mapNotNull { index ->
                val item = detail.optJSONObject(index) ?: return@mapNotNull null
                val location = item.optJSONArray("loc")?.let { fields ->
                    (0 until fields.length()).map { fields.get(it).toString() }.drop(1).joinToString(".")
                }.orEmpty()
                val message = item.optString("msg")
                if (location.isEmpty()) message else "$location：$message"
            }.joinToString("\n").takeIf { it.isNotBlank() }
            else -> null
        }
    }

    companion object {
        const val EMULATOR_ADDRESS = "http://10.0.2.2:8000"

        fun serverAddress(input: String): String {
            val address = input.trim().trimEnd('/')
            val uri = runCatching { URI(address) }.getOrNull()
            require(uri != null && uri.host != null && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null &&
                (uri.scheme == "https" || uri.scheme == "http") && uri.port != 0 && uri.port in -1..65535 && uri.rawPath.isNullOrEmpty()) {
                "请输入有效的服务器地址，例如 https://ledger.example.com"
            }
            require(uri.scheme == "https" || BuildConfig.DEBUG && uri.host in setOf("10.0.2.2", "127.0.0.1", "localhost")) {
                "远程服务器地址须使用 HTTPS"
            }
            return address
        }
    }
}
