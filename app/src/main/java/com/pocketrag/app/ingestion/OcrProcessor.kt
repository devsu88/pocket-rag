package com.pocketrag.app.ingestion

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs 100% on-device Google ML Kit Text Recognition (OCR) on bitmaps (screenshots,
 * receipts, and scanned PDF pages). Never logs extracted text to protect user privacy.
 */
@Singleton
class OcrProcessor @Inject constructor() {

    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognizeText(bitmap: Bitmap): String = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled) return@withContext ""
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image).await().text.trim()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ""
        }
    }
}
