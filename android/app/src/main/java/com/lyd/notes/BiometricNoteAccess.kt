package com.lyd.notes

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A random server-side unlock credential, never the account password, is encrypted
 * under an Android Keystore key requiring a strong biometric for each use. */
internal class BiometricNoteAccess(private val context: Context) {
    private val prefs = context.getSharedPreferences("note_biometric", Context.MODE_PRIVATE)
    private val sessions = SessionStore(context)
    private fun alias(id: String): String? {
        val token = sessions.token() ?: return null
        val input = "${sessions.address}:$token:$id"
        return "lyd-note-bio-" + MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun supported(): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        if (Build.VERSION.SDK_INT >= 30) return context.getSystemService(BiometricManager::class.java)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        if (Build.VERSION.SDK_INT >= 29) return context.getSystemService(BiometricManager::class.java)
            .canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        return context.packageManager.hasSystemFeature("android.hardware.fingerprint")
    }
    fun has(id: String) = supported() && alias(id)?.let { prefs.contains(it) } == true
    fun newCredential(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @RequiresApi(28)
    private fun prompt(cipher: Cipher, title: String, success: (Cipher) -> Unit, failure: (String) -> Unit) {
        val executor = context.mainExecutor
        BiometricPrompt.Builder(context).setTitle(title)
            .setNegativeButton("Use password", executor) { _, _ -> failure("Biometric prompt cancelled.") }
            .build().authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val authenticated = result.cryptoObject?.cipher
                        if (authenticated == null) failure("Biometric key unavailable.")
                        else try { success(authenticated) } catch (_: Exception) { failure("Biometric key unavailable.") }
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { failure(errString.toString()) }
                })
    }

    fun enroll(id: String, credential: String, success: () -> Unit, failure: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { failure("Biometrics require Android 9 or later."); return }
        val alias = alias(id) ?: return
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyStore.deleteEntry(alias)
            prefs.edit().remove(alias).apply()
            val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            else builder.setUserAuthenticationValidityDurationSeconds(-1)
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(builder.build())
            }.generateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE,key); updateAAD(alias.toByteArray())
            }
            prompt(cipher,"Enable biometric note unlock", { authenticated ->
                val bytes = authenticated.doFinal(credential.toByteArray())
                if (alias(id) != alias) { failure("Account changed."); return@prompt }
                prefs.edit().putString(alias,Base64.encodeToString(authenticated.iv,Base64.NO_WRAP)+":"+
                    Base64.encodeToString(bytes,Base64.NO_WRAP)).commit()
                success()
            },failure)
        } catch (_: Exception) { failure("Unable to enable biometric unlock. Use your password.") }
    }

    fun unlock(id: String, success: (String) -> Unit, failure: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { failure("Biometrics unavailable."); return }
        val alias = alias(id) ?: return
        try {
            val value = prefs.getString(alias,null) ?: error("No biometric key")
            val (iv, data) = value.split(":",limit=2)
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = keyStore.getKey(alias,null) as SecretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP))); updateAAD(alias.toByteArray())
            }
            prompt(cipher,"Unlock protected note", { authenticated ->
                if (alias(id) != alias) { failure("Account changed."); return@prompt }
                success(authenticated.doFinal(Base64.decode(data,Base64.NO_WRAP)).toString(Charsets.UTF_8))
            },failure)
        } catch (_: Exception) { failure("Biometric key changed. Unlock with your password and enable again.") }
    }

    fun clear() {
        runCatching {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keys.aliases().toList().filter { it.startsWith("lyd-note-bio-") }.forEach(keys::deleteEntry)
        }
        prefs.edit().clear().apply()
    }
}
