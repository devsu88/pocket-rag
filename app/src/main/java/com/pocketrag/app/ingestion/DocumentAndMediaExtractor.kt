package com.pocketrag.app.ingestion

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

data class MediaBucketInfo(
    val bucketName: String,
    val itemCount: Int,
)

data class DiscoveredPhoto(
    val uri: Uri,
    val title: String,
    val folderBucket: String,
    val timestampMillis: Long,
)

data class DiscoveredDocument(
    val uri: Uri,
    val title: String,
    val folderBucket: String,
    val mimeType: String,
    val timestampMillis: Long,
)

/**
 * Extracts local photos via [MediaStore] and local PDF/TXT/MD documents via Android's
 * Storage Access Framework (SAF). PDF extraction uses a hybrid strategy: fast native
 * text extraction via `pdfbox-android` with automatic [PdfRenderer] + ML Kit OCR fallback
 * on scanned or image-only pages.
 */
@Singleton
class DocumentAndMediaExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ocrProcessor: OcrProcessor,
) {
    companion object {
        private const val MIN_NATIVE_PDF_PAGE_CHARS = 25
        private const val PDF_OCR_MAX_EDGE_PX = 1280
        private const val MAX_PDF_PAGES_PER_FILE = 120
        private val SCREENSHOT_BUCKET_HINTS = listOf(
            "screenshot",
            "receipt",
            "scan",
            "invoice",
            "document",
            "camscanner",
            "adobe scan",
        )
    }

    private val pdfBoxInitialized = AtomicBoolean(false)

    fun hasPhotoPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isLikelyScreenshotOrReceipt(folderBucket: String, title: String): Boolean {
        val haystack = "${folderBucket.lowercase()} ${title.lowercase()}"
        return SCREENSHOT_BUCKET_HINTS.any { haystack.contains(it) }
    }

    suspend fun discoverPhotoBuckets(): List<MediaBucketInfo> = withContext(Dispatchers.IO) {
        if (!hasPhotoPermission()) return@withContext emptyList()
        val counts = linkedMapOf<String, Int>()
        val projection = arrayOf(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                if (bucketCol < 0) return@use
                while (cursor.moveToNext()) {
                    val bucket = cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "Camera"
                    counts[bucket] = (counts[bucket] ?: 0) + 1
                }
            }
        }
        counts.entries
            .map { MediaBucketInfo(it.key, it.value) }
            .sortedByDescending { it.itemCount }
    }

    suspend fun discoverPhotos(enabledBuckets: Set<String>): List<DiscoveredPhoto> =
        withContext(Dispatchers.IO) {
            if (!hasPhotoPermission()) return@withContext emptyList()
            val results = mutableListOf<DiscoveredPhoto>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.DATE_ADDED,
            )
            runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                    val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                    val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)

                    while (cursor.moveToNext()) {
                        val bucket = cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "Camera"
                        if (enabledBuckets.isNotEmpty() && bucket !in enabledBuckets) continue
                        val id = cursor.getLong(idCol)
                        val title = cursor.getString(nameCol)?.takeIf { it.isNotBlank() } ?: "Photo_$id"
                        val tsSeconds = cursor.getLong(modifiedCol).takeIf { it > 0L }
                            ?: cursor.getLong(addedCol)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id,
                        )
                        results.add(
                            DiscoveredPhoto(
                                uri = uri,
                                title = title,
                                folderBucket = bucket,
                                timestampMillis = tsSeconds * 1000L,
                            ),
                        )
                    }
                }
            }
            results
        }

    suspend fun discoverDocuments(safTreeUriStrings: Set<String>): List<DiscoveredDocument> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<DiscoveredDocument>()
            for (treeUriStr in safTreeUriStrings) {
                val treeUri = runCatching { Uri.parse(treeUriStr) }.getOrNull() ?: continue
                val root = DocumentFile.fromTreeUri(context, treeUri) ?: continue
                if (!root.exists() || !root.canRead()) continue
                val folderName = root.name?.takeIf { it.isNotBlank() } ?: "Documents"
                collectDocumentsRecursive(root, folderName, results, depth = 0)
            }
            results
        }

    private fun collectDocumentsRecursive(
        dir: DocumentFile,
        folderBucket: String,
        out: MutableList<DiscoveredDocument>,
        depth: Int,
    ) {
        if (depth > 4) return
        val children = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
        for (file in children) {
            if (file.isDirectory) {
                collectDocumentsRecursive(file, file.name ?: folderBucket, out, depth + 1)
            } else if (file.isFile && file.canRead()) {
                val name = file.name ?: continue
                val lower = name.lowercase()
                val mime = file.type ?: ""
                val isSupported = lower.endsWith(".pdf") ||
                    lower.endsWith(".txt") ||
                    lower.endsWith(".md") ||
                    mime == "application/pdf" ||
                    mime.startsWith("text/")
                if (isSupported) {
                    out.add(
                        DiscoveredDocument(
                            uri = file.uri,
                            title = name,
                            folderBucket = folderBucket,
                            mimeType = mime.ifEmpty {
                                if (lower.endsWith(".pdf")) "application/pdf" else "text/plain"
                            },
                            timestampMillis = file.lastModified().takeIf { it > 0L }
                                ?: System.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Loads a memory-safe downscaled [Bitmap] for [uri] whose longest edge does not exceed
     * [maxEdgePx]. Caller is responsible for recycling the returned bitmap when finished.
     */
    suspend fun loadDownscaledBitmap(uri: Uri, maxEdgePx: Int = 512): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

                val longest = max(bounds.outWidth, bounds.outHeight)
                var sampleSize = 1
                while (longest / (sampleSize * 2) >= maxEdgePx) {
                    sampleSize *= 2
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                } ?: return@runCatching null

                val decodedLongest = max(decoded.width, decoded.height)
                if (decodedLongest > maxEdgePx) {
                    val scale = maxEdgePx.toFloat() / decodedLongest.toFloat()
                    val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = try {
                        Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                    } catch (t: Throwable) {
                        if (!decoded.isRecycled) decoded.recycle()
                        throw t
                    }
                    if (scaled !== decoded && !decoded.isRecycled) {
                        decoded.recycle()
                    }
                    scaled
                } else {
                    decoded
                }
            }.getOrNull()
        }

    /**
     * Extracts text from a PDF or plain-text SAF document into semantic chunks preserving
     * 1-indexed page numbers.
     */
    suspend fun extractDocumentChunks(doc: DiscoveredDocument): List<DocumentChunk> =
        withContext(Dispatchers.IO) {
            val isPdf = doc.mimeType.equals("application/pdf", ignoreCase = true) ||
                doc.title.lowercase().endsWith(".pdf")
            val pages: List<Pair<Int?, String>> = if (isPdf) {
                extractPdfPagesHybrid(doc.uri)
            } else {
                val text = readPlainText(doc.uri)
                if (text.isBlank()) emptyList() else listOf(null to text)
            }
            TextChunker.chunkPages(pages)
        }

    private suspend fun extractPdfPagesHybrid(uri: Uri): List<Pair<Int?, String>> {
        if (pdfBoxInitialized.compareAndSet(false, true)) {
            runCatching { PDFBoxResourceLoader.init(context) }
        }

        val nativePages = linkedMapOf<Int, String>()
        var pageCount = 0

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                PDDocument.load(inputStream).use { pdfDoc ->
                    pageCount = pdfDoc.numberOfPages.coerceAtMost(MAX_PDF_PAGES_PER_FILE)
                    val stripper = PDFTextStripper()
                    for (page in 1..pageCount) {
                        stripper.startPage = page
                        stripper.endPage = page
                        val extracted = runCatching { stripper.getText(pdfDoc).trim() }.getOrDefault("")
                        nativePages[page] = extracted
                    }
                }
            }
        }

        val pagesNeedingOcr = if (pageCount > 0) {
            (1..pageCount).filter { page ->
                (nativePages[page]?.count { !it.isWhitespace() } ?: 0) < MIN_NATIVE_PDF_PAGE_CHARS
            }
        } else {
            emptyList()
        }

        // Fall back to PdfRenderer + ML Kit OCR for scanned/image-only pages or if PDFBox failed
        if (pagesNeedingOcr.isNotEmpty() || pageCount == 0) {
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val total = renderer.pageCount.coerceAtMost(MAX_PDF_PAGES_PER_FILE)
                        val targetIndices = if (pageCount == 0) {
                            (0 until total).toList()
                        } else {
                            pagesNeedingOcr.map { it - 1 }.filter { it in 0 until total }
                        }
                        for (zeroBasedIdx in targetIndices) {
                            currentCoroutineContext().ensureActive()
                            val ocrText = renderPdfPageAndOcr(renderer, zeroBasedIdx)
                            if (ocrText.isNotBlank()) {
                                nativePages[zeroBasedIdx + 1] = ocrText
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort OCR fallback; native pages already extracted remain available
            }
        }

        return nativePages.entries
            .sortedBy { it.key }
            .filter { it.value.isNotBlank() }
            .map { (pageNum, text) -> pageNum to text }
    }

    private suspend fun renderPdfPageAndOcr(renderer: PdfRenderer, pageIndex: Int): String {
        val page = renderer.openPage(pageIndex)
        var bitmap: Bitmap? = null
        return try {
            val longest = max(page.width, page.height).coerceAtLeast(1)
            val scale = (PDF_OCR_MAX_EDGE_PX.toFloat() / longest.toFloat()).coerceAtMost(2f)
            val width = (page.width * scale).roundToInt().coerceAtLeast(1)
            val height = (page.height * scale).roundToInt().coerceAtLeast(1)
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            ocrProcessor.recognizeText(bitmap)
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            runCatching { page.close() }
        }
    }

    private fun readPlainText(uri: Uri): String = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BufferedReader(InputStreamReader(stream)).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                var total = 0
                val maxChars = 400_000
                while (total < maxChars) {
                    val read = reader.read(buf)
                    if (read == -1) break
                    sb.append(buf, 0, read)
                    total += read
                }
                sb.toString()
            }
        }.orEmpty()
    }.getOrDefault("")

    fun uriExists(uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
    }.getOrDefault(false)
}
