package com.example.myapplication.ui

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A session is valid only for its original server. Never persist a plaintext fallback. */
internal object SessionVault {
    private const val alias = "vestio.session.v1"
    private const val transformation = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(spec)
        }.generateKey()
    }

    fun seal(value: String, server: String): String? = runCatching {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(server.toByteArray())
        require(cipher.iv.size == 12)
        Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }.getOrNull()

    fun load(prefs: SharedPreferences, server: String): String? {
        val legacy = prefs.getString("token", null)
        if (legacy != null) {
            val sealed = seal(legacy, server)
            prefs.edit().remove("token").putString("sealed_session", sealed).apply()
            return legacy.takeIf { sealed != null }
        }
        val saved = prefs.getString("sealed_session", null) ?: return null
        return runCatching {
            val data = Base64.decode(saved, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
            cipher.updateAAD(server.toByteArray())
            cipher.doFinal(data, 12, data.size - 12).decodeToString()
        }.onFailure { prefs.edit().remove("sealed_session").apply() }.getOrNull()
    }
}
