package com.pocketrag.app.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SecretCipherTest {

    private fun testCipher(): AesGcmSecretCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmSecretCipher { key }
    }

    @Test
    fun `encrypt and decrypt round-trips token with versioned prefix and unique IV`() {
        val cipher = testCipher()
        val secret = "hf_exampleToken1234567890"

        val enc1 = cipher.encrypt(secret)
        val enc2 = cipher.encrypt(secret)

        assertTrue(enc1.startsWith(AesGcmSecretCipher.PREFIX))
        assertNotEquals(secret, enc1)
        assertNotEquals("Each encryption must use a fresh random IV", enc1, enc2)
        assertEquals(secret, cipher.decrypt(enc1))
        assertEquals(secret, cipher.decrypt(enc2))
    }

    @Test
    fun `decrypt supports transparent legacy plaintext migration`() {
        val cipher = testCipher()
        assertEquals("hf_legacy_plaintext", cipher.decrypt("  hf_legacy_plaintext  "))
    }

    @Test
    fun `decrypt fails closed on corrupted ciphertext`() {
        val cipher = testCipher()
        assertEquals("", cipher.decrypt("${AesGcmSecretCipher.PREFIX}not-valid-base64!!!"))
        assertEquals("", cipher.decrypt("${AesGcmSecretCipher.PREFIX}AAAA"))
        assertEquals("", cipher.encrypt("   "))
    }
}
