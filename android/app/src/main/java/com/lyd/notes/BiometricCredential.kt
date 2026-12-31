package com.lyd.notes

import javax.crypto.Cipher

/** The stable preference key identifies the server session and note; each enrollment
 * gets a separate KeyStore key so an abandoned attempt cannot destroy an existing key. */
internal data class BiometricRecord(val keyAlias: String, val iv: String, val ciphertext: String) {
    fun encode(): String = "v2:$keyAlias:$iv:$ciphertext"

    companion object {
        fun decode(scope: String, value: String?): BiometricRecord? {
            val parts = value?.split(':') ?: return null
            val record = when {
                parts.size == 2 -> BiometricRecord(scope, parts[0], parts[1]) // v0.7.0 and earlier
                parts.size == 4 && parts[0] == "v2" -> BiometricRecord(parts[1], parts[2], parts[3])
                else -> return null
            }
            if (record.keyAlias != scope && !(record.keyAlias.startsWith("$scope-") &&
                    record.keyAlias.substringAfter("$scope-").matches(Regex("[a-f0-9]{32}")))) return null
            if (record.iv.length !in 16..64 || record.ciphertext.length !in 64..256 ||
                !record.iv.matches(Regex("[A-Za-z0-9+/]+={0,2}")) ||
                !record.ciphertext.matches(Regex("[A-Za-z0-9+/]+={0,2}"))) return null
            return record
        }
    }
}

internal data class PendingBiometricEnrollment(
    val scope: String, val record: BiometricRecord, val credential: String
)

/** These must only be called with the cipher returned by successful authentication.
 * Cipher.init establishes the auth-per-use operation; neither AAD nor data is sent
 * to the KeyStore until the system authorizes that operation. */
internal fun sealBiometricCredential(authenticated: Cipher, scope: String, credential: String): ByteArray {
    require(credential.matches(Regex("[a-f0-9]{64}")))
    authenticated.updateAAD(scope.toByteArray(Charsets.UTF_8))
    return authenticated.doFinal(credential.toByteArray(Charsets.UTF_8))
}

internal fun openBiometricCredential(authenticated: Cipher, scope: String, ciphertext: ByteArray): String {
    authenticated.updateAAD(scope.toByteArray(Charsets.UTF_8))
    return authenticated.doFinal(ciphertext).toString(Charsets.UTF_8).also {
        require(it.matches(Regex("[a-f0-9]{64}")))
    }
}
