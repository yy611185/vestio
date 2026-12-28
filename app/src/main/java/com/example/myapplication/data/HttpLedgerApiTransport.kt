package com.example.myapplication.data

import com.example.myapplication.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

class LedgerHttpException(
    val status: Int,
    detail: String,
    val rawBody: String? = null
) : IOException(detail)

class HttpLedgerApiTransport(address: String, private val token: String? = null) : LedgerApiTransport {
    internal val base = serverAddress(address)

    override fun downloadApk(version: String, targetFile: java.io.File, expectedSha256: String, onProgress: (Long, Long) -> Unit) {
        require(versionCodeOf(version) != null) { "无效的版本号" }
        val connection = URI("$base${LedgerPaths.ROOT}/app/releases/$version/apk")
            .toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 300000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Authorization", "Bearer ${requireNotNull(token)}")
            val status = connection.responseCode
            if (status != 200) {
                val response = connection.errorStream?.use { it.readBytes().decodeToString() }
                throw LedgerHttpException(status, errorDetail(response) ?: "安装包下载失败（HTTP $status）", response)
            }
            connection.inputStream.use {
                saveVerified(it, targetFile, expectedSha256, connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1, onProgress)
            }
        } finally {
            connection.disconnect()
        }
    }

    override fun request(method: String, path: String, body: JSONObject?): ByteArray {
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        return execute(method, path, bytes?.let { "application/json; charset=UTF-8" }, bytes)
    }

    override fun multipart(
        path: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        contentType: String,
        fileBytes: ByteArray
    ): ByteArray {
        val boundary = "----VestioBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val safeName = fileName.substringBefore('\r').substringBefore('\n').replace("\"", "").ifBlank { "import.xlsx" }
        val payload = ByteArrayOutputStream().apply {
            fields.forEach { (key, value) ->
                write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                write("Content-Disposition: form-data; name=\"$key\"\r\n\r\n".toByteArray(Charsets.UTF_8))
                write(value.toByteArray(Charsets.UTF_8))
                write("\r\n".toByteArray(Charsets.UTF_8))
            }
            write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Disposition: form-data; name=\"$fileField\"; filename=\"$safeName\"\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Type: $contentType\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(fileBytes)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()
        return execute("POST", path, "multipart/form-data; boundary=$boundary", payload)
    }

    private fun execute(method: String, path: String, contentType: String?, bodyBytes: ByteArray?): ByteArray {
        require(path.startsWith("${LedgerPaths.ROOT}/"))
        val connection = URI("$base$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8_000
            connection.readTimeout = 90_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (bodyBytes != null) {
                connection.doOutput = true
                if (contentType != null) connection.setRequestProperty("Content-Type", contentType)
                // Buffered request bodies let HttpURLConnection expose 401 response details.
                connection.outputStream.use { it.write(bodyBytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val response = connection.errorStream?.use { it.readBytes().decodeToString() }
                throw LedgerHttpException(status, errorDetail(response) ?: "服务器返回 HTTP $status", response)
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
            is JSONObject -> if (detail.has("summary") && detail.has("rows")) "预检未通过，请核对下方校验结果" else null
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
        private val USER_AGENT = "Vestio-Android/${BuildConfig.VERSION_NAME} (Android ${android.os.Build.VERSION.RELEASE})"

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
