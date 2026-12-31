package com.lyd.notes

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

class BiometricCredentialTest {
    private val scope = "lyd-note-bio-" + "a".repeat(64)
    private val credential = "1f".repeat(32)
    private val iv = Base64.getEncoder().encodeToString(ByteArray(12) { 3 })
    private val ciphertext = Base64.getEncoder().encodeToString(ByteArray(80) { 5 })

    @Test fun oldRecordsRemainReadable() {
        val legacy = BiometricRecord.decode(scope, "$iv:$ciphertext")
        assertEquals(BiometricRecord(scope, iv, ciphertext), legacy)
    }

    @Test fun versionedRecordsPersistAndAreNoteScoped() {
        val record=BiometricRecord("$scope-"+"b".repeat(32),iv,ciphertext)
        assertEquals(record,BiometricRecord.decode(scope,record.encode()))
        assertNull(BiometricRecord.decode("lyd-note-bio-"+"c".repeat(64),record.encode()))
        assertNull(BiometricRecord.decode(scope,"v2:lyd-notes-session:$iv:$ciphertext"))
        assertNull(BiometricRecord.decode(scope,"v2:$scope-unknown:$iv:$ciphertext"))
        assertNull(BiometricRecord.decode(scope,"not:a:valid:record"))
        assertNull(BiometricRecord.decode(scope,null))
    }

    @Test fun authenticatedCipherRoundTripsRandomDeviceSecretAndBindsItToScope() {
        val key=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encrypt=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key) }
        val encrypted=sealBiometricCredential(encrypt,scope,credential)
        assertFalse(encrypted.contentEquals(credential.toByteArray()))
        fun decrypt()=Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,encrypt.iv))
        }
        assertEquals(credential,openBiometricCredential(decrypt(),scope,encrypted))
        assertThrows(AEADBadTagException::class.java) {
            openBiometricCredential(decrypt(),scope+"different-note",encrypted)
        }
    }

    @Test fun refusesToEncryptAnAccountPasswordAsDeviceCredential() {
        val key=KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encrypt=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key) }
        assertThrows(IllegalArgumentException::class.java) {
            sealBiometricCredential(encrypt,scope,"account-password")
        }
    }
}
