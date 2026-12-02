package com.pocketrag.app.worker

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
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
 * Background WorkManager foreground worker (`dataSync`) that continues indexing reliably even
 * when the user closes or swipes away the app.
 *
 * Durability guarantees:
 * - Each photo or document is committed to Room SQLite immediately after embedding so
 *   already-indexed files are NEVER lost on pause, app closure, or OS process termination.
 * - Full re-index clears the database once prior to enqueueing in [IndexingScheduler], never
 *   inside worker retries, so interrupted runs resume seamlessly from remaining files.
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
    private val notificationManager: IndexingNotificationManager,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "IndexingWorker"
        const val UNIQUE_WORK_NAME = "pocketrag_indexing_work"
        const val KEY_PROCESSED = "processed"
        const val KEY_TOTAL = "total"
        const val KEY_STAGE = "stage"
        private const val BATCH_SIZE = 10
        private const val MIN_OCR_TEXT_CHARS = 20
        private const val MAX_STORED_CONTENT_CHARS = 8_000
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 1_000L
    }

    private sealed interface PendingSource {
        data class Photo(val photo: DiscoveredPhoto) : PendingSource
        data class Document(val document: DiscoveredDocument) : PendingSource
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        notificationManager.createForegroundInfo(
            processed = 0,
            total = 0,
            stageLabel = "Preparing background offline index...",
        )

    override suspend fun doWork(): Result {
        if (!modelDownloadManager.isModelReady(ModelId.EMBEDDING_GEMMA_2)) {
            progressRepository.markIdle("EmbeddingGemma 2 model is not downloaded yet.")
            return Result.success()
        }

        notificationManager.cancelAlertNotification()
        promoteToForegroundSafely(processed = 0, total = 0, stage = "Checking existing index...")

        val prefs = preferencesRepository.getSnapshot()
        val targetDim = prefs.embeddingDimension.dims
        var newlySavedItems = 0
        var lastNotificationMs = 0L

        return try {
            publishProgress(
                processed = 0,
                total = 0,
                stage = "Scanning local files...",
                forceNotification = true,
            )

            val photos = if (prefs.photoAutoIndexEnabled && extractor.hasPhotoPermission()) {
                extractor.discoverPhotos(prefs.selectedMediaBuckets)
            } else {
                emptyList()
            }
            val docs = if (prefs.safFolderUris.isNotEmpty()) {
                extractor.discoverDocuments(prefs.safFolderUris)
            } else {
                emptyList()
            }

            // Fast O(1) lookup set for already-discovered live URIs so pruneMissingUris
            // only opens file descriptors for URIs not present in the current scan.
            val knownLiveUris = HashSet<String>(photos.size + docs.size)
            for (photo in photos) knownLiveUris.add(photo.uri.toString())
            for (doc in docs) knownLiveUris.add(doc.uri.toString())

            vectorStore.pruneMissingUris { uriStr ->
                uriStr in knownLiveUris || extractor.uriExists(uriStr)
            }

            // Load all already-indexed timestamps in ONE SQL query instead of N queries.
            val indexedTimestamps = vectorStore.getIndexedTimestampsMap(targetDim)
            val pending = mutableListOf<PendingSource>()

            for (photo in photos) {
                val existingTs = indexedTimestamps[photo.uri.toString()]
                if (existingTs == null || existingTs < photo.timestampMillis) {
                    pending.add(PendingSource.Photo(photo))
                }
            }
            for (doc in docs) {
                val existingTs = indexedTimestamps[doc.uri.toString()]
                if (existingTs == null || existingTs < doc.timestampMillis) {
                    pending.add(PendingSource.Document(doc))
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

                for (source in batch) {
                    currentCoroutineContext().ensureActive()

                    val now = SystemClock.elapsedRealtime()
                    val shouldUpdateNotification = processed == 0 ||
                        total <= 20 ||
                        (now - lastNotificationMs) >= NOTIFICATION_UPDATE_INTERVAL_MS
                    if (shouldUpdateNotification) {
                        lastNotificationMs = now
                    }

                    publishProgress(
                        processed = processed,
                        total = total,
                        stage = "Indexing $processed / $total",
                        forceNotification = shouldUpdateNotification,
                    )

                    // Persist each item immediately to Room so closing the app or pausing
                    // mid-batch never loses already-embedded photos or documents.
                    when (source) {
                        is PendingSource.Photo -> {
                            processPhoto(source.photo, targetDim, prefs.autoOcrScreenshots)?.let { entity ->
                                vectorStore.upsertItems(listOf(entity))
                                newlySavedItems++
                            }
                        }

                        is PendingSource.Document -> {
                            val docEntities = processDocument(source.document, targetDim)
                            vectorStore.deleteBySourceUri(source.document.uri.toString())
                            if (docEntities.isNotEmpty()) {
                                vectorStore.upsertItems(docEntities)
                                newlySavedItems += docEntities.size
                            }
                        }
                    }
                    processed++
                }
            }

            val totalOffline = vectorStore.getTotalCount()
            progressRepository.markIdle()
            if (newlySavedItems > 0) {
                notificationManager.notifyCompleted(
                    newlyIndexed = newlySavedItems,
                    totalOffline = totalOffline,
                )
            }
            Result.success()
        } catch (ce: CancellationException) {
            if (!progressRepository.progress.value.isPaused) {
                progressRepository.markIdle()
            }
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Indexing failed: ${t.javaClass.simpleName}")
            val safeReason = "Background indexing paused due to a temporary storage or runtime error."
            progressRepository.markIdle(safeReason)
            notificationManager.notifyError(savedCount = newlySavedItems, reason = safeReason)
            Result.retry()
        }
    }

    private suspend fun promoteToForegroundSafely(processed: Int, total: Int, stage: String) {
        runCatching {
            setForeground(notificationManager.createForegroundInfo(processed, total, stage))
        }.onFailure { err ->
            Log.w(TAG, "Foreground promotion skipped: ${err.javaClass.simpleName}")
        }
    }

    private suspend fun publishProgress(
        processed: Int,
        total: Int,
        stage: String,
        forceNotification: Boolean,
    ) {
        progressRepository.update(
            IndexingProgress(
                isRunning = true,
                processedItems = processed,
                totalItems = total,
                currentStage = stage,
            ),
        )
        setProgress(
            workDataOf(
                KEY_PROCESSED to processed,
                KEY_TOTAL to total,
                KEY_STAGE to stage,
            ),
        )
        if (forceNotification) {
            notificationManager.updateProgressNotification(processed, total, stage)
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
