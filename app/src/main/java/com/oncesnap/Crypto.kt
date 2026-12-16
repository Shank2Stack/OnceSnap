package com.oncesnap

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Crypto {
    private const val AES_KEY_SIZE = 256
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH = 128

    data class EncryptedSnap(
        val cipherBase64: String,
        val keyBase64Url: String
    )

    fun encrypt(plainBytes: ByteArray): EncryptedSnap {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(AES_KEY_SIZE, SecureRandom())
        val secretKey = keyGen.generateKey()

        val iv = ByteArray(GCM_IV_LENGTH)
        SecureRandom().nextBytes(iv)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH, iv))
        val cipherText = cipher.doFinal(plainBytes)

        val combined = ByteArray(iv.size + cipherText.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)

        val cipherB64 = Base64.encodeToString(combined, Base64.NO_WRAP)
        val keyB64Url = Base64.encodeToString(
            secretKey.encoded,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        wipe(iv)
        wipe(cipherText)
        wipe(combined)

        return EncryptedSnap(cipherB64, keyB64Url)
    }

    fun decrypt(cipherBase64: String, keyBase64Url: String): ByteArray {
        val combined = Base64.decode(cipherBase64, Base64.DEFAULT)
        val keyBytes = Base64.decode(
            keyBase64Url,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val cipherText = combined.copyOfRange(GCM_IV_LENGTH, combined.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(keyBytes, "AES")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_LENGTH, iv))

        val plainBytes = cipher.doFinal(cipherText)

        wipe(combined)
        wipe(keyBytes)
        wipe(iv)
        wipe(cipherText)

        return plainBytes
    }

    fun wipe(bytes: ByteArray?) {
        bytes?.fill(0)
    }
}
