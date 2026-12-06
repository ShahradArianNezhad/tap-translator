package com.germantranslator.overlay

import android.graphics.Bitmap
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.common.model.DownloadConditions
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

/** ML Kit OCR and translation both execute on-device. */
internal class TranslatorHelper {
    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private val translator: Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.GERMAN)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build(),
    )

    private val germanModel = TranslateRemoteModel.Builder(TranslateLanguage.GERMAN).build()

    suspend fun translateBitmap(
        bitmap: Bitmap,
        onStatus: suspend (String) -> Unit,
    ): TranslationResult? {
        onStatus("Reading German text…")
        val recognizedText = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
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

        try {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw ModelDownloadException(error)
        }

        onStatus("Translating…")
        val translated = translator.translate(original).await()
        return TranslationResult(originalText = original, translatedText = translated)
    }

    fun close() {
        recognizer.close()
        translator.close()
    }
}
