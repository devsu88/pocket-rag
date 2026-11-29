package com.pocketrag.app.domain.math

import kotlin.math.sqrt

/**
 * Pure Kotlin vector operations supporting Matryoshka Representation Learning (MRL)
 * truncation, L2 normalization, and fast dot-product similarity search.
 */
object VectorMath {

    /**
     * Truncates a raw EmbeddingGemma vector (e.g. 768d) to [targetDim] (128, 256, or 512)
     * and immediately applies L2 normalization so cosine similarity equals dot product.
     */
    fun truncateAndNormalize(raw: FloatArray, targetDim: Int): FloatArray {
        require(targetDim > 0) { "targetDim must be positive, was $targetDim" }
        require(raw.size >= targetDim) {
            "Raw vector size (${raw.size}) is smaller than targetDim ($targetDim)"
        }
        val truncated = if (raw.size == targetDim) raw.copyOf() else raw.copyOf(targetDim)
        return l2NormalizeInPlace(truncated)
    }

    /**
     * Returns an L2-normalized copy of [vector]. Zero-norm vectors are returned as zeros
     * rather than NaN.
     */
    fun l2Normalize(vector: FloatArray): FloatArray = l2NormalizeInPlace(vector.copyOf())

    private fun l2NormalizeInPlace(vector: FloatArray): FloatArray {
        var sumSquares = 0.0
        for (v in vector) {
            sumSquares += v.toDouble() * v.toDouble()
        }
        val norm = sqrt(sumSquares)
        if (norm <= 1e-12 || norm.isNaN() || norm.isInfinite()) {
            vector.fill(0f)
            return vector
        }
        val invNorm = (1.0 / norm).toFloat()
        for (i in vector.indices) {
            vector[i] *= invNorm
        }
        return vector
    }

    /**
     * Computes the inner (dot) product of two equal-length vectors.
     * For L2-normalized vectors this is mathematically identical to cosine similarity.
     */
    fun dotProduct(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size) {
            "Vector dimensions must match: a=${a.size}, b=${b.size}"
        }
        var sum = 0.0
        for (i in a.indices) {
            sum += a[i].toDouble() * b[i].toDouble()
        }
        return sum.toFloat()
    }
}
