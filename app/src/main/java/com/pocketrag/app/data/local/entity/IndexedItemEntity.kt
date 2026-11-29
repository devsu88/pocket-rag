package com.pocketrag.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "indexed_items",
    indices = [
        Index(value = ["sourceUri", "chunkIndex"], unique = true),
        Index(value = ["sourceUri"]),
        Index(value = ["mediaType"]),
        Index(value = ["embeddingDim"]),
        Index(value = ["timestamp"]),
    ],
)
data class IndexedItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sourceUri: String,
    val chunkIndex: Int = 0,
    val folderBucket: String,
    val mediaType: MediaType,
    val title: String,
    val contentSnippet: String,
    val pageNumber: Int? = null,
    val timestamp: Long,
    val embeddingDim: Int,
    val embeddingBlob: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IndexedItemEntity) return false
        return id == other.id &&
            sourceUri == other.sourceUri &&
            chunkIndex == other.chunkIndex &&
            folderBucket == other.folderBucket &&
            mediaType == other.mediaType &&
            title == other.title &&
            contentSnippet == other.contentSnippet &&
            pageNumber == other.pageNumber &&
            timestamp == other.timestamp &&
            embeddingDim == other.embeddingDim &&
            embeddingBlob.contentEquals(other.embeddingBlob)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + sourceUri.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + folderBucket.hashCode()
        result = 31 * result + mediaType.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + contentSnippet.hashCode()
        result = 31 * result + (pageNumber ?: 0)
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + embeddingDim
        result = 31 * result + embeddingBlob.contentHashCode()
        return result
    }
}
