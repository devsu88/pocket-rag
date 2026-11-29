package com.pocketrag.app.domain.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class VectorMathTest {

    @Test
    fun `truncateAndNormalize truncates 768d to 256d and normalizes to unit length`() {
        val raw = FloatArray(768) { idx -> (idx + 1).toFloat() }
        val result = VectorMath.truncateAndNormalize(raw, 256)

        assertEquals(256, result.size)
        val norm = sqrt(result.sumOf { (it * it).toDouble() })
        assertEquals(1.0, norm, 1e-5)
    }

    @Test
    fun `truncateAndNormalize supports 128d and 512d Matryoshka sizes`() {
        val raw = FloatArray(768) { if (it % 2 == 0) 3f else -4f }

        for (dim in listOf(128, 256, 512)) {
            val out = VectorMath.truncateAndNormalize(raw, dim)
            assertEquals(dim, out.size)
            val norm = sqrt(out.sumOf { (it * it).toDouble() })
            assertEquals(1.0, norm, 1e-5)
        }
    }

    @Test
    fun `zero vector normalizes safely to zeros without NaN`() {
        val zeros = FloatArray(256) { 0f }
        val result = VectorMath.truncateAndNormalize(zeros, 128)
        assertEquals(128, result.size)
        assertTrue(result.all { !it.isNaN() && it == 0f })
    }

    @Test
    fun `dotProduct of identical L2-normalized vectors equals 1 and orthogonal equals 0`() {
        val a = VectorMath.l2Normalize(floatArrayOf(3f, 4f, 0f))
        val b = VectorMath.l2Normalize(floatArrayOf(0f, 0f, 5f))

        assertEquals(1.0f, VectorMath.dotProduct(a, a), 1e-5f)
        assertEquals(0.0f, VectorMath.dotProduct(a, b), 1e-5f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `truncateAndNormalize throws when targetDim exceeds raw size`() {
        VectorMath.truncateAndNormalize(FloatArray(128), 256)
    }
}
