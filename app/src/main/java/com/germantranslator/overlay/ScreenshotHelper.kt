package com.germantranslator.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Keeps one VirtualDisplay alive for the lifetime of a MediaProjection session.
 * Android 14 allows only one VirtualDisplay per user-approved session, so each
 * selected region waits for a fresh ImageReader frame instead of creating another one.
 */
internal class ScreenshotHelper(
    context: Context,
    private val projection: MediaProjection,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val imageThread = HandlerThread("translator-screen-capture").apply { start() }
    private val imageHandler = Handler(imageThread.looper)
    private val lock = Any()

    @Volatile
    private var imageReader: ImageReader? = null

    @Volatile
    private var closed = false

    private var virtualDisplay: VirtualDisplay? = null
    private var pendingCapture: kotlinx.coroutines.CancellableContinuation<Bitmap>? = null
    private var width = 0
    private var height = 0
    private var densityDpi = 0

    init {
        val size = displaySize()
        width = size.width
        height = size.height
        densityDpi = size.densityDpi
        val reader = createReader(width, height)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "GermanTranslatorOverlay",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            imageHandler,
        ) ?: run {
            reader.close()
            imageReader = null
            imageThread.quitSafely()
            throw IllegalStateException("Android could not create a screen-capture display.")
        }
    }

    suspend fun capture(region: ScreenRegion? = null): Bitmap = withTimeout(CAPTURE_TIMEOUT_MS) {
        val fullBitmap = suspendCancellableCoroutine<Bitmap> { continuation ->
            val rejection = synchronized(lock) {
                when {
                    closed -> "Screen capture is no longer available."
                    pendingCapture != null -> "A screen capture is already in progress."
                    else -> {
                        pendingCapture = continuation
                        null
                    }
                }
            }

            if (rejection != null) {
                continuation.resumeWithException(IllegalStateException(rejection))
                return@suspendCancellableCoroutine
            }

            continuation.invokeOnCancellation {
                synchronized(lock) {
                    if (pendingCapture === continuation) pendingCapture = null
                }
            }
        }

        if (region == null) {
            fullBitmap
        } else {
            cropToRegion(fullBitmap, region)
        }
    }

    private fun cropToRegion(bitmap: Bitmap, region: ScreenRegion): Bitmap {
        if (!region.isValid()) {
            bitmap.recycle()
            throw IllegalArgumentException("The selected screen region is invalid.")
        }
        if (width != region.screenWidth || height != region.screenHeight) {
            bitmap.recycle()
            throw IllegalStateException("The screen changed size. Select the area again.")
        }

        // The selector works in display pixels. Scale those coordinates if Android
        // supplies a capture bitmap with different dimensions.
        val scaleX = bitmap.width.toFloat() / region.screenWidth
        val scaleY = bitmap.height.toFloat() / region.screenHeight
        val left = (region.left * scaleX).toInt().coerceIn(0, bitmap.width - 1)
        val top = (region.top * scaleY).toInt().coerceIn(0, bitmap.height - 1)
        val right = (region.right * scaleX).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = (region.bottom * scaleY).toInt().coerceIn(top + 1, bitmap.height)

        val cropped = try {
            Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
        if (cropped !== bitmap) bitmap.recycle()
        return cropped
    }

    /** Reuses the same VirtualDisplay when the device rotates or its size changes. */
    fun refreshDisplaySize() {
        if (closed) return
        val size = displaySize()
        if (size.width == width && size.height == height && size.densityDpi == densityDpi) return

        val waiting = synchronized(lock) {
            val current = pendingCapture
            pendingCapture = null
            current
        }
        waiting?.takeIf { it.isActive }?.resumeWithException(
            IllegalStateException("The screen changed size. Tap the translator again."),
        )

        val oldReader = imageReader
        val newReader = createReader(size.width, size.height)
        try {
            virtualDisplay?.resize(size.width, size.height, size.densityDpi)
            virtualDisplay?.setSurface(newReader.surface)
        } catch (error: Exception) {
            newReader.setOnImageAvailableListener(null, null)
            newReader.close()
            throw error
        }

        width = size.width
        height = size.height
        densityDpi = size.densityDpi
        imageReader = newReader
        oldReader?.setOnImageAvailableListener(null, null)
        oldReader?.close()
    }

    fun close() {
        val waiting = synchronized(lock) {
            if (closed) return
            closed = true
            pendingCapture.also { pendingCapture = null }
        }
        waiting?.takeIf { it.isActive }?.cancel(CancellationException("Screen capture stopped."))

        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageThread.quitSafely()
    }

    private fun createReader(width: Int, height: Int): ImageReader =
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES).apply {
            setOnImageAvailableListener({ source -> onImageAvailable(source) }, imageHandler)
        }

    private fun onImageAvailable(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null
        } ?: return

        if (closed || source !== imageReader) {
            image.close()
            return
        }

        val continuation = synchronized(lock) {
            val waiting = pendingCapture
            if (waiting?.isActive == true) {
                pendingCapture = null
                waiting
            } else {
                if (waiting != null) pendingCapture = null
                null
            }
        }

        if (continuation == null) {
            image.close()
            return
        }

        try {
            val bitmap = imageToBitmap(image)
            if (continuation.isActive) {
                continuation.resume(bitmap)
            } else {
                bitmap.recycle()
            }
        } catch (error: Exception) {
            if (continuation.isActive) continuation.resumeWithException(error)
        } finally {
            image.close()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes.firstOrNull()
            ?: throw IllegalStateException("The captured screen did not contain an image plane.")
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * image.width
        val paddedWidth = image.width + (rowPadding / pixelStride)
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        try {
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
        } catch (error: Exception) {
            padded.recycle()
            throw error
        }

        if (paddedWidth == image.width) return padded
        return Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also {
            padded.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): DisplaySize {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return DisplaySize(
            width = metrics.widthPixels.coerceAtLeast(1),
            height = metrics.heightPixels.coerceAtLeast(1),
            densityDpi = metrics.densityDpi.coerceAtLeast(1),
        )
    }

    private data class DisplaySize(val width: Int, val height: Int, val densityDpi: Int)

    private companion object {
        const val MAX_IMAGES = 2
        const val CAPTURE_TIMEOUT_MS = 5_000L
    }
}
