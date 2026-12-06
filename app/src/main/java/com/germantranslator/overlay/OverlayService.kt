package com.germantranslator.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground owner for the screen-capture session and the cross-app overlay windows. */
class OverlayService : LifecycleService() {
    private lateinit var overlayManager: OverlayManager
    private lateinit var regionSelectionOverlay: RegionSelectionOverlay
    private var translatorHelper: TranslatorHelper? = null

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var screenshotHelper: ScreenshotHelper? = null
    private var translationJob: Job? = null
    private var idleCleanupJob: Job? = null
    private var requestGeneration = 0
    private var isSelecting = false
    private var isProcessing = false
    private var isDestroying = false

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        overlayManager = OverlayManager(this)
        regionSelectionOverlay = RegionSelectionOverlay(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            enterForeground()
        } catch (error: Exception) {
            TranslatorState.setRunning(this, false)
            TranslatorState.setCaptureReady(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        if (translatorHelper == null) {
            translatorHelper = TranslatorHelper()
        }

        if (intent == null) {
            // START_STICKY may restart the service without the one-use projection token.
            // Recreate the bubble, but require fresh Activity-hosted consent before capture.
            TranslatorState.setCaptureReady(this, false)
        } else if (intent.action == ACTION_START) {
            initializeProjection(intent)
        }

        TranslatorState.setRunning(this, true)
        overlayManager.showBubble(::onBubbleTapped)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        requestGeneration += 1
        translationJob?.cancel()
        translationJob = null
        isSelecting = false
        regionSelectionOverlay.dismiss()
        isProcessing = false
        scheduleIdleCleanup()
        overlayManager.onConfigurationChanged(newConfig)
        try {
            screenshotHelper?.refreshDisplaySize()
        } catch (_: Exception) {
            // A tap will show a retryable capture error if the display could not be resized.
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!isProcessing && (
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                )
        ) {
            idleCleanupJob?.cancel()
            idleCleanupJob = null
            translatorHelper?.releaseIdleResources()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!isProcessing) {
            idleCleanupJob?.cancel()
            idleCleanupJob = null
            translatorHelper?.releaseIdleResources()
        }
    }

    override fun onDestroy() {
        isDestroying = true
        requestGeneration += 1
        idleCleanupJob?.cancel()
        idleCleanupJob = null
        translationJob?.cancel()
        translationJob = null
        isSelecting = false
        regionSelectionOverlay.dismiss()
        overlayManager.removeAll()
        screenshotHelper?.close()
        screenshotHelper = null

        mediaProjection?.let { projection ->
            projectionCallback?.let { callback ->
                runCatching { projection.unregisterCallback(callback) }
            }
            runCatching { projection.stop() }
        }
        projectionCallback = null
        mediaProjection = null
        translatorHelper?.close()
        translatorHelper = null

        TranslatorState.setCaptureReady(this, false)
        TranslatorState.setRunning(this, false)
        super.onDestroy()
    }

    private fun enterForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun initializeProjection(startIntent: Intent) {
        if (mediaProjection != null) return

        val resultCode = startIntent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            startIntent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            startIntent.getParcelableExtra<Intent>(EXTRA_PROJECTION_DATA)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            TranslatorState.setCaptureReady(this, false)
            return
        }

        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, data)
            mediaProjection = projection
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        if (isDestroying) return@post
                        screenshotHelper?.close()
                        screenshotHelper = null
                        mediaProjection = null
                        projectionCallback = null
                        isSelecting = false
                        regionSelectionOverlay.dismiss()
                        TranslatorState.setCaptureReady(this@OverlayService, false)
                        overlayManager.showError(
                            message = getString(R.string.screen_capture_ended),
                            actionLabel = getString(R.string.open_app),
                            onAction = ::openMainActivity,
                        )
                    }
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, mainHandler)
            screenshotHelper = ScreenshotHelper(this, projection)
            TranslatorState.setCaptureReady(this, true)
        } catch (_: Exception) {
            TranslatorState.setCaptureReady(this, false)
            screenshotHelper?.close()
            screenshotHelper = null
            mediaProjection?.let { projection ->
                projectionCallback?.let { callback ->
                    runCatching { projection.unregisterCallback(callback) }
                }
                runCatching { projection.stop() }
            }
            projectionCallback = null
            mediaProjection = null
        }
    }

    private fun onBubbleTapped() {
        if (isSelecting || isProcessing || isDestroying) return
        val captureHelper = screenshotHelper
        if (captureHelper == null) {
            showMissingCapturePermission()
            return
        }

        isSelecting = true
        overlayManager.dismissCard()
        val opened = regionSelectionOverlay.show(
            onRegionSelected = ::onRegionSelected,
            onRegionCancelled = ::onRegionSelectionCancelled,
        )
        if (!opened) {
            isSelecting = false
            overlayManager.showError(
                message = getString(R.string.region_selection_unavailable),
                actionLabel = getString(R.string.open_app),
                onAction = ::openMainActivity,
            )
        }
    }

    private fun onRegionSelected(region: ScreenRegion) {
        isSelecting = false
        val captureHelper = screenshotHelper
        if (captureHelper == null) {
            showMissingCapturePermission()
            return
        }
        translateRegion(captureHelper, region)
    }

    private fun onRegionSelectionCancelled() {
        isSelecting = false
    }

    private fun showMissingCapturePermission() {
        overlayManager.showError(
            message = getString(R.string.missing_capture_permission),
            actionLabel = getString(R.string.open_app),
            onAction = ::openMainActivity,
        )
    }

    private fun translateRegion(captureHelper: ScreenshotHelper, region: ScreenRegion) {
        idleCleanupJob?.cancel()
        idleCleanupJob = null
        isProcessing = true
        requestGeneration += 1
        val generation = requestGeneration
        overlayManager.hideForCapture()

        translationJob = lifecycleScope.launch {
            var bitmap: Bitmap? = null
            try {
                // Let SurfaceFlinger commit the removed selector and hidden bubble
                // before requesting the next frame.
                delay(100)
                val capturedBitmap = captureHelper.capture(region)
                bitmap = capturedBitmap
                overlayManager.restoreBubble()
                overlayManager.showLoading(getString(R.string.loading_translation))
                val helper = translatorHelper ?: TranslatorHelper().also { translatorHelper = it }
                val result = helper.translateBitmap(capturedBitmap) { status ->
                    overlayManager.showLoading(status)
                }
                if (result == null) {
                    overlayManager.dismissCard()
                    Toast.makeText(this@OverlayService, R.string.no_text_detected, Toast.LENGTH_SHORT).show()
                } else {
                    overlayManager.showResult(result.originalText, result.translatedText)
                }
            } catch (cancelled: CancellationException) {
                // Rotation, service shutdown, or projection revocation can cancel a capture.
                if (!isDestroying && generation == requestGeneration && screenshotHelper == null) {
                    overlayManager.showError(
                        getString(R.string.screen_capture_ended),
                        getString(R.string.open_app),
                        ::openMainActivity,
                    )
                }
            } catch (_: ModelDownloadException) {
                if (!isDestroying && generation == requestGeneration) {
                    overlayManager.showError(
                        getString(R.string.translation_error),
                        getString(R.string.retry),
                        ::onBubbleTapped,
                    )
                }
            } catch (_: Exception) {
                if (!isDestroying && generation == requestGeneration) {
                    val message = if (bitmap == null) {
                        getString(R.string.capture_error)
                    } else {
                        getString(R.string.translation_error)
                    }
                    overlayManager.showError(message, getString(R.string.retry), ::onBubbleTapped)
                }
            } finally {
                overlayManager.restoreBubble()
                bitmap?.recycle()
                if (generation == requestGeneration) {
                    isProcessing = false
                    translationJob = null
                    scheduleIdleCleanup()
                }
            }
        }
    }

    private fun scheduleIdleCleanup() {
        idleCleanupJob?.cancel()
        if (isDestroying) return
        idleCleanupJob = lifecycleScope.launch {
            delay(IDLE_MODEL_RELEASE_MS)
            if (!isProcessing && !isDestroying) {
                translatorHelper?.releaseIdleResources()
            }
        }
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { startActivity(intent) }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            Intent(this, MainActivity::class.java),
            pendingIntentFlags(),
        )
        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_STOP_SERVICE,
            stopIntent,
            pendingIntentFlags(),
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_translate)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.notification_text)))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(R.drawable.ic_stat_translate, getString(R.string.notification_stop), stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun pendingIntentFlags(): Int = PendingIntent.FLAG_UPDATE_CURRENT or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

    companion object {
        const val ACTION_START = "com.germantranslator.overlay.action.START"
        const val ACTION_STOP = "com.germantranslator.overlay.action.STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"

        private const val NOTIFICATION_CHANNEL_ID = "german_translator_overlay"
        private const val NOTIFICATION_ID = 4201
        private const val REQUEST_OPEN_APP = 1
        private const val REQUEST_STOP_SERVICE = 2
        private const val IDLE_MODEL_RELEASE_MS = 90_000L
    }
}
