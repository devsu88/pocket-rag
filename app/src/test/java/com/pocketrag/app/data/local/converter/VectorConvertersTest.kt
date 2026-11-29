package com.pocketrag.app.data.local.converter

import com.pocketrag.app.data.local.entity.MediaType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VectorConvertersTest {

    @Test
    fun `floatArrayToByteArray and byteArrayToFloatArray round-trip accurately`() {
        val original = FloatArray(256) { idx -> (idx - 128) * 0.0125f }
        val bytes = VectorConverters.floatArrayToByteArray(original)
        assertEquals(256 * 4, bytes.size)

        val restored = VectorConverters.byteArrayToFloatArray(bytes)
        assertArrayEquals(original, restored, 0f)
    }

    @Test
    fun `mediaType converter round-trips all enum values`() {
        val converter = VectorConverters()
        for (type in MediaType.entries) {
            assertEquals(type, converter.toMediaType(converter.fromMediaType(type)))
        }
    }

    @Test
    fun `floatArrayToByteArray encodes IEEE-754 floats in little-endian byte order`() {
        // 1.0f in IEEE-754 hex is 0x3F800000 -> little-endian bytes: [0x00, 0x00, 0x80, 0x3F]
        val bytes = VectorConverters.floatArrayToByteArray(floatArrayOf(1.0f))
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x3F),
            bytes,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `byteArrayToFloatArray rejects corrupted non-multiple-of-4 size`() {
        VectorConverters.byteArrayToFloatArray(ByteArray(7))
    }
}
