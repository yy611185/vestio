package com.example.myapplication

import com.example.myapplication.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AppUpdateTest {
    @Test fun mappings() {
        assertEquals(10001, versionCodeOf("v1.0.1"))
        assertEquals(10100, versionCodeOf("1.1.0"))
        listOf("v1.100.0", "v1.0.100", "../1.0.0", "1.0", "v999999.0.0").forEach {
            assertNull(versionCodeOf(it))
        }
    }

    @Test fun policy() {
        val row = JSONObject("""{"version":"v1.1.0","released_at":"2026-12-18","notes":"说明","min_supported_version_code":10002}""")
        val data = JSONObject("""{"server_version":"dev","history":[$row],"latest":$row}""")
        val result = parseReleases(data)
        val latest = result.latest!!
        assertEquals(result.history.single(), latest)
        assertTrue(latest.newer(10002))
        assertTrue(latest.required(10001))
        assertFalse(latest.required(10002))
        assertTrue(latest.copy(forceUpdate = true).required(10002))
        assertFalse(latest.copy(forceUpdate = true).required(10100))
        assertNull(parseReleases(data.put("latest", JSONObject.NULL)).latest)
        assertThrows(IllegalArgumentException::class.java) {
            parseReleases(data.put("latest", row.put("version_code", 1)))
        }
    }

    @Test fun verifiedStream() {
        val file = File.createTempFile("update", ".apk")
        val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        var count = 0L
        fun save(hash: String, length: Long) = saveVerified("abc".byteInputStream(), file, hash, length) { n, _ -> count = n }
        try {
            save(sha, 3)
            assertEquals(3L, count)
            assertEquals("abc", file.readText())
            assertThrows(IllegalStateException::class.java) { save("bad", 3) }
            assertFalse(file.exists())
            assertThrows(IllegalStateException::class.java) { save(sha, 4) }
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }
}
