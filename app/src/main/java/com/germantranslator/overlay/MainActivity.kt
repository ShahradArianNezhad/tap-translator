package com.germantranslator.overlay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private lateinit var statusText: TextView
    private lateinit var actionButton: Button
    private var pendingStart = false

    private val overlaySettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        if (pendingStart) {
            if (Settings.canDrawOverlays(this)) {
                continueStartFlow()
            } else {
                pendingStart = false
                statusText.text = getString(R.string.status_overlay_required)
                Toast.makeText(this, R.string.status_overlay_required, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // A denied notification permission does not prevent a foreground service from
        // running; Android still shows its service notice in system task controls.
        continueStartFlow()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        pendingStart = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START
                putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayService.EXTRA_PROJECTION_DATA, data)
            }
            try {
                ContextCompat.startForegroundService(this, serviceIntent)
                TranslatorState.setRunning(this, true)
                TranslatorState.setCaptureReady(this, true)
                refreshState()
                window.decorView.postDelayed({
                    if (!isFinishing) refreshState()
                }, 800L)
            } catch (error: Exception) {
                TranslatorState.setRunning(this, false)
                TranslatorState.setCaptureReady(this, false)
                refreshState()
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.app_name))
                    .setMessage(error.localizedMessage ?: getString(R.string.capture_error))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle(R.string.capture_permission_title)
                .setMessage(R.string.capture_permission_message)
                .setPositiveButton(R.string.ok, null)
                .show()
            refreshState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        refreshState()
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized) refreshState()
    }

    private fun buildScreen() {
        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.rgb(244, 247, 251))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(34), dp(24), dp(32))
        }
        scrollView.addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val badge = TextView(this).apply {
            text = "ON-DEVICE · GERMAN → ENGLISH"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(25, 118, 210))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = rounded(Color.rgb(225, 241, 255), dp(24).toFloat())
        }
        content.addView(badge, centeredWrap())

        val title = TextView(this).apply {
            text = getString(R.string.welcome_title)
            textSize = 31f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.rgb(23, 33, 47))
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, dp(8))
        }
        content.addView(title, matchWrap())

        val subtitle = TextView(this).apply {
            text = getString(R.string.welcome_subtitle)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(91, 105, 124))
            setLineSpacing(dp(4).toFloat(), 1.05f)
        }
        content.addView(subtitle, matchWrap())

        val instructions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = rounded(Color.WHITE, dp(18).toFloat())
            elevation = dp(3).toFloat()
        }
        val instructionsTitle = TextView(this).apply {
            text = "A quick translation, without leaving your feed"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(23, 33, 47))
        }
        instructions.addView(instructionsTitle, matchWrap())
        val steps = TextView(this).apply {
            text = "1. Allow display over other apps.\n2. Approve Android screen capture.\n3. Open Instagram and tap the floating DE→EN bubble."
            textSize = 14f
            setTextColor(Color.rgb(91, 105, 124))
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(0, dp(12), 0, 0)
        }
        instructions.addView(steps, matchWrap())
        val instructionParams = matchWrap().apply {
            topMargin = dp(26)
        }
        content.addView(instructions, instructionParams)

        val privacy = TextView(this).apply {
            text = getString(R.string.privacy_note)
            textSize = 13f
            setTextColor(Color.rgb(91, 105, 124))
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(2), dp(20), dp(2), 0)
        }
        content.addView(privacy, matchWrap())

        statusText = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(48, 63, 82))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = rounded(Color.WHITE, dp(14).toFloat())
        }
        val statusParams = matchWrap().apply { topMargin = dp(22) }
        content.addView(statusText, statusParams)

        actionButton = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(33, 150, 243), dp(14).toFloat())
            elevation = dp(4).toFloat()
            setOnClickListener {
                if (TranslatorState.isRunning(this@MainActivity) &&
                    TranslatorState.isCaptureReady(this@MainActivity)
                ) {
                    stopTranslator()
                } else {
                    beginStartFlow()
                }
            }
        }
        val actionParams = matchWrap().apply {
            topMargin = dp(16)
            height = dp(54)
        }
        content.addView(actionButton, actionParams)

        val batteryNote = TextView(this).apply {
            text = getString(R.string.battery_note)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(111, 124, 141))
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(8), dp(14), dp(8), 0)
        }
        content.addView(batteryNote, matchWrap())

        setContentView(scrollView)
    }

    private fun beginStartFlow() {
        pendingStart = true
        continueStartFlow()
    }

    private fun continueStartFlow() {
        if (!pendingStart || isFinishing) return

        if (!Settings.canDrawOverlays(this)) {
            statusText.text = getString(R.string.status_overlay_required)
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            overlaySettingsLauncher.launch(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        statusText.text = getString(R.string.status_screen_capture)
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopTranslator() {
        stopService(Intent(this, OverlayService::class.java))
        TranslatorState.setRunning(this, false)
        statusText.text = getString(R.string.status_stopped)
        refreshState()
    }

    private fun refreshState() {
        if (!::statusText.isInitialized || !::actionButton.isInitialized) return
        val running = TranslatorState.isRunning(this)
        val captureReady = TranslatorState.isCaptureReady(this)
        actionButton.text = getString(
            when {
                running && captureReady -> R.string.stop_translator
                running -> R.string.grant_screen_access
                else -> R.string.start_translator
            },
        )
        if (running && captureReady) {
            statusText.text = getString(R.string.status_running)
        } else if (running) {
            statusText.text = getString(R.string.status_needs_capture)
        } else if (statusText.text.isNullOrBlank() ||
            statusText.text == getString(R.string.status_running) ||
            statusText.text == getString(R.string.status_needs_capture)
        ) {
            statusText.text = getString(R.string.status_ready)
        }
    }

    private fun centeredWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { gravity = Gravity.CENTER_HORIZONTAL }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
