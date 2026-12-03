package com.pocketrag.app.data.preferences

import com.pocketrag.app.domain.model.EmbeddingDimension

data class UserPreferences(
    val embeddingDimension: EmbeddingDimension = EmbeddingDimension.BALANCED,
    val photoAutoIndexEnabled: Boolean = true,
    /** Empty set means all MediaStore image buckets are included. */
    val selectedMediaBuckets: Set<String> = emptySet(),
    val safFolderUris: Set<String> = emptySet(),
    val indexOnlyWhileCharging: Boolean = false,
    val autoOcrScreenshots: Boolean = true,
    /** Optional user-provided Hugging Face token (encrypted at rest in DataStore, never logged). */
    val huggingFaceToken: String = "",
    val onboardingDismissed: Boolean = false,
    /** Whether the user has acknowledged the Gemma Terms of Use & Prohibited Use Policy. */
    val gemmaTermsAccepted: Boolean = false,
    /** Opt-in Material You wallpaper Dynamic Color; false uses PocketRAG's Obsidian & Aurora Teal brand palette. */
    val useDynamicColor: Boolean = false,
)
