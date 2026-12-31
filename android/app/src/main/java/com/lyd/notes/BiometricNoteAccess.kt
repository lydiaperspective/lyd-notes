package com.lyd.notes

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A random server-side unlock credential, never the account password, is encrypted
 * under an Android Keystore key requiring a strong biometric for each use. */
internal class BiometricNoteAccess(private val context: Context) {
    private val prefs = context.getSharedPreferences("note_biometric", Context.MODE_PRIVATE)
    private val sessions = SessionStore(context)
    private fun scope(id: String): String? {
        val token = sessions.token() ?: return null
        val input = "${sessions.address}:$token:$id"
        return "lyd-note-bio-" + MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun randomHex(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun supported(): Boolean = runCatching {
        when {
            Build.VERSION.SDK_INT >= 30 -> context.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
            Build.VERSION.SDK_INT >= 29 -> context.getSystemService(BiometricManager::class.java)
                ?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            Build.VERSION.SDK_INT >= 28 -> context.packageManager.hasSystemFeature("android.hardware.fingerprint")
            else -> false
        }
    }.getOrDefault(false)

    /** Enrollment is distinct from currently available authentication (e.g. temporary lockout). */
    fun hasEnrollment(id: String): Boolean {
        val scope = scope(id) ?: return false
        val record = BiometricRecord.decode(scope, prefs.getString(scope, null)) ?: return false
        return runCatching { keys().containsAlias(record.keyAlias) }.getOrDefault(true)
    }

    @RequiresApi(28)
    private fun prompt(
        cipher: Cipher, title: String, success: (Cipher) -> Unit, failure: (String) -> Unit
    ): CancellationSignal {
        val executor = context.mainExecutor
        var completed = false
        fun fail(message: String) {
            if (!completed) { completed = true; failure(message) }
        }
        val signal = CancellationSignal()
        val builder = BiometricPrompt.Builder(context).setTitle(title)
            .setNegativeButton("Use password", executor) { _, _ -> fail("Use your account password.") }
        if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        builder.build().authenticate(BiometricPrompt.CryptoObject(cipher), signal, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (completed) return
                    val authenticated = result.cryptoObject?.cipher
                    if (authenticated == null) { fail("Biometric key unavailable."); return }
                    completed = true
                    success(authenticated)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    fail(errString.toString())
                }
            })
        return signal
    }

    /** Stage the encrypted credential first, without replacing a working registration.
     * The caller must register it with the server before committing the local record. */
    fun prepareEnrollment(
        id: String, success: (PendingBiometricEnrollment) -> Unit, failure: (String) -> Unit
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < 28 || !supported()) {
            failure("Strong biometrics are unavailable. Use your password."); return null
        }
        val scope = scope(id) ?: run { failure("Sign in again before enabling biometrics."); return null }
        val keyAlias = "$scope-${randomHex(16)}"
        val credential = randomHex(32)
        fun abort(message: String) {
            runCatching { keys().deleteEntry(keyAlias) }
            failure(message)
        }
        return try {
            val builder = KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            else builder.setUserAuthenticationValidityDurationSeconds(-1)
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(builder.build())
            }.generateKey()
            // Only initialize the cipher before authentication; updateAAD and doFinal require authorization.
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            prompt(cipher, "Enable biometric note unlock", { authenticated ->
                val pending = try {
                    val bytes = sealBiometricCredential(authenticated, scope, credential)
                    check(this.scope(id) == scope) { "Account changed." }
                    PendingBiometricEnrollment(scope, BiometricRecord(keyAlias,
                        Base64.encodeToString(authenticated.iv, Base64.NO_WRAP),
                        Base64.encodeToString(bytes, Base64.NO_WRAP)), credential)
                } catch (_: Exception) {
                    abort("Could not save the biometric key. Use your password.")
                    return@prompt
                }
                success(pending)
            }, ::abort)
        } catch (_: Exception) {
            abort("Unable to enable biometric unlock. Use your password.")
            null
        }
    }

    fun commitEnrollment(id: String, pending: PendingBiometricEnrollment): Boolean {
        if (scope(id) != pending.scope) { discardEnrollment(pending); return false }
        val previous = BiometricRecord.decode(pending.scope, prefs.getString(pending.scope, null))
        val saved = runCatching {
            keys().containsAlias(pending.record.keyAlias) &&
                prefs.edit().putString(pending.scope, pending.record.encode()).commit()
        }.getOrDefault(false)
        if (!saved) {
            // The server has accepted the new credential, so the previous one is
            // no longer valid. Do not advertise a record that failed to persist.
            prefs.edit().remove(pending.scope).commit()
            runCatching { keys().deleteEntry(pending.record.keyAlias) }
            previous?.let { runCatching { keys().deleteEntry(it.keyAlias) } }
            return false
        }
        if (previous != null && previous.keyAlias != pending.record.keyAlias)
            runCatching { keys().deleteEntry(previous.keyAlias) }
        return true
    }

    fun discardEnrollment(pending: PendingBiometricEnrollment) {
        val current = BiometricRecord.decode(pending.scope, prefs.getString(pending.scope, null))
        if (current?.keyAlias != pending.record.keyAlias) runCatching { keys().deleteEntry(pending.record.keyAlias) }
    }

    fun forget(id: String) {
        val scope = scope(id) ?: return
        val record = BiometricRecord.decode(scope, prefs.getString(scope, null))
        prefs.edit().remove(scope).commit()
        runCatching { keys().deleteEntry(record?.keyAlias ?: scope) }
    }

    private fun invalidated(error: Throwable): Boolean = generateSequence(error) { it.cause }.any {
        it is KeyPermanentlyInvalidatedException || it is UnrecoverableKeyException ||
            it is AEADBadTagException || it is IllegalArgumentException
    }

    fun unlock(id: String, success: (String) -> Unit, failure: (String) -> Unit): CancellationSignal? {
        if (Build.VERSION.SDK_INT < 28 || !supported()) { failure("Biometrics unavailable. Use your password."); return null }
        val scope = scope(id) ?: run { failure("Sign in again to unlock this note."); return null }
        val record = BiometricRecord.decode(scope, prefs.getString(scope, null))
        if (record == null) { forget(id); failure("Enable biometric unlock again with your password."); return null }
        fun fail(error: Throwable) {
            if (invalidated(error)) {
                if (this.scope(id) == scope) forget(id)
                failure("Biometric key changed. Unlock with your password and enable again.")
            } else failure("Biometric unlock failed. Use your password or try again.")
        }
        return try {
            val key = keys().getKey(record.keyAlias, null) as? SecretKey
            if (key == null) {
                forget(id); failure("Biometric key missing. Enable it again with your password."); return null
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(record.iv, Base64.NO_WRAP)))
            }
            prompt(cipher, "Unlock protected note", { authenticated ->
                val credential = try {
                    check(this.scope(id) == scope) { "Account changed." }
                    openBiometricCredential(authenticated, scope, Base64.decode(record.ciphertext, Base64.NO_WRAP))
                } catch (e: Exception) { fail(e); return@prompt }
                success(credential)
            }, failure)
        } catch (e: Exception) { fail(e); null }
    }

    fun clear() {
        runCatching {
            val keys = keys()
            keys.aliases().toList().filter { it.startsWith("lyd-note-bio-") }.forEach(keys::deleteEntry)
        }
        prefs.edit().clear().apply()
    }
}
