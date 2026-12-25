package com.lyd.notes

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val alias = "lyd-notes-session"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    var address: String
        get() = prefs.getString("address", "").orEmpty()
        set(value) { prefs.edit().putString("address", value).apply() }

    var localFolder: String?
        get() = prefs.getString("local_folder", null)
        set(value) { prefs.edit().putString("local_folder", value).apply() }

    fun storageScope(): String? = localFolder?.let { "folder:$it" } ?: token()?.let { "$address:$it" }

    fun token(): String? = runCatching {
        val blob = prefs.getString("encrypted_token", null) ?: return@runCatching null
        open(blob, address)
    }.getOrNull()

    fun save(address: String, token: String) {
        val blob = seal(token, address)
        check(prefs.edit().putString("address", address).putString("encrypted_token", blob).commit()) {
            "Could not save the session on this device."
        }
    }
    internal fun seal(value: String, aad: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
    internal fun open(blob: String, aad: String): String {
        val (iv, ciphertext) = blob.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }
    fun clearToken() { prefs.edit().remove("encrypted_token").apply() }
    fun disconnect() { prefs.edit().clear().apply() }
}
