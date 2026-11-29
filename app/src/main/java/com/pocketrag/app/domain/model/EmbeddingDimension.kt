package com.pocketrag.app.domain.model

enum class EmbeddingDimension(
    val dims: Int,
    val shortLabel: String,
    val description: String,
) {
    COMPACT(128, "Compact (128d)", "Smallest index & fastest search"),
    BALANCED(256, "Balanced (256d)", "Best balance of accuracy and speed"),
    HIGH_PRECISION(512, "High Precision (512d)", "Maximum semantic detail");

    companion object {
        fun fromDims(dims: Int): EmbeddingDimension =
            entries.firstOrNull { it.dims == dims } ?: BALANCED
    }
}
