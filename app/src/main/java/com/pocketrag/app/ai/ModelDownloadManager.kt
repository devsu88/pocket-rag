package com.pocketrag.app.ai

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages downloading, shared-folder discovery, SAF importing, migrating, verifying, and deleting
 * `.litertlm` model weights.
 *
 * Downloads target the public shared folder `Downloads/LiteRT-LM` so other local-AI apps
 * (e.g., Edge Copilot, AI Edge Gallery) can discover or import the same `.litertlm` weights
 * without re-downloading. When optional All Files Access (`MANAGE_EXTERNAL_STORAGE`) is granted,
 * PocketRAG directly auto-discovers and loads models placed in `Downloads/LiteRT-LM` by any app
 * with zero file duplication; otherwise it uses `MediaStore.Downloads` and falls back seamlessly
 * to app-private `filesDir/models/` + SAF import.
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

    fun hasSharedFolderDirectAccess(): Boolean = when {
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

    fun refreshStates() {
        val current = _modelStates.value
        _modelStates.value = ModelRegistry.all.associate { spec ->
            val existing = current[spec.id]
            val state = if (existing is ModelFileState.Downloading || existing is ModelFileState.Importing) {
                existing
            } else {
                inspectFileState(spec.id)
            }
            spec.id to state
        }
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
        activeJobs.remove(id)?.cancel()
        cleanupPartFiles(id)
        updateState(id, inspectFileState(id))
    }

    suspend fun downloadModel(
        id: ModelId,
        customUrl: String? = null,
    ): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)
        val urlString = customUrl?.takeIf { it.isNotBlank() } ?: spec.defaultDownloadUrl

        var result: Result<File> = Result.failure(IllegalStateException("Download did not complete"))
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var pendingMediaUri: Uri? = null
            var activePartFile: File? = null
            try {
                modelsDir.mkdirs()
                val hfToken = preferencesRepository.getSnapshot().huggingFaceToken
                updateState(id, ModelFileState.Downloading(0f, 0L, spec.approxSizeBytes))

                val connection = openFollowingRedirects(urlString, hfToken)
                try {
                    val code = connection.responseCode
                    if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                        val msg = if (spec.mayRequireHfToken) {
                            "Access denied (HTTP $code). Accept the Gemma license on Hugging Face and add your HF token in Settings, or place the .litertlm file in ${SharedModelFolder.DISPLAY_PATH}."
                        } else {
                            "Access denied (HTTP $code). Check your Hugging Face token or import the .litertlm file locally."
                        }
                        updateState(id, ModelFileState.Error(msg))
                        result = Result.failure(IOException(msg))
                        return@launch
                    }
                    if (code !in 200..299) {
                        val msg = "Download failed (HTTP $code). Verify network connectivity or import locally."
                        updateState(id, ModelFileState.Error(msg))
                        result = Result.failure(IOException(msg))
                        return@launch
                    }

                    val totalBytes = connection.contentLengthLong.takeIf { it > 0L } ?: spec.approxSizeBytes
                    val onProgress: (Long, Long) -> Unit = { downloaded, total ->
                        val progress = if (total > 0L) {
                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        updateState(id, ModelFileState.Downloading(progress, downloaded, total))
                    }

                    val finalResolved: ResolvedModelFile = when {
                        hasSharedFolderDirectAccess() -> {
                            sharedModelsDir.mkdirs()
                            val partFile = File(sharedModelsDir, "${spec.fileName}.part")
                            activePartFile = partFile
                            val targetFile = File(sharedModelsDir, spec.fileName)
                            connection.inputStream.use { input ->
                                streamToFile(input, partFile, totalBytes, onProgress)
                            }
                            if (!isValidModelFile(partFile)) {
                                partFile.delete()
                                throw IOException("Downloaded file failed integrity check (too small to be a valid .litertlm model).")
                            }
                            movePartToTarget(partFile, targetFile)
                            activePartFile = null
                            scanSharedFile(targetFile)
                            deletePrivateCopyIfExists(id)
                            ResolvedModelFile(targetFile, ModelStorageLocation.SHARED_DOWNLOADS)
                        }

                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                            val mediaUri = createPendingSharedDownloadUri(spec.fileName)
                                ?: throw IOException("Unable to create file in ${SharedModelFolder.DISPLAY_PATH}.")
                            pendingMediaUri = mediaUri
                            val writtenBytes = connection.inputStream.use { input ->
                                context.contentResolver.openOutputStream(mediaUri, "w")?.use { output ->
                                    streamWithProgress(input, output, totalBytes, onProgress)
                                } ?: throw IOException("Unable to open output stream in ${SharedModelFolder.DISPLAY_PATH}.")
                            }
                            if (writtenBytes < MIN_VALID_MODEL_BYTES) {
                                runCatching { context.contentResolver.delete(mediaUri, null, null) }
                                pendingMediaUri = null
                                throw IOException("Downloaded file failed integrity check (too small to be a valid .litertlm model).")
                            }
                            finalizePendingSharedDownloadUri(mediaUri)
                            pendingMediaUri = null

                            val sharedFile = File(sharedModelsDir, spec.fileName)
                            if (SharedModelResolver.isReadableValidModelFile(sharedFile, MIN_VALID_MODEL_BYTES)) {
                                deletePrivateCopyIfExists(id)
                                ResolvedModelFile(sharedFile, ModelStorageLocation.SHARED_DOWNLOADS)
                            } else {
                                // Shared copy is saved in Downloads/LiteRT-LM for other apps;
                                // keep a readable private copy if OEM FUSE blocks direct reads.
                                val privateFile = copyMediaUriToPrivate(mediaUri, spec, totalBytes)
                                ResolvedModelFile(privateFile, ModelStorageLocation.APP_PRIVATE)
                            }
                        }

                        else -> {
                            val partFile = File(modelsDir, "${spec.fileName}.part")
                            activePartFile = partFile
                            val targetFile = ModelRegistry.modelFile(modelsDir, id)
                            connection.inputStream.use { input ->
                                streamToFile(input, partFile, totalBytes, onProgress)
                            }
                            if (!isValidModelFile(partFile)) {
                                partFile.delete()
                                throw IOException("Downloaded file failed integrity check (too small to be a valid .litertlm model).")
                            }
                            movePartToTarget(partFile, targetFile)
                            activePartFile = null
                            ResolvedModelFile(targetFile, ModelStorageLocation.APP_PRIVATE)
                        }
                    }

                    updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                    result = Result.success(finalResolved.file)
                } finally {
                    connection.disconnect()
                }
            } catch (ce: CancellationException) {
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Model download failed for $id: ${t.javaClass.simpleName}")
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                val msg = t.message ?: "Download failed due to a network or storage error."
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

    suspend fun importModelFromUri(id: ModelId, sourceUri: Uri): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)

        var result: Result<File> = Result.failure(IllegalStateException("Import did not complete"))
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var activePartFile: File? = null
            var pendingMediaUri: Uri? = null
            try {
                modelsDir.mkdirs()
                updateState(id, ModelFileState.Importing(0f))

                val (displayName, queriedSize) = queryUriNameAndSize(sourceUri)
                val totalBytes = queriedSize
                    ?: context.contentResolver.openAssetFileDescriptor(sourceUri, "r")
                        ?.use { it.length }
                        ?.takeIf { it > 0L }
                    ?: spec.approxSizeBytes

                // Zero-copy fast path: if direct shared-folder access is granted and the selected
                // file already exists in Downloads/LiteRT-LM with the same name and size, reuse it in place.
                if (hasSharedFolderDirectAccess() && displayName != null) {
                    val existingInShared = File(sharedModelsDir, displayName)
                    if (
                        SharedModelResolver.matchesSpecFileName(spec, displayName) &&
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

                val finalResolved: ResolvedModelFile = when {
                    hasSharedFolderDirectAccess() -> {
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
                    }

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                        // Publish into Downloads/LiteRT-LM via MediaStore so other local-AI apps
                        // can reuse it; fall back to private storage if FUSE blocks direct reads.
                        val mediaUri = createPendingSharedDownloadUri(spec.fileName)
                        if (mediaUri != null) {
                            pendingMediaUri = mediaUri
                            val copiedBytes = inputStream.use { input ->
                                context.contentResolver.openOutputStream(mediaUri, "w")?.use { output ->
                                    streamWithProgress(input, output, totalBytes, onProgress)
                                } ?: throw IOException("Unable to write to ${SharedModelFolder.DISPLAY_PATH}.")
                            }
                            if (copiedBytes < MIN_VALID_MODEL_BYTES) {
                                runCatching { context.contentResolver.delete(mediaUri, null, null) }
                                pendingMediaUri = null
                                throw IOException("Selected file is too small or invalid for ${spec.shortName}.")
                            }
                            finalizePendingSharedDownloadUri(mediaUri)
                            pendingMediaUri = null

                            val sharedFile = File(sharedModelsDir, spec.fileName)
                            if (SharedModelResolver.isReadableValidModelFile(sharedFile, MIN_VALID_MODEL_BYTES)) {
                                deletePrivateCopyIfExists(id)
                                ResolvedModelFile(sharedFile, ModelStorageLocation.SHARED_DOWNLOADS)
                            } else {
                                val privateFile = copyMediaUriToPrivate(mediaUri, spec, copiedBytes)
                                ResolvedModelFile(privateFile, ModelStorageLocation.APP_PRIVATE)
                            }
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
                    }

                    else -> {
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
                }

                updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                result = Result.success(finalResolved.file)
            } catch (ce: CancellationException) {
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Model import failed for $id: ${t.javaClass.simpleName}")
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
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
     */
    suspend fun moveModelToSharedFolder(id: ModelId): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)
        val privateFile = ModelRegistry.modelFile(modelsDir, id)
        if (!isValidModelFile(privateFile)) {
            return@coroutineScope Result.failure(IOException("${spec.shortName} is not in app-private storage."))
        }

        var result: Result<File> = Result.failure(IllegalStateException("Migration did not complete"))
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            var activePartFile: File? = null
            var pendingMediaUri: Uri? = null
            try {
                val totalBytes = privateFile.length()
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
                        val mediaUri = createPendingSharedDownloadUri(spec.fileName)
                            ?: throw IOException("Unable to create file in ${SharedModelFolder.DISPLAY_PATH}.")
                        pendingMediaUri = mediaUri
                        FileInputStream(privateFile).use { input ->
                            context.contentResolver.openOutputStream(mediaUri, "w")?.use { output ->
                                streamWithProgress(input, output, totalBytes, onProgress)
                            } ?: throw IOException("Unable to write to ${SharedModelFolder.DISPLAY_PATH}.")
                        }
                        finalizePendingSharedDownloadUri(mediaUri)
                        pendingMediaUri = null

                        val sharedFile = File(sharedModelsDir, spec.fileName)
                        if (SharedModelResolver.isReadableValidModelFile(sharedFile, MIN_VALID_MODEL_BYTES)) {
                            privateFile.delete()
                            ResolvedModelFile(sharedFile, ModelStorageLocation.SHARED_DOWNLOADS)
                        } else {
                            ResolvedModelFile(privateFile, ModelStorageLocation.APP_PRIVATE)
                        }
                    }

                    else -> throw IOException("Grant storage permission to move models to ${SharedModelFolder.DISPLAY_PATH}.")
                }

                updateState(id, ModelFileState.Ready(finalResolved.file.length(), finalResolved.location))
                result = Result.success(finalResolved.file)
            } catch (ce: CancellationException) {
                activePartFile?.delete()
                pendingMediaUri?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Move to shared folder failed for $id: ${t.javaClass.simpleName}")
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
        activeJobs.remove(id)?.cancel()
        cleanupPartFiles(id)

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

    private suspend fun streamToFile(
        input: InputStream,
        partFile: File,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        FileOutputStream(partFile).use { output ->
            val written = streamWithProgress(input, output, totalBytes, onProgress)
            output.fd.sync()
            return written
        }
    }

    private suspend fun streamWithProgress(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Long = coroutineScope {
        val buffer = ByteArray(BUFFER_SIZE)
        var transferred = 0L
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
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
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

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createPendingSharedDownloadUri(fileName: String): Uri? {
        deleteOwnedMediaStoreEntry(fileName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MODEL_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, sharedRelativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return runCatching {
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun finalizePendingSharedDownloadUri(uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        context.contentResolver.update(uri, values, null, null)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun deleteOwnedMediaStoreEntry(fileName: String) {
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(fileName, "$sharedRelativePath%")
        runCatching {
            context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, selection, args)
        }
    }

    private suspend fun copyMediaUriToPrivate(mediaUri: Uri, spec: ModelSpec, totalBytes: Long): File {
        val partFile = File(modelsDir, "${spec.fileName}.part")
        val targetFile = File(modelsDir, spec.fileName)
        try {
            val input = context.contentResolver.openInputStream(mediaUri)
                ?: throw IOException("Unable to read downloaded model file.")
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

    private fun openFollowingRedirects(urlString: String, hfToken: String): HttpURLConnection {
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
                val host = currentUrl.host.lowercase()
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
        val partName = "${ModelRegistry.specFor(id).fileName}.part"
        File(modelsDir, partName).let { if (it.exists()) it.delete() }
        runCatching {
            File(sharedModelsDir, partName).let { if (it.exists()) it.delete() }
        }
    }

    private fun updateState(id: ModelId, state: ModelFileState) {
        _modelStates.update { it + (id to state) }
    }
}
