package com.germantranslator.overlay

import android.graphics.Bitmap
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

internal data class TranslationResult(
    val originalText: String,
    val translatedText: String,
)

internal class ModelDownloadException(cause: Throwable) :
    Exception("The German translation model could not be downloaded.", cause)

/**
 * ML Kit OCR and translation both execute on-device.
 * Clients are instantiated lazily on demand and can be released during idle periods
 * via [releaseIdleResources] without permanently closing this helper.
 */
internal class TranslatorHelper {
    private val lock = Any()
    private var recognizer: TextRecognizer? = null
    private var translator: Translator? = null
    private var closed = false

    private val germanModel = TranslateRemoteModel.Builder(TranslateLanguage.GERMAN).build()

    suspend fun translateBitmap(
        bitmap: Bitmap,
        onStatus: suspend (String) -> Unit,
    ): TranslationResult? {
        onStatus("Reading German text…")
        val recognizedText = getOrCreateRecognizer().process(InputImage.fromBitmap(bitmap, 0)).await()
        val original = recognizedText.textBlocks
            .joinToString(separator = "\n") { it.text.trim() }
            .trim()

        if (original.isBlank()) return null

        val germanModelAvailable = try {
            RemoteModelManager.getInstance().isModelDownloaded(germanModel).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // downloadModelIfNeeded below is the authoritative check and can recover
            // if the model manager's status query is temporarily unavailable.
            false
        }

        if (!germanModelAvailable) {
            onStatus("Downloading German model… (about 20 MB)")
        } else {
            onStatus("Preparing translation model…")
        }

        val activeTranslator = getOrCreateTranslator()
        try {
            activeTranslator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw ModelDownloadException(error)
        }

        onStatus("Translating…")
        val translated = activeTranslator.translate(original).await()
        return TranslationResult(originalText = original, translatedText = translated)
    }

    /** Frees native ML Kit OCR and translation clients when the overlay has been idle. */
    fun releaseIdleResources() {
        val oldRecognizer: TextRecognizer?
        val oldTranslator: Translator?
        synchronized(lock) {
            oldRecognizer = recognizer
            oldTranslator = translator
            recognizer = null
            translator = null
        }
        oldRecognizer?.close()
        oldTranslator?.close()
    }

    fun close() {
        val oldRecognizer: TextRecognizer?
        val oldTranslator: Translator?
        synchronized(lock) {
            if (closed) return
            closed = true
            oldRecognizer = recognizer
            oldTranslator = translator
            recognizer = null
            translator = null
        }
        oldRecognizer?.close()
        oldTranslator?.close()
    }

    private fun getOrCreateRecognizer(): TextRecognizer = synchronized(lock) {
        check(!closed) { "TranslatorHelper has been closed." }
        recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
            recognizer = it
        }
    }

    private fun getOrCreateTranslator(): Translator = synchronized(lock) {
        check(!closed) { "TranslatorHelper has been closed." }
        translator ?: Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.GERMAN)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build(),
        ).also {
            translator = it
        }
    }
}
