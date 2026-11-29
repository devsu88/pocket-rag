package com.pocketrag.app.ai

import android.content.Context
import android.net.Uri
import android.util.Log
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
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages downloading, importing via SAF, verifying, and deleting `.litertlm` model weights
 * inside app-private `filesDir/models/`. Network access is strictly limited to user-initiated
 * model downloads; no user data is ever transmitted.
 */
@Singleton
class ModelDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: PreferencesRepository,
) {
    companion object {
        private const val TAG = "ModelDownloadManager"
        private const val MODELS_DIR_NAME = "models"
        private const val BUFFER_SIZE = 64 * 1024
        private const val MIN_VALID_MODEL_BYTES = 1024L * 1024L // 1 MB sanity floor
    }

    val modelsDir: File = File(context.filesDir, MODELS_DIR_NAME).apply { mkdirs() }

    private val _modelStates = MutableStateFlow<Map<ModelId, ModelFileState>>(scanLocalStates())
    val modelStates: StateFlow<Map<ModelId, ModelFileState>> = _modelStates.asStateFlow()

    private val activeJobs = ConcurrentHashMap<ModelId, Job>()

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

    fun getReadyModelFile(id: ModelId): File? {
        val file = ModelRegistry.modelFile(modelsDir, id)
        return if (isValidModelFile(file)) file else null
    }

    fun isModelReady(id: ModelId): Boolean = getReadyModelFile(id) != null

    fun cancelTransfer(id: ModelId) {
        activeJobs.remove(id)?.cancel()
        cleanupPartFile(id)
        updateState(id, inspectFileState(id))
    }

    suspend fun downloadModel(
        id: ModelId,
        customUrl: String? = null,
    ): Result<File> = coroutineScope {
        val spec = ModelRegistry.specFor(id)
        val urlString = customUrl?.takeIf { it.isNotBlank() } ?: spec.defaultDownloadUrl
        val targetFile = ModelRegistry.modelFile(modelsDir, id)
        val partFile = File(modelsDir, "${spec.fileName}.part")

        var result: Result<File> = Result.failure(IllegalStateException("Download did not complete"))
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                modelsDir.mkdirs()
                val hfToken = preferencesRepository.getSnapshot().huggingFaceToken
                updateState(id, ModelFileState.Downloading(0f, 0L, spec.approxSizeBytes))

                val connection = openFollowingRedirects(urlString, hfToken)
                try {
                    val code = connection.responseCode
                    if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                        val msg = if (spec.mayRequireHfToken) {
                            "Access denied (HTTP $code). Accept the Gemma license on Hugging Face and add your HF token in Settings, or import the .litertlm file locally."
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
                    var downloaded = 0L
                    var lastReportedPct = -1

                    connection.inputStream.use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val progress = if (totalBytes > 0L) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                val pct = (progress * 100).toInt()
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    updateState(id, ModelFileState.Downloading(progress, downloaded, totalBytes))
                                }
                            }
                            output.fd.sync()
                        }
                    }

                    if (!isValidModelFile(partFile)) {
                        partFile.delete()
                        val msg = "Downloaded file failed integrity check (too small to be a valid .litertlm model)."
                        updateState(id, ModelFileState.Error(msg))
                        result = Result.failure(IOException(msg))
                        return@launch
                    }

                    if (targetFile.exists()) targetFile.delete()
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }
                    updateState(id, ModelFileState.Ready(targetFile.length()))
                    result = Result.success(targetFile)
                } finally {
                    connection.disconnect()
                }
            } catch (ce: CancellationException) {
                partFile.delete()
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Model download failed for $id: ${t.javaClass.simpleName}")
                partFile.delete()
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
        val targetFile = ModelRegistry.modelFile(modelsDir, id)
        val partFile = File(modelsDir, "${spec.fileName}.part")

        var result: Result<File> = Result.failure(IllegalStateException("Import did not complete"))
        activeJobs.remove(id)?.cancel()

        lateinit var job: Job
        job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                modelsDir.mkdirs()
                updateState(id, ModelFileState.Importing(0f))
                val totalBytes = context.contentResolver.openAssetFileDescriptor(sourceUri, "r")
                    ?.use { it.length }
                    ?.takeIf { it > 0L }
                    ?: spec.approxSizeBytes

                val inputStream = context.contentResolver.openInputStream(sourceUri)
                    ?: throw IOException("Unable to open selected file.")

                var copied = 0L
                var lastPct = -1
                inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            copied += read
                            val progress = if (totalBytes > 0L) {
                                (copied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            val pct = (progress * 100).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                updateState(id, ModelFileState.Importing(progress))
                            }
                        }
                        output.fd.sync()
                    }
                }

                if (!isValidModelFile(partFile)) {
                    partFile.delete()
                    val msg = "Selected file is too small or invalid for ${spec.shortName}."
                    updateState(id, ModelFileState.Error(msg))
                    result = Result.failure(IOException(msg))
                    return@launch
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                updateState(id, ModelFileState.Ready(targetFile.length()))
                result = Result.success(targetFile)
            } catch (ce: CancellationException) {
                partFile.delete()
                updateState(id, inspectFileState(id))
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Model import failed for $id: ${t.javaClass.simpleName}")
                partFile.delete()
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

    suspend fun deleteModel(id: ModelId) = withContext(Dispatchers.IO) {
        activeJobs.remove(id)?.cancel()
        cleanupPartFile(id)
        val file = ModelRegistry.modelFile(modelsDir, id)
        if (file.exists()) {
            file.delete()
        }
        updateState(id, ModelFileState.NotDownloaded)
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
        val file = ModelRegistry.modelFile(modelsDir, id)
        return if (isValidModelFile(file)) {
            ModelFileState.Ready(file.length())
        } else {
            ModelFileState.NotDownloaded
        }
    }

    private fun isValidModelFile(file: File): Boolean =
        file.exists() && file.isFile && file.length() >= MIN_VALID_MODEL_BYTES

    private fun cleanupPartFile(id: ModelId) {
        val partFile = File(modelsDir, "${ModelRegistry.specFor(id).fileName}.part")
        if (partFile.exists()) partFile.delete()
    }

    private fun updateState(id: ModelId, state: ModelFileState) {
        _modelStates.update { it + (id to state) }
    }
}
