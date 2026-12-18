package com.example.myapplication.data

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

fun versionCodeOf(name: String): Int? {
    if (!name.matches(Regex("v?[0-9]{1,6}[.][0-9]{1,2}[.][0-9]{1,2}"))) return null
    val (major, minor, patch) = name.removePrefix("v").split(".").map { it.toLong() }
    return (major * 10000 + minor * 100 + patch).takeIf { it <= 2100000000 }?.toInt()
}

fun parseReleases(data: JSONObject): AppReleasesResponse {
    fun parse(row: JSONObject): AppReleaseInfo = with(row) {
        val version = getString("version")
        val code = requireNotNull(versionCodeOf(version))
        require(optInt("version_code", code) == code)
        AppReleaseInfo(version, code, getString("released_at"), getString("notes"),
            if (isNull("min_supported_version_code")) versionCodeOf(optString("min_supported_version"))
            else getInt("min_supported_version_code"), optBoolean("force_update"),
            optBoolean("apk_available"), optLong("apk_size", 0), optString("apk_sha256", ""))
    }
    val history = data.getJSONArray("history")
    return AppReleasesResponse(data.getString("server_version"), data.optJSONObject("latest")?.let(::parse),
        List(history.length()) { parse(history.getJSONObject(it)) })
}

internal fun saveVerified(input: InputStream, file: File, expected: String, total: Long, progress: (Long, Long) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var received = 0L
    try {
        file.outputStream().use { out ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
                out.write(buffer, 0, count)
                received += count
                progress(received, total)
            }
        }
        val actual = hash.digest().joinToString("") { "%02x".format(it) }
        check(received > 0 && (total < 0 || total == received) && actual.equals(expected, true)) {
            "安装包 SHA-256 或长度校验失败，请重新下载"
        }
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}
