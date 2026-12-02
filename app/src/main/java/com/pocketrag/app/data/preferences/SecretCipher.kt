package com.pocketrag.app.data.preferences

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts/decrypts small user-supplied secrets (such as an optional Hugging Face token)
 * before storing them in local Preferences DataStore.
 */
interface SecretCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(storedValue: String): String
}

/**
 * Pure AES-256-GCM cipher helper (12-byte random IV + 128-bit authentication tag) encoded with
 * a versioned prefix (`enc:v1:`) so legacy plaintext entries migrate seamlessly on read/write.
 */
class AesGcmSecretCipher(
    private val secretKeyProvider: () -> SecretKey,
) : SecretCipher {

    companion object {
        const val PREFIX = "enc:v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
    }

    override fun encrypt(plaintext: String): String {
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) return ""
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKeyProvider())
        val iv = cipher.iv
        require(iv.size == IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return PREFIX + Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(storedValue: String): String {
        if (storedValue.isBlank()) return ""
        // Transparent backward compatibility for any legacy plaintext token saved prior to v1.0.
        if (!storedValue.startsWith(PREFIX)) {
            return storedValue.trim()
        }
        return runCatching {
            val payload = Base64.getDecoder().decode(storedValue.removePrefix(PREFIX))
            if (payload.size <= IV_LENGTH_BYTES) return@runCatching ""
            val iv = payload.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = payload.copyOfRange(IV_LENGTH_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKeyProvider(),
                GCMParameterSpec(TAG_LENGTH_BITS, iv),
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8).trim()
        }.getOrDefault("")
    }
}

/**
 * Hardware-backed Android Keystore implementation of [SecretCipher].
 * Fails closed (returns empty string) if the keystore key is unavailable or invalidated.
 */
@Singleton
class AndroidKeystoreSecretCipher @Inject constructor() : SecretCipher {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pocketrag_hf_token_aes_gcm_v1"
    }

    private val delegate = AesGcmSecretCipher { getOrCreateSecretKey() }

    override fun encrypt(plaintext: String): String =
        runCatching { delegate.encrypt(plaintext) }.getOrDefault("")

    override fun decrypt(storedValue: String): String =
        runCatching { delegate.decrypt(storedValue) }.getOrDefault("")

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
