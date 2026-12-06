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
 * Keeps one VirtualDisplay alive for the lifetime of a MediaProjection session,
 * while detaching its output Surface and releasing ImageReader buffers whenever idle.
 *
 * Android 14 allows only one VirtualDisplay per user-approved session, so instead of
 * recreating the VirtualDisplay, each capture attaches a temporary ImageReader surface,
 * grabs a fresh frame, and immediately detaches and closes the ImageReader again.
 */
internal class ScreenshotHelper(
    context: Context,
    private val projection: MediaProjection,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val lock = Any()

    private var imageThread: HandlerThread? = null
    private var imageHandler: Handler? = null
    private var activeReader: ImageReader? = null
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
        virtualDisplay = projection.createVirtualDisplay(
            "GermanTranslatorOverlay",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            null,
            null,
            null,
        ) ?: throw IllegalStateException("Android could not create a screen-capture display.")
    }

    suspend fun capture(region: ScreenRegion? = null): Bitmap {
        val fullBitmap = try {
            withTimeout(CAPTURE_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    var rejection: Throwable? = null
                    synchronized(lock) {
                        when {
                            closed -> {
                                rejection = IllegalStateException("Screen capture is no longer available.")
                            }
                            pendingCapture != null -> {
                                rejection = IllegalStateException("A screen capture is already in progress.")
                            }
                            region != null && !region.isValid() -> {
                                rejection = IllegalArgumentException("The selected screen region is invalid.")
                            }
                            else -> {
                                val size = displaySize()
                                if (region != null && (size.width != region.screenWidth || size.height != region.screenHeight)) {
                                    rejection = IllegalStateException("The screen changed size. Select the area again.")
                                } else {
                                    try {
                                        if (size.width != width || size.height != height || size.densityDpi != densityDpi) {
                                            virtualDisplay?.resize(size.width, size.height, size.densityDpi)
                                            width = size.width
                                            height = size.height
                                            densityDpi = size.densityDpi
                                        }
                                        val handler = ensureImageHandlerLocked()
                                        val reader = createReader(width, height, handler)
                                        try {
                                            virtualDisplay?.setSurface(reader.surface)
                                        } catch (error: Exception) {
                                            reader.setOnImageAvailableListener(null, null)
                                            reader.close()
                                            throw error
                                        }
                                        activeReader = reader
                                        pendingCapture = continuation
                                    } catch (error: Exception) {
                                        detachCaptureSurfaceLocked()
                                        rejection = error
                                    }
                                }
                            }
                        }
                    }

                    val error = rejection
                    if (error != null) {
                        continuation.resumeWithException(error)
                        return@suspendCancellableCoroutine
                    }

                    continuation.invokeOnCancellation {
                        synchronized(lock) {
                            if (pendingCapture === continuation) {
                                pendingCapture = null
                                detachCaptureSurfaceLocked()
                            }
                        }
                    }
                }
            }
        } finally {
            synchronized(lock) {
                if (pendingCapture == null) {
                    detachCaptureSurfaceLocked()
                }
            }
        }

        return if (region == null) {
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
        val waiting = synchronized(lock) {
            if (closed) return
            val size = displaySize()
            if (size.width == width && size.height == height && size.densityDpi == densityDpi) return

            val current = pendingCapture
            pendingCapture = null
            detachCaptureSurfaceLocked()

            virtualDisplay?.resize(size.width, size.height, size.densityDpi)
            width = size.width
            height = size.height
            densityDpi = size.densityDpi
            current
        }

        waiting?.takeIf { it.isActive }?.resumeWithException(
            IllegalStateException("The screen changed size. Tap the translator again."),
        )
    }

    fun close() {
        val waiting = synchronized(lock) {
            if (closed) return
            closed = true
            val current = pendingCapture
            pendingCapture = null
            detachCaptureSurfaceLocked()
            virtualDisplay?.release()
            virtualDisplay = null
            current
        }
        waiting?.takeIf { it.isActive }?.cancel(CancellationException("Screen capture stopped."))
    }

    private fun ensureImageHandlerLocked(): Handler {
        val existingHandler = imageHandler
        val existingThread = imageThread
        if (existingHandler != null && existingThread != null && existingThread.isAlive) {
            return existingHandler
        }
        val thread = HandlerThread("translator-screen-capture").apply { start() }
        val handler = Handler(thread.looper)
        imageThread = thread
        imageHandler = handler
        return handler
    }

    private fun detachCaptureSurfaceLocked() {
        val reader = activeReader
        activeReader = null
        runCatching { virtualDisplay?.setSurface(null) }
        if (reader != null) {
            runCatching { reader.setOnImageAvailableListener(null, null) }
            runCatching { reader.close() }
        }
        stopImageThreadIfIdleLocked()
    }

    private fun stopImageThreadIfIdleLocked() {
        if (activeReader != null || pendingCapture != null) return
        imageHandler = null
        imageThread?.quitSafely()
        imageThread = null
    }

    private fun createReader(width: Int, height: Int, handler: Handler): ImageReader =
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES).apply {
            setOnImageAvailableListener({ source -> onImageAvailable(source) }, handler)
        }

    private fun onImageAvailable(source: ImageReader) {
        val image: Image
        val continuation: kotlinx.coroutines.CancellableContinuation<Bitmap>?

        synchronized(lock) {
            if (closed || source !== activeReader) {
                runCatching { source.acquireLatestImage()?.close() }
                return
            }

            val acquired = try {
                source.acquireLatestImage()
            } catch (_: IllegalStateException) {
                null
            } ?: return

            val waiting = pendingCapture
            if (waiting?.isActive != true) {
                acquired.close()
                pendingCapture = null
                detachCaptureSurfaceLocked()
                return
            }

            pendingCapture = null
            // Detach the VirtualDisplay surface right away so SurfaceFlinger stops rendering
            // extra frames, but keep the ImageReader open until we finish copying the Image plane.
            runCatching { virtualDisplay?.setSurface(null) }
            runCatching { source.setOnImageAvailableListener(null, null) }
            image = acquired
            continuation = waiting
        }

        try {
            val bitmap = imageToBitmap(image)
            if (continuation?.isActive == true) {
                continuation.resume(bitmap)
            } else {
                bitmap.recycle()
            }
        } catch (error: Exception) {
            if (continuation?.isActive == true) {
                continuation.resumeWithException(error)
            }
        } finally {
            runCatching { image.close() }
            synchronized(lock) {
                if (activeReader === source) {
                    activeReader = null
                    runCatching { source.close() }
                    stopImageThreadIfIdleLocked()
                }
            }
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
