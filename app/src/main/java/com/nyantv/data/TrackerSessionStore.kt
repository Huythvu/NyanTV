package com.nyantv.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One authenticated record per tracker, so rotated tokens and their issuer change together. */
internal class TrackerSessionStore(
    private val prefs: SharedPreferences,
    private val provider: String,
    private val legacyKey: String,
) {
    class Session(val access: String, val refresh: String?, val origin: String?)

    private val alias = "nyantv.$provider.session.v1"
    private val record = "session_v1"

    private fun key(): SecretKey = synchronized(TrackerSessionStore::class.java) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private fun decrypt(encoded: String): Session {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val data = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        return Session(data.getString("access"), data.optString("refresh").ifBlank { null },
            data.optString("origin").ifBlank { null })
    }

    fun read(): Session? {
        prefs.getString(record, null)?.let { return runCatching { decrypt(it) }.getOrNull() }
        val legacy = prefs.getString(legacyKey, null) ?: return null
        val session = Session(legacy, prefs.getString("refresh_token", null), null)
        // If a device keystore is temporarily unavailable, leave the original session intact.
        runCatching { save(session) }
        return session
    }

    private fun editor() = prefs.edit().remove(legacyKey).remove("refresh_token")
        .remove("code_verifier").remove("pair_origin")

    fun save(session: Session) {
        val data = JSONObject().put("access", session.access).put("refresh", session.refresh)
            .put("origin", session.origin).toString().toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(data), Base64.NO_WRAP)
        check(decrypt(encoded).access == session.access)
        editor().putString(record, encoded).apply()
    }

    fun clear() = editor().remove(record).apply()
}
