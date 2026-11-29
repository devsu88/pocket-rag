package com.pocketrag.app.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.MultimodalEmbedder
import com.pocketrag.app.data.local.converter.VectorConverters
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.repository.VectorStoreRepository
import com.pocketrag.app.domain.math.VectorMath
import com.pocketrag.app.ingestion.DiscoveredDocument
import com.pocketrag.app.ingestion.DiscoveredPhoto
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import com.pocketrag.app.ingestion.OcrProcessor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Background WorkManager worker that prunes deleted files and indexes new/updated photos,
 * screenshots (with ML Kit OCR), and SAF PDF/TXT documents in 10-item batches.
 */
@HiltWorker
class IndexingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val extractor: DocumentAndMediaExtractor,
    private val ocrProcessor: OcrProcessor,
    private val embedder: MultimodalEmbedder,
    private val vectorStore: VectorStoreRepository,
    private val preferencesRepository: PreferencesRepository,
    private val modelDownloadManager: ModelDownloadManager,
    private val progressRepository: IndexingProgressRepository,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "IndexingWorker"
        const val UNIQUE_WORK_NAME = "pocketrag_indexing_work"
        const val KEY_FORCE_REINDEX = "force_reindex"
        const val KEY_PROCESSED = "processed"
        const val KEY_TOTAL = "total"
        private const val BATCH_SIZE = 10
        private const val MIN_OCR_TEXT_CHARS = 20
        private const val MAX_STORED_CONTENT_CHARS = 8_000
    }

    private sealed interface PendingSource {
        data class Photo(val photo: DiscoveredPhoto) : PendingSource
        data class Document(val document: DiscoveredDocument) : PendingSource
    }

    override suspend fun doWork(): Result {
        if (!modelDownloadManager.isModelReady(ModelId.EMBEDDING_GEMMA_2)) {
            progressRepository.markIdle("EmbeddingGemma 2 model is not downloaded yet.")
            return Result.success()
        }

        val forceReindex = inputData.getBoolean(KEY_FORCE_REINDEX, false)
        val prefs = preferencesRepository.getSnapshot()
        val targetDim = prefs.embeddingDimension.dims

        return try {
            progressRepository.update(
                IndexingProgress(
                    isRunning = true,
                    currentStage = "Checking existing index...",
                ),
            )

            if (forceReindex) {
                vectorStore.clearAll()
            } else {
                vectorStore.pruneMissingUris { uriStr -> extractor.uriExists(uriStr) }
            }

            val pending = mutableListOf<PendingSource>()

            if (prefs.photoAutoIndexEnabled && extractor.hasPhotoPermission()) {
                val photos = extractor.discoverPhotos(prefs.selectedMediaBuckets)
                for (photo in photos) {
                    if (forceReindex || !vectorStore.isUpToDate(photo.uri.toString(), photo.timestampMillis, targetDim)) {
                        pending.add(PendingSource.Photo(photo))
                    }
                }
            }

            if (prefs.safFolderUris.isNotEmpty()) {
                val docs = extractor.discoverDocuments(prefs.safFolderUris)
                for (doc in docs) {
                    if (forceReindex || !vectorStore.isUpToDate(doc.uri.toString(), doc.timestampMillis, targetDim)) {
                        pending.add(PendingSource.Document(doc))
                    }
                }
            }

            val total = pending.size
            if (total == 0) {
                progressRepository.markIdle()
                return Result.success()
            }

            var processed = 0
            for (batch in pending.chunked(BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                val batchEntities = mutableListOf<IndexedItemEntity>()

                for (source in batch) {
                    currentCoroutineContext().ensureActive()
                    progressRepository.update(
                        IndexingProgress(
                            isRunning = true,
                            processedItems = processed,
                            totalItems = total,
                            currentStage = "Indexing $processed / $total",
                        ),
                    )
                    setProgress(workDataOf(KEY_PROCESSED to processed, KEY_TOTAL to total))

                    when (source) {
                        is PendingSource.Photo -> {
                            processPhoto(source.photo, targetDim, prefs.autoOcrScreenshots)
                                ?.let { batchEntities.add(it) }
                        }

                        is PendingSource.Document -> {
                            vectorStore.deleteBySourceUri(source.document.uri.toString())
                            batchEntities.addAll(processDocument(source.document, targetDim))
                        }
                    }
                    processed++
                }

                if (batchEntities.isNotEmpty()) {
                    vectorStore.upsertItems(batchEntities)
                }
            }

            progressRepository.markIdle()
            Result.success()
        } catch (ce: CancellationException) {
            if (!progressRepository.progress.value.isPaused) {
                progressRepository.markIdle()
            }
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Indexing failed: ${t.javaClass.simpleName}")
            progressRepository.markIdle(t.message ?: "Indexing interrupted.")
            Result.retry()
        }
    }

    private suspend fun processPhoto(
        photo: DiscoveredPhoto,
        targetDim: Int,
        autoOcrScreenshots: Boolean,
    ): IndexedItemEntity? {
        val bitmap = extractor.loadDownscaledBitmap(
            photo.uri,
            maxEdgePx = MultimodalEmbedder.DEFAULT_MAX_IMAGE_EDGE_PX,
        ) ?: return null

        return try {
            val shouldRunOcr = autoOcrScreenshots &&
                extractor.isLikelyScreenshotOrReceipt(photo.folderBucket, photo.title)
            val ocrText = if (shouldRunOcr) ocrProcessor.recognizeText(bitmap) else ""
            val hasMeaningfulOcr = ocrText.count { !it.isWhitespace() } >= MIN_OCR_TEXT_CHARS

            val imageVec = embedder.embedBitmap(bitmap, targetDim)
            val finalVector = if (hasMeaningfulOcr) {
                // Fuse visual and OCR text representations in EmbeddingGemma 2's shared space
                val ocrVec = embedder.embedDocument(photo.title, ocrText, targetDim)
                val fused = FloatArray(targetDim) { i -> imageVec[i] + ocrVec[i] }
                VectorMath.l2Normalize(fused)
            } else {
                imageVec
            }

            IndexedItemEntity(
                sourceUri = photo.uri.toString(),
                chunkIndex = 0,
                folderBucket = photo.folderBucket,
                mediaType = if (hasMeaningfulOcr) MediaType.SCREENSHOT_OCR else MediaType.IMAGE,
                title = photo.title,
                contentSnippet = if (hasMeaningfulOcr) {
                    ocrText.take(MAX_STORED_CONTENT_CHARS)
                } else {
                    "Photo in ${photo.folderBucket}"
                },
                pageNumber = null,
                timestamp = photo.timestampMillis,
                embeddingDim = targetDim,
                embeddingBlob = VectorConverters.floatArrayToByteArray(finalVector),
            )
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private suspend fun processDocument(
        document: DiscoveredDocument,
        targetDim: Int,
    ): List<IndexedItemEntity> {
        val chunks = extractor.extractDocumentChunks(document)
        if (chunks.isEmpty()) return emptyList()

        val entities = ArrayList<IndexedItemEntity>(chunks.size)
        for (chunk in chunks) {
            currentCoroutineContext().ensureActive()
            val vector = embedder.embedDocument(
                title = document.title,
                content = chunk.text,
                targetDim = targetDim,
            )
            entities.add(
                IndexedItemEntity(
                    sourceUri = document.uri.toString(),
                    chunkIndex = chunk.chunkIndex,
                    folderBucket = document.folderBucket,
                    mediaType = MediaType.DOCUMENT_CHUNK,
                    title = document.title,
                    contentSnippet = chunk.text.take(MAX_STORED_CONTENT_CHARS),
                    pageNumber = chunk.pageNumber,
                    timestamp = document.timestampMillis,
                    embeddingDim = targetDim,
                    embeddingBlob = VectorConverters.floatArrayToByteArray(vector),
                ),
            )
        }
        return entities
    }
}
