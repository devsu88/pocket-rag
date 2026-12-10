package com.pocketrag.app.ai

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.pocketrag.app.BuildConfig
import com.pocketrag.app.data.preferences.PreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DownloadPreconditionResult {
    data object Ready : DownloadPreconditionResult
    data object MeteredNetwork : DownloadPreconditionResult
    data class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : DownloadPreconditionResult
}

/**
 * Pure helper for pre-flight storage headroom calculation, tested directly on the JVM.
 */
object DownloadPreconditionValidator {
    const val STORAGE_HEADROOM_BYTES = 500L * 1024L * 1024L // 500 MB safety cushion

    fun requiredFreeBytes(
        modelSizeBytes: Long,
        alreadyDownloadedPartBytes: Long,
    ): Long {
        val remaining = (modelSizeBytes - alreadyDownloadedPartBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        return remaining + STORAGE_HEADROOM_BYTES
    }

    fun evaluate(
        modelSizeBytes: Long,
        alreadyDownloadedPartBytes: Long,
        availableBytes: Long,
        isMeteredNetwork: Boolean,
    ): DownloadPreconditionResult {
        val required = requiredFreeBytes(modelSizeBytes, alreadyDownloadedPartBytes)
        if (availableBytes < required) {
            return DownloadPreconditionResult.InsufficientStorage(
                requiredBytes = required,
                availableBytes = availableBytes.coerceAtLeast(0L),
            )
        }
        if (isMeteredNetwork) {
            return DownloadPreconditionResult.MeteredNetwork
        }
        return DownloadPreconditionResult.Ready
    }
}

/**
 * Manages downloading (with HTTP Range resume), shared-folder discovery, SAF importing,
 * migrating, verifying, and deleting `.litertlm` model weights.
 *
 * - On Google Play (`play` flavor): never uses `MANAGE_EXTERNAL_STORAGE`; downloads stream
 *   directly into an `IS_PENDING = 1` `MediaStore.Downloads` entry inside `Downloads/LiteRT-LM`
 *   (requiring only 1x disk space with zero post-download copy), auto-creating the folder with
 *   zero storage permissions and falling back cleanly to app-private `filesDir/models/` only
 *   on filename collisions with another app or OEM FUSE restrictions.
 * - On `sideload` flavor: additionally supports optional All Files Access for direct `.part`
 *   staging and zero-copy auto-discovery of weights placed in `Downloads/LiteRT-LM` by other
 *   local AI apps.
 */
@Singleton
class ModelDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: PreferencesRepository,
) {
    companion object {
        private const val TAG = "ModelDownloadManager"
        private const val PRIVATE_MODELS_DIR_NAME = "models"
        private const val BUFFER_SIZE = 64 * 1024
        private const val MIN_VALID_MODEL_BYTES = SharedModelResolver.DEFAULT_MIN_VALID_BYTES
        private const val MODEL_MIME_TYPE = "application/octet-stream"
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val MOVE_HEADROOM_BYTES = 128L * 1024L * 1024L
    }

    val modelsDir: File = File(context.filesDir, PRIVATE_MODELS_DIR_NAME).apply { mkdirs() }

    @Suppress("DEPRECATION")
    val sharedModelsDir: File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        SharedModelFolder.SUBDIRECTORY,
    )

    private val sharedRelativePath: String =
        "${Environment.DIRECTORY_DOWNLOADS}/${SharedModelFolder.SUBDIRECTORY}"

    private val _modelStates = MutableStateFlow<Map<ModelId, ModelFileState>>(scanLocalStates())
    val modelStates: StateFlow<Map<ModelId, ModelFileState>> = _modelStates.asStateFlow()

    private val activeJobs = ConcurrentHashMap<ModelId, Job>()
    private val activeConnections = ConcurrentHashMap<ModelId, HttpURLConnection>()
    private val explicitlyCancelled = ConcurrentHashMap.newKeySet<ModelId>()

    private sealed interface DownloadTarget {
        val existingBytes: Long

        data class DirectFile(
            val partFile: File,
            val finalFile: File,
            val location: ModelStorageLocation,
            override val existingBytes: Long,
        ) : DownloadTarget

        @RequiresApi(Build.VERSION_CODES.Q)
        data class PendingMediaStore(
            val mediaUri: Uri,
            val fileName: String,
            override val existingBytes: Long,
        ) : DownloadTarget
    }

    fun hasSharedFolderDirectAccess(): Boolean {
        if (!BuildConfig.SUPPORTS_ALL_FILES_ACCESS) return false
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                Environment.isExternalStorageLegacy() &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    ) == PackageManager.PERMISSION_GRANTED
            }
            else -> ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun checkDownloadPreconditions(id: ModelId): DownloadPreconditionResult {
        val spec = ModelRegistry.specFor(id)
        val existingPartBytes = getExistingPartialBytes(id)
        val availableBytes = runCatching {
            modelsDir.mkdirs()
            StatFs(modelsDir.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)

        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val isMetered = connectivityManager?.isActiveNetworkMetered ?: false

        return DownloadPreconditionValidator.evaluate(
            modelSizeBytes = spec.approxSizeBytes,
            alreadyDownloadedPartBytes = existingPartBytes,
            availableBytes = availableBytes,
            isMeteredNetwork = isMetered,
        )
    }

    fun refreshStates() {
        val current = _modelStates.value
        _modelStates.value = ModelRegistry.all.associate { spec ->
            val existing = current[spec.id]
            val state = if (
                existing is ModelFileState.Downloading ||
                existing is ModelFileState.Importing ||
                existing is ModelFileState.Queued
            ) {
                existing
            } else {
                inspectFileState(spec.id)
            }
            spec.id to state
        }
    }

    fun markQueued(id: ModelId, waitingForWifi: Boolean) {
        updateState(id, ModelFileState.Queued(waitingForWifi = waitingForWifi))
    }

    fun resolveReadyModel(id: ModelId): ResolvedModelFile? = SharedModelResolver.resolve(
        spec = ModelRegistry.specFor(id),
        sharedDir = sharedModelsDir,
        privateDir = modelsDir,
        minValidBytes = MIN_VALID_MODEL_BYTES,
    )

    fun getReadyModelFile(id: ModelId): File? = resolveReadyModel(id)?.file

    fun isModelReady(id: ModelId): Boolean = getReadyModelFile(id) != null

    fun cancelTransfer(id: ModelId) {
        explicitlyCancelled.add(id)
        activeConnections.remove(id)?.let { conn -> runCatching { conn.disconnect() } }
        val activeJob = activeJobs.remove(id)
        activeJob?.cancel()
        // If no job is actively holding an open descriptor, clean up immediately;
        // otherwise the job's finally block cleans up right after closing its streams.
        if (activeJob == null || activeJob.isCompleted) {
            cleanupPartFiles(id)
            explicitlyCancelled.remove(id)
        }
        updateState(id, inspectFileState(id))
    }

    /**
     * Resumable 1x-space HTTPS model download.
     *
     * Streams directly into the final destination partition (`Downloads/LiteRT-LM` via an
     * `IS_PENDING = 1` `MediaStore.Downloads` entry on API 29+ or direct `.part` file when
     * direct access is enabled), supporting HTTP `Range` continuation across transient network
     * drops and atomic in-place finalization with zero extra copy bytes.
     */
    suspend fun downloadModel(
        id: ModelId,
        customUrl: String? = null,
        onProgressUpdate: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
    ): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)
        val urlString = customUrl?.takeIf { it.isNotBlank() } ?: spec.defaultDownloadUrl

        var result: Result<File> = Result.failure(IllegalStateException("Download did not complete"))
        explicitlyCancelled.remove(id)
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                modelsDir.mkdirs()
                val existingPartialBytes = getExistingPartialBytes(id)
                val availableBytes = runCatching { StatFs(modelsDir.absolutePath).availableBytes }
                    .getOrDefault(Long.MAX_VALUE)
                val requiredBytes = DownloadPreconditionValidator.requiredFreeBytes(
                    modelSizeBytes = spec.approxSizeBytes,
                    alreadyDownloadedPartBytes = existingPartialBytes,
                )
                if (availableBytes < requiredBytes) {
                    val needGb = requiredBytes / (1024.0 * 1024.0 * 1024.0)
                    val availGb = availableBytes / (1024.0 * 1024.0 * 1024.0)
                    val msg = "Not enough free storage (need %.2f GB, %.2f GB available).".format(needGb, availGb)
                    updateState(id, ModelFileState.Error(msg))
                    result = Result.failure(IOException(msg))
                    return@launch
                }

                val target = prepareDownloadTarget(id, spec)
                var resumeOffset = target.existingBytes

                val hfToken = preferencesRepository.getSnapshot().huggingFaceToken
                val initialProgress = if (spec.approxSizeBytes > 0L) {
                    (resumeOffset.toFloat() / spec.approxSizeBytes.toFloat()).coerceIn(0f, 0.99f)
                } else {
                    0f
                }
                updateState(id, ModelFileState.Downloading(initialProgress, resumeOffset, spec.approxSizeBytes))
                onProgressUpdate(initialProgress, resumeOffset, spec.approxSizeBytes)

                var connection = openFollowingRedirects(urlString, hfToken, rangeStart = resumeOffset)
                activeConnections[id] = connection
                var code = connection.responseCode
                if (code == HTTP_RANGE_NOT_SATISFIABLE && resumeOffset > 0L) {
                    activeConnections.remove(id, connection)
                    connection.disconnect()
                    resetTargetForFreshWrite(target)
                    resumeOffset = 0L
                    connection = openFollowingRedirects(urlString, hfToken, rangeStart = 0L)
                    activeConnections[id] = connection
                    code = connection.responseCode
                }

                try {
                    if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                        val msg = "Access denied (HTTP $code). Accept the Gemma license on Hugging Face and add your optional HF token under Settings → Advanced, or import a local .litertlm file."
                        updateState(id, ModelFileState.Error(msg))
                        result = Result.failure(IOException(msg))
                        return@launch
                    }
                    if (code !in 200..299) {
                        val msg = "Download failed (HTTP $code). Verify internet connectivity or import locally."
                        updateState(id, ModelFileState.Error(msg))
                        result = Result.failure(IOException(msg))
                        return@launch
                    }

                    var appendMode = (code == HTTP_PARTIAL_CONTENT && resumeOffset > 0L)
                    if (!appendMode) {
                        resumeOffset = 0L
                    }
                    var responseLength = connection.contentLengthLong
                    var totalBytes = when {
                        appendMode && responseLength > 0L -> resumeOffset + responseLength
                        !appendMode && responseLength > 0L -> responseLength
                        else -> spec.approxSizeBytes
                    }

                    val reportProgress: (Long, Long) -> Unit = { downloaded, total ->
                        val progress = if (total > 0L) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        updateState(id, ModelFileState.Downloading(progress, downloaded, total))
                        onProgressUpdate(progress, downloaded, total)
                    }

                    val writtenBytes = try {
                        writeStreamToDownloadTarget(
                            target = target,
                            input = connection.inputStream,
                            appendMode = appendMode,
                            totalBytes = totalBytes,
                            initialTransferred = resumeOffset,
                            onProgress = reportProgress,
                        )
                    } catch (appendUnsupported: AppendModeUnsupportedException) {
                        // Rare OEM MediaProvider that refuses "wa" append mode: restart cleanly from byte 0.
                        Log.w(TAG, "Append mode unsupported on MediaStore for $id; restarting cleanly from byte 0.")
                        activeConnections.remove(id, connection)
                        connection.disconnect()
                        resetTargetForFreshWrite(target)
                        resumeOffset = 0L
                        appendMode = false
                        connection = openFollowingRedirects(urlString, hfToken, rangeStart = 0L)
                        activeConnections[id] = connection
                        val retryCode = connection.responseCode
                        if (retryCode !in 200..299) {
                            throw IOException("Download failed on clean restart (HTTP $retryCode).")
                        }
                        responseLength = connection.contentLengthLong
                        totalBytes = responseLength.takeIf { it > 0L } ?: spec.approxSizeBytes
                        writeStreamToDownloadTarget(
                            target = target,
                            input = connection.inputStream,
                            appendMode = false,
                            totalBytes = totalBytes,
                            initialTransferred = 0L,
                            onProgress = reportProgress,
                        )
                    }

                    val actualBytes = measureTargetBytes(target, fallbackBytes = writtenBytes)
                    if (actualBytes < MIN_VALID_MODEL_BYTES) {
                        deleteDownloadTarget(target)
                        throw IOException("Downloaded file failed integrity check (too small to be a valid .litertlm model).")
                    }
                    if (responseLength > 0L && actualBytes < totalBytes) {
                        throw IOException("Download interrupted before completion ($actualBytes / $totalBytes bytes). Retry to resume.")
                    }

                    val finalResolved = finalizeDownloadTarget(id, spec, target)
                    updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                    result = Result.success(finalResolved.file)
                } finally {
                    activeConnections.remove(id, connection)
                    connection.disconnect()
                }
            } catch (ce: CancellationException) {
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                if (!coroutineContext[Job]!!.isActive) {
                    updateState(id, inspectFileState(id))
                    throw CancellationException("Download cancelled", t)
                }
                Log.w(TAG, "Model download failed for $id: ${t.javaClass.simpleName}: ${t.message}")
                // Retain partial target (.part or IS_PENDING=1 MediaStore row) so retries resume via HTTP Range.
                val msg = t.message ?: "Download failed due to a network or storage error."
                updateState(id, ModelFileState.Error(msg))
                result = Result.failure(t)
            } finally {
                activeConnections.remove(id)
                activeJobs.remove(id, job)
                if (explicitlyCancelled.remove(id)) {
                    cleanupPartFiles(id)
                    updateState(id, inspectFileState(id))
                }
            }
        }
        activeJobs[id] = job
        job.start()
        job.join()
        if (job.isCancelled) {
            throw CancellationException("Model download cancelled by user")
        }
        result
    }

    suspend fun importModelFromUri(id: ModelId, sourceUri: Uri): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)

        var result: Result<File> = Result.failure(IllegalStateException("Import did not complete"))
        explicitlyCancelled.remove(id)
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var activePartFile: File? = null
            try {
                modelsDir.mkdirs()
                updateState(id, ModelFileState.Importing(0f))

                val (displayName, queriedSize) = queryUriNameAndSize(sourceUri)
                if (displayName != null && !SharedModelResolver.hasModelExtension(displayName)) {
                    throw IOException("Please select a .litertlm model file.")
                }

                val totalBytes = queriedSize
                    ?: context.contentResolver.openAssetFileDescriptor(sourceUri, "r")
                        ?.use { it.length }
                        ?.takeIf { it > 0L }
                    ?: spec.approxSizeBytes

                // Zero-copy fast path: if the selected file is already a directly readable valid
                // model inside Downloads/LiteRT-LM, reuse it in place without copying.
                if (displayName != null) {
                    val resolvedSharedDir = SharedModelResolver.resolveExistingDirectory(sharedModelsDir)
                    val existingInShared = resolvedSharedDir?.let { dir ->
                        SharedModelResolver.resolveSafeChild(dir, displayName)
                    }
                    if (
                        existingInShared != null &&
                        SharedModelResolver.matchesSpecFileName(spec, existingInShared.name) &&
                        SharedModelResolver.isReadableValidModelFile(existingInShared, MIN_VALID_MODEL_BYTES) &&
                        (queriedSize == null || existingInShared.length() == queriedSize)
                    ) {
                        deletePrivateCopyIfExists(id)
                        updateState(
                            id,
                            ModelFileState.Ready(existingInShared.length(), ModelStorageLocation.SHARED_DOWNLOADS),
                        )
                        result = Result.success(existingInShared)
                        return@launch
                    }
                }

                val targetDir = if (hasSharedFolderDirectAccess()) sharedModelsDir else modelsDir
                targetDir.mkdirs()
                val availableBytes = runCatching { StatFs(targetDir.absolutePath).availableBytes }
                    .getOrDefault(Long.MAX_VALUE)
                val requiredBytes = totalBytes + MOVE_HEADROOM_BYTES
                if (totalBytes > 0L && availableBytes < requiredBytes) {
                    val needGb = requiredBytes / (1024.0 * 1024.0 * 1024.0)
                    val availGb = availableBytes / (1024.0 * 1024.0 * 1024.0)
                    throw IOException(
                        "Not enough free storage to import ${spec.shortName} (need %.2f GB, %.2f GB available)."
                            .format(needGb, availGb),
                    )
                }

                val onProgress: (Long, Long) -> Unit = { copied, total ->
                    val progress = if (total > 0L) {
                        (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    updateState(id, ModelFileState.Importing(progress))
                }

                val inputStream = context.contentResolver.openInputStream(sourceUri)
                    ?: throw IOException("Unable to open selected file.")

                // On Google Play (Scoped Storage without direct shared-folder access), NEVER write
                // imported files back into Downloads/LiteRT-LM via MediaStore — doing so duplicates
                // pre-existing files as "model (1).litertlm" inside the same folder. Copy cleanly
                // once into app-private storage instead.
                val finalResolved: ResolvedModelFile = if (hasSharedFolderDirectAccess()) {
                    sharedModelsDir.mkdirs()
                    val partFile = File(sharedModelsDir, "${spec.fileName}.part")
                    activePartFile = partFile
                    val targetFile = File(sharedModelsDir, spec.fileName)
                    inputStream.use { input ->
                        streamToFile(input, partFile, totalBytes, onProgress)
                    }
                    if (!isValidModelFile(partFile)) {
                        partFile.delete()
                        throw IOException("Selected file is too small or invalid for ${spec.shortName}.")
                    }
                    movePartToTarget(partFile, targetFile)
                    activePartFile = null
                    scanSharedFile(targetFile)
                    deletePrivateCopyIfExists(id)
                    ResolvedModelFile(targetFile, ModelStorageLocation.SHARED_DOWNLOADS)
                } else {
                    val partFile = File(modelsDir, "${spec.fileName}.part")
                    activePartFile = partFile
                    val targetFile = ModelRegistry.modelFile(modelsDir, id)
                    inputStream.use { input ->
                        streamToFile(input, partFile, totalBytes, onProgress)
                    }
                    if (!isValidModelFile(partFile)) {
                        partFile.delete()
                        throw IOException("Selected file is too small or invalid for ${spec.shortName}.")
                    }
                    movePartToTarget(partFile, targetFile)
                    activePartFile = null
                    ResolvedModelFile(targetFile, ModelStorageLocation.APP_PRIVATE)
                }

                updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                result = Result.success(finalResolved.file)
            } catch (ce: CancellationException) {
                activePartFile?.delete()
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Model import failed for $id: ${t.javaClass.simpleName}")
                activePartFile?.delete()
                val msg = t.message ?: "Failed to import model file."
                updateState(id, ModelFileState.Error(msg))
                result = Result.failure(t)
            } finally {
                activeJobs.remove(id, job)
            }
        }
        activeJobs[id] = job
        job.start()
        job.join()
        result
    }

    /**
     * Migrates an app-private model from `filesDir/models/` into `Downloads/LiteRT-LM` so other
     * local-AI apps can reuse it, reclaiming the private duplicate once verified readable.
     * Verifies temporary free storage headroom and detects filename collisions before copying.
     */
    suspend fun moveModelToSharedFolder(id: ModelId): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)
        val privateFile = ModelRegistry.modelFile(modelsDir, id)
        if (!isValidModelFile(privateFile)) {
            return@coroutineScope Result.failure(IOException("${spec.shortName} is not in app-private storage."))
        }

        var result: Result<File> = Result.failure(IllegalStateException("Migration did not complete"))
        explicitlyCancelled.remove(id)
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var activePartFile: File? = null
            var pendingMediaUri: Uri? = null
            try {
                val totalBytes = privateFile.length()
                val availableBytes = runCatching { StatFs(modelsDir.absolutePath).availableBytes }
                    .getOrDefault(Long.MAX_VALUE)
                val requiredBytes = totalBytes + MOVE_HEADROOM_BYTES
                if (availableBytes < requiredBytes) {
                    val needGb = requiredBytes / (1024.0 * 1024.0 * 1024.0)
                    val availGb = availableBytes / (1024.0 * 1024.0 * 1024.0)
                    throw IOException(
                        "Not enough free storage to move ${spec.shortName} to ${SharedModelFolder.DISPLAY_PATH} " +
                            "(need %.2f GB free temporarily, %.2f GB available). Free space or delete and re-download directly into ${SharedModelFolder.DISPLAY_PATH}."
                                .format(needGb, availGb),
                    )
                }

                updateState(id, ModelFileState.Importing(0f))
                val onProgress: (Long, Long) -> Unit = { copied, total ->
                    val progress = if (total > 0L) (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    updateState(id, ModelFileState.Importing(progress))
                }

                val finalResolved: ResolvedModelFile = when {
                    hasSharedFolderDirectAccess() -> {
                        sharedModelsDir.mkdirs()
                        val partFile = File(sharedModelsDir, "${spec.fileName}.part")
                        activePartFile = partFile
                        val targetFile = File(sharedModelsDir, spec.fileName)
                        FileInputStream(privateFile).use { input ->
                            streamToFile(input, partFile, totalBytes, onProgress)
                        }
                        movePartToTarget(partFile, targetFile)
                        activePartFile = null
                        scanSharedFile(targetFile)
                        if (SharedModelResolver.isReadableValidModelFile(targetFile, MIN_VALID_MODEL_BYTES)) {
                            privateFile.delete()
                            ResolvedModelFile(targetFile, ModelStorageLocation.SHARED_DOWNLOADS)
                        } else {
                            ResolvedModelFile(privateFile, ModelStorageLocation.APP_PRIVATE)
                        }
                    }

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                        when (val insertResult = createNonCollidingSharedDownloadUri(spec.fileName)) {
                            SharedInsertResult.NameCollision -> {
                                throw IOException(
                                    "${spec.fileName} already exists in ${SharedModelFolder.DISPLAY_PATH} from another app. Keeping PocketRAG's copy in App Storage to avoid duplicates.",
                                )
                            }

                            SharedInsertResult.Failed -> {
                                throw IOException("Unable to create file in ${SharedModelFolder.DISPLAY_PATH}.")
                            }

                            is SharedInsertResult.Created -> {
                                val mediaUri = insertResult.uri
                                pendingMediaUri = mediaUri
                                FileInputStream(privateFile).use { input ->
                                    context.contentResolver.openFileDescriptor(mediaUri, "wt")?.use { pfd ->
                                        FileOutputStream(pfd.fileDescriptor).use { output ->
                                            streamWithProgress(input, output, totalBytes, 0L, onProgress)
                                            output.fd.sync()
                                        }
                                    } ?: throw IOException("Unable to write to ${SharedModelFolder.DISPLAY_PATH}.")
                                }
                                finalizePendingSharedDownloadUri(mediaUri)
                                pendingMediaUri = null

                                val finalDisplayName = queryUriNameAndSize(mediaUri).first
                                val resolvedSharedDir = SharedModelResolver.resolveExistingDirectory(sharedModelsDir) ?: sharedModelsDir
                                val sharedFile = File(resolvedSharedDir, spec.fileName)
                                if (
                                    !SharedModelResolver.isMediaStoreNameCollision(spec.fileName, finalDisplayName) &&
                                    SharedModelResolver.isReadableValidModelFile(sharedFile, MIN_VALID_MODEL_BYTES)
                                ) {
                                    privateFile.delete()
                                    ResolvedModelFile(sharedFile, ModelStorageLocation.SHARED_DOWNLOADS)
                                } else {
                                    runCatching { context.contentResolver.delete(mediaUri, null, null) }
                                    throw IOException(
                                        "${spec.fileName} could not be shared cleanly in ${SharedModelFolder.DISPLAY_PATH}. Keeping PocketRAG's copy in App Storage.",
                                    )
                                }
                            }
                        }
                    }

                    else -> throw IOException("Shared folder migration requires Android 10 or newer.")
                }

                updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                result = Result.success(finalResolved.file)
            } catch (ce: CancellationException) {
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Move to shared folder failed for $id: ${t.javaClass.simpleName}: ${t.message}")
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                updateState(id, inspectFileState(id))
                result = Result.failure(t)
            } finally {
                activeJobs.remove(id, job)
            }
        }
        activeJobs[id] = job
        job.start()
        job.join()
        result
    }

    suspend fun deleteModel(id: ModelId) = withContext(Dispatchers.IO) {
        explicitlyCancelled.add(id)
        activeConnections.remove(id)?.let { conn -> runCatching { conn.disconnect() } }
        activeJobs.remove(id)?.cancel()
        cleanupPartFiles(id)
        explicitlyCancelled.remove(id)

        val spec = ModelRegistry.specFor(id)
        val privateFile = ModelRegistry.modelFile(modelsDir, id)
        if (privateFile.exists()) {
            privateFile.delete()
        }

        val sharedFile = SharedModelResolver.findInSharedDir(spec, sharedModelsDir, MIN_VALID_MODEL_BYTES)
        if (sharedFile != null) {
            val deletedDirectly = runCatching { sharedFile.delete() }.getOrDefault(false)
            if (deletedDirectly) {
                scanSharedFile(sharedFile)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                deleteOwnedMediaStoreEntry(sharedFile.name)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            deleteOwnedMediaStoreEntry(spec.fileName)
        }

        updateState(id, inspectFileState(id))
    }

    suspend fun computeSha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getExistingPartialBytes(id: ModelId): Long {
        val spec = ModelRegistry.specFor(id)
        if (hasSharedFolderDirectAccess()) {
            val sharedPart = File(sharedModelsDir, "${spec.fileName}.part")
            if (sharedPart.isFile && sharedPart.length() > 0L) return sharedPart.length()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            findOwnedPendingMediaStoreEntry(spec.fileName)?.second?.let { bytes ->
                if (bytes > 0L) return bytes
            }
        }
        val privatePart = privateStagingPartFile(id)
        return if (privatePart.isFile && privatePart.length() > 0L) privatePart.length() else 0L
    }

    private fun prepareDownloadTarget(id: ModelId, spec: ModelSpec): DownloadTarget {
        if (hasSharedFolderDirectAccess()) {
            sharedModelsDir.mkdirs()
            val partFile = File(sharedModelsDir, "${spec.fileName}.part")
            val finalFile = File(sharedModelsDir, spec.fileName)
            privateStagingPartFile(id).let { if (it.exists()) it.delete() }
            val existing = if (partFile.isFile && partFile.length() > 0L) partFile.length() else 0L
            return DownloadTarget.DirectFile(
                partFile = partFile,
                finalFile = finalFile,
                location = ModelStorageLocation.SHARED_DOWNLOADS,
                existingBytes = existing,
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 1. Resume an existing pending download directly inside Downloads/LiteRT-LM.
            findOwnedPendingMediaStoreEntry(spec.fileName)?.let { (uri, existingBytes) ->
                privateStagingPartFile(id).let { if (it.exists()) it.delete() }
                return DownloadTarget.PendingMediaStore(
                    mediaUri = uri,
                    fileName = spec.fileName,
                    existingBytes = existingBytes,
                )
            }

            // 2. Allocate a fresh IS_PENDING = 1 entry inside Downloads/LiteRT-LM (1x disk space).
            when (val insertResult = createNonCollidingSharedDownloadUri(spec.fileName)) {
                is SharedInsertResult.Created -> {
                    privateStagingPartFile(id).let { if (it.exists()) it.delete() }
                    return DownloadTarget.PendingMediaStore(
                        mediaUri = insertResult.uri,
                        fileName = spec.fileName,
                        existingBytes = 0L,
                    )
                }

                SharedInsertResult.NameCollision -> {
                    Log.w(
                        TAG,
                        "Filename collision for ${spec.fileName} in ${SharedModelFolder.DISPLAY_PATH} " +
                            "(owned by another app); downloading to App Storage instead.",
                    )
                }

                SharedInsertResult.Failed -> {
                    Log.w(
                        TAG,
                        "Unable to create MediaStore entry in ${SharedModelFolder.DISPLAY_PATH} " +
                            "for ${spec.fileName}; downloading to App Storage instead.",
                    )
                }
            }
        }

        val privatePart = privateStagingPartFile(id)
        val privateTarget = ModelRegistry.modelFile(modelsDir, id)
        val existing = if (privatePart.isFile && privatePart.length() > 0L) privatePart.length() else 0L
        return DownloadTarget.DirectFile(
            partFile = privatePart,
            finalFile = privateTarget,
            location = ModelStorageLocation.APP_PRIVATE,
            existingBytes = existing,
        )
    }

    private class AppendModeUnsupportedException(cause: Throwable) : IOException("Append mode not supported", cause)

    private suspend fun writeStreamToDownloadTarget(
        target: DownloadTarget,
        input: InputStream,
        appendMode: Boolean,
        totalBytes: Long,
        initialTransferred: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        return when (target) {
            is DownloadTarget.DirectFile -> {
                input.use { stream ->
                    FileOutputStream(target.partFile, appendMode).use { output ->
                        val written = streamWithProgress(stream, output, totalBytes, initialTransferred, onProgress)
                        output.fd.sync()
                        written
                    }
                }
            }

            is DownloadTarget.PendingMediaStore -> {
                val mode = if (appendMode) "wa" else "wt"
                val pfd = try {
                    context.contentResolver.openFileDescriptor(target.mediaUri, mode)
                } catch (e: Throwable) {
                    if (appendMode) throw AppendModeUnsupportedException(e)
                    throw IOException("Unable to open ${SharedModelFolder.DISPLAY_PATH} output stream.", e)
                } ?: if (appendMode) {
                    throw AppendModeUnsupportedException(IOException("Null file descriptor for mode $mode"))
                } else {
                    throw IOException("Unable to open ${SharedModelFolder.DISPLAY_PATH} output stream.")
                }

                pfd.use { descriptor ->
                    input.use { stream ->
                        FileOutputStream(descriptor.fileDescriptor).use { output ->
                            val written = streamWithProgress(stream, output, totalBytes, initialTransferred, onProgress)
                            runCatching { output.fd.sync() }
                            written
                        }
                    }
                }
            }
        }
    }

    private fun resetTargetForFreshWrite(target: DownloadTarget) {
        when (target) {
            is DownloadTarget.DirectFile -> {
                if (target.partFile.exists()) target.partFile.delete()
            }

            is DownloadTarget.PendingMediaStore -> {
                runCatching {
                    context.contentResolver.openFileDescriptor(target.mediaUri, "wt")?.close()
                }
            }
        }
    }

    private fun measureTargetBytes(target: DownloadTarget, fallbackBytes: Long): Long {
        return when (target) {
            is DownloadTarget.DirectFile -> target.partFile.length()
            is DownloadTarget.PendingMediaStore -> queryMediaUriPhysicalSize(target.mediaUri) ?: fallbackBytes
        }
    }

    private fun deleteDownloadTarget(target: DownloadTarget) {
        when (target) {
            is DownloadTarget.DirectFile -> {
                if (target.partFile.exists()) target.partFile.delete()
            }

            is DownloadTarget.PendingMediaStore -> {
                runCatching { context.contentResolver.delete(target.mediaUri, null, null) }
            }
        }
    }

    private suspend fun finalizeDownloadTarget(
        id: ModelId,
        spec: ModelSpec,
        target: DownloadTarget,
    ): ResolvedModelFile {
        return when (target) {
            is DownloadTarget.DirectFile -> {
                movePartToTarget(target.partFile, target.finalFile)
                if (target.location == ModelStorageLocation.SHARED_DOWNLOADS) {
                    scanSharedFile(target.finalFile)
                    deletePrivateCopyIfExists(id)
                }
                ResolvedModelFile(target.finalFile, target.location)
            }

            is DownloadTarget.PendingMediaStore -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    throw IOException("MediaStore Downloads requires Android 10 or newer.")
                }
                finalizePendingSharedDownloadUri(target.mediaUri)
                val finalDisplayName = queryUriNameAndSize(target.mediaUri).first
                val resolvedSharedDir = SharedModelResolver.resolveExistingDirectory(sharedModelsDir) ?: sharedModelsDir
                val sharedFile = File(resolvedSharedDir, spec.fileName)
                val collided = SharedModelResolver.isMediaStoreNameCollision(spec.fileName, finalDisplayName)
                if (!collided && SharedModelResolver.isReadableValidModelFile(sharedFile, MIN_VALID_MODEL_BYTES)) {
                    deletePrivateCopyIfExists(id)
                    ResolvedModelFile(sharedFile, ModelStorageLocation.SHARED_DOWNLOADS)
                } else {
                    Log.w(
                        TAG,
                        "Published MediaStore file for $id collided=$collided (actual=$finalDisplayName) " +
                            "or was unreadable via FUSE; copying to App Storage fallback.",
                    )
                    val privateTarget = copyMediaUriToPrivateFallback(target.mediaUri, spec)
                    runCatching { context.contentResolver.delete(target.mediaUri, null, null) }
                    ResolvedModelFile(privateTarget, ModelStorageLocation.APP_PRIVATE)
                }
            }
        }
    }

    private suspend fun copyMediaUriToPrivateFallback(mediaUri: Uri, spec: ModelSpec): File {
        val partFile = File(modelsDir, "${spec.fileName}.part")
        val targetFile = File(modelsDir, spec.fileName)
        try {
            val input = context.contentResolver.openInputStream(mediaUri)
                ?: throw IOException("Unable to read downloaded model file.")
            val totalBytes = queryMediaUriPhysicalSize(mediaUri) ?: spec.approxSizeBytes
            input.use { stream ->
                streamToFile(stream, partFile, totalBytes) { _, _ -> }
            }
            movePartToTarget(partFile, targetFile)
            return targetFile
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    private fun privateStagingPartFile(id: ModelId): File =
        File(modelsDir, "${ModelRegistry.specFor(id).fileName}.part")

    private suspend fun streamToFile(
        input: InputStream,
        partFile: File,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        FileOutputStream(partFile).use { output ->
            val written = streamWithProgress(input, output, totalBytes, 0L, onProgress)
            output.fd.sync()
            return written
        }
    }

    private suspend fun streamWithProgress(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
        initialTransferred: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long = coroutineScope {
        val buffer = ByteArray(BUFFER_SIZE)
        var transferred = initialTransferred
        var lastReportedPct = -1
        while (true) {
            ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            transferred += read
            val pct = if (totalBytes > 0L) {
                ((transferred.toDouble() / totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else {
                0
            }
            if (pct != lastReportedPct) {
                lastReportedPct = pct
                onProgress(transferred, totalBytes)
            }
        }
        output.flush()
        transferred
    }

    private fun movePartToTarget(partFile: File, targetFile: File) {
        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) targetFile.delete()
        if (partFile.renameTo(targetFile)) return

        // Cross-filesystem move: copy to a sibling .tmp first and atomically rename in-place.
        val siblingTmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            if (siblingTmp.exists()) siblingTmp.delete()
            partFile.copyTo(siblingTmp, overwrite = true)
            if (targetFile.exists()) targetFile.delete()
            if (!siblingTmp.renameTo(targetFile)) {
                throw IOException("Unable to finalize model file ${targetFile.name}.")
            }
            partFile.delete()
        } catch (t: Throwable) {
            siblingTmp.delete()
            throw t
        }
    }

    private fun deletePrivateCopyIfExists(id: ModelId) {
        val privateFile = ModelRegistry.modelFile(modelsDir, id)
        if (privateFile.exists()) {
            privateFile.delete()
        }
    }

    private fun scanSharedFile(file: File) {
        runCatching {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf(MODEL_MIME_TYPE),
                null,
            )
        }
    }

    private sealed interface SharedInsertResult {
        data class Created(val uri: Uri) : SharedInsertResult
        data object NameCollision : SharedInsertResult
        data object Failed : SharedInsertResult
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun findOwnedPendingMediaStoreEntry(fileName: String): Pair<Uri, Long>? {
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND " +
            "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND " +
            "${MediaStore.Downloads.IS_PENDING} = 1"
        val args = arrayOf(fileName, "$sharedRelativePath%")

        val matches = mutableListOf<Pair<Uri, Long>>()
        runCatching {
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val queryArgs = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    queryArgs,
                    null,
                )
            } else {
                @Suppress("DEPRECATION")
                val collection = MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Downloads._ID),
                    selection,
                    args,
                    null,
                )
            }
            cursor?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Downloads._ID)
                if (idIdx < 0) return@use
                while (c.moveToNext()) {
                    val rowId = c.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, rowId)
                    val size = queryMediaUriPhysicalSize(uri) ?: 0L
                    matches.add(uri to size)
                }
            }
        }
        if (matches.isEmpty()) return null

        val best = matches.maxBy { it.second }
        matches.filter { it.first != best.first }.forEach { (staleUri, _) ->
            runCatching { context.contentResolver.delete(staleUri, null, null) }
        }
        return best
    }

    private fun queryMediaUriPhysicalSize(uri: Uri): Long? {
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                pfd.statSize.takeIf { it >= 0L }
            }
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createNonCollidingSharedDownloadUri(fileName: String): SharedInsertResult {
        deleteOwnedMediaStoreEntry(fileName)

        // Probe with an immediate 0-byte non-pending entry first so MediaStore resolves any
        // filename collision ("model (1).litertlm") against another app's file in <5ms BEFORE
        // streaming hundreds of MB or GB.
        val probeValues = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MODEL_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, sharedRelativePath)
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        val probeUri = runCatching {
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, probeValues)
        }.getOrNull() ?: return SharedInsertResult.Failed

        val probedName = queryUriNameAndSize(probeUri).first
        runCatching { context.contentResolver.delete(probeUri, null, null) }
        if (SharedModelResolver.isMediaStoreNameCollision(fileName, probedName)) {
            return SharedInsertResult.NameCollision
        }

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MODEL_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, sharedRelativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching {
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return SharedInsertResult.Failed

        val assignedName = queryUriNameAndSize(uri).first
        if (SharedModelResolver.isMediaStoreNameCollision(fileName, assignedName)) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return SharedInsertResult.NameCollision
        }
        return SharedInsertResult.Created(uri)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun finalizePendingSharedDownloadUri(uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        context.contentResolver.update(uri, values, null, null)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun deleteOwnedMediaStoreEntry(fileName: String, pendingOnly: Boolean = false) {
        val selection = if (pendingOnly) {
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.IS_PENDING} = 1"
        } else {
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        }
        val args = arrayOf(fileName, "$sharedRelativePath%")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val extras = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, extras)
            } else {
                @Suppress("DEPRECATION")
                val collection = MediaStore.setIncludePending(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
                context.contentResolver.delete(collection, selection, args)
            }
        }
    }

    private fun queryUriNameAndSize(uri: Uri): Pair<String?, Long?> {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    cursor.getLong(sizeIdx).takeIf { it > 0L }
                } else {
                    null
                }
                name to size
            } ?: (null to null)
        }.getOrDefault(null to null)
    }

    private fun openFollowingRedirects(
        urlString: String,
        hfToken: String,
        rangeStart: Long = 0L,
    ): HttpURLConnection {
        var currentUrl = URL(urlString)
        var redirects = 0
        while (redirects < 5) {
            if (!currentUrl.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Only HTTPS URLs are allowed for model downloads.")
            }
            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                requestMethod = "GET"
                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
                val host = currentUrl.host.lowercase(Locale.ROOT)
                val isTrustedHfHost = host == "huggingface.co" || host.endsWith(".huggingface.co")
                if (hfToken.isNotBlank() && isTrustedHfHost) {
                    setRequestProperty("Authorization", "Bearer $hfToken")
                }
            }
            val code = try {
                conn.responseCode
            } catch (t: Throwable) {
                conn.disconnect()
                throw t
            }
            if (code in listOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308,
                )
            ) {
                val location = conn.getHeaderField("Location") ?: return conn
                conn.disconnect()
                currentUrl = URL(currentUrl, location)
                redirects++
            } else {
                return conn
            }
        }
        throw IOException("Too many redirects while downloading model.")
    }

    private fun scanLocalStates(): Map<ModelId, ModelFileState> =
        ModelRegistry.all.associate { it.id to inspectFileState(it.id) }

    private fun inspectFileState(id: ModelId): ModelFileState {
        val resolved = resolveReadyModel(id)
        return if (resolved != null) {
            ModelFileState.Ready(
                fileSizeBytes = resolved.file.length(),
                location = resolved.location,
            )
        } else {
            ModelFileState.NotDownloaded
        }
    }

    private fun isValidModelFile(file: File): Boolean =
        file.exists() && file.isFile && file.length() >= MIN_VALID_MODEL_BYTES

    private fun cleanupPartFiles(id: ModelId) {
        val spec = ModelRegistry.specFor(id)
        val partName = "${spec.fileName}.part"
        File(modelsDir, partName).let { if (it.exists()) it.delete() }
        runCatching {
            File(sharedModelsDir, partName).let { if (it.exists()) it.delete() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            deleteOwnedMediaStoreEntry(spec.fileName, pendingOnly = true)
        }
    }

    private fun updateState(id: ModelId, state: ModelFileState) {
        _modelStates.update { it + (id to state) }
    }
}
