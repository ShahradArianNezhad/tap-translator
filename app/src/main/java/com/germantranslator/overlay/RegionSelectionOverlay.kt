package com.germantranslator.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Full-screen, touchable overlay that lets the user drag out a capture region. */
internal class RegionSelectionOverlay(context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val appContext = context.applicationContext

    private var rootView: FrameLayout? = null
    private var selectedCallback: ((ScreenRegion) -> Unit)? = null
    private var cancelledCallback: (() -> Unit)? = null

    fun show(
        onRegionSelected: (ScreenRegion) -> Unit,
        onRegionCancelled: () -> Unit,
    ): Boolean {
        if (rootView != null) return true
        if (!Settings.canDrawOverlays(appContext)) return false

        selectedCallback = onRegionSelected
        cancelledCallback = onRegionCancelled
        val size = screenSize()

        lateinit var instruction: TextView
        val selectionView = SelectionView(
            context = appContext,
            screenSize = size,
            onSelectionStarted = {
                instruction.text = appContext.getString(R.string.selection_instruction)
            },
            onSelectionTooSmall = {
                instruction.text = appContext.getString(R.string.selection_too_small)
            },
            onSelected = { region ->
                val callback = selectedCallback
                dismiss()
                callback?.invoke(region)
            },
        )

        val toolbar = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(Color.argb(238, 17, 24, 39), dp(14).toFloat())
            elevation = dp(8).toFloat()
        }
        instruction = TextView(appContext).apply {
            text = appContext.getString(R.string.selection_instruction)
            textSize = 13f
            setTextColor(Color.WHITE)
            maxLines = 2
            setPadding(dp(12), dp(8), dp(4), dp(8))
        }
        toolbar.addView(
            instruction,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val cancelButton = TextView(appContext).apply {
            text = appContext.getString(R.string.selection_cancel)
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(144, 202, 249))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            contentDescription = appContext.getString(R.string.selection_cancel_description)
            setOnClickListener { cancel() }
        }
        toolbar.addView(
            cancelButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val toolbarWidth = (size.width - dp(32)).coerceAtMost(dp(380)).coerceAtLeast(dp(160))
        val root = BackHandlingFrameLayout(appContext, ::cancel).apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = appContext.getString(R.string.selection_content_description)
            addView(selectionView, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            addView(
                toolbar,
                FrameLayout.LayoutParams(
                    toolbarWidth,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                ).apply { topMargin = dp(16) },
            )
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                val params = toolbar.layoutParams as FrameLayout.LayoutParams
                params.topMargin = bars.top + dp(16)
                toolbar.layoutParams = params
                insets
            }
        }
        rootView = root

        val params = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        return try {
            windowManager.addView(root, params)
            ViewCompat.requestApplyInsets(root)
            root.requestFocus()
            true
        } catch (_: Exception) {
            runCatching { windowManager.removeView(root) }
            clearReferences()
            false
        }
    }

    fun dismiss() {
        rootView?.let { root ->
            try {
                windowManager.removeView(root)
            } catch (_: IllegalArgumentException) {
                // The system may already have removed the overlay.
            } catch (_: SecurityException) {
                // Overlay permission can be revoked while the selector is visible.
            }
        }
        clearReferences()
    }

    private fun cancel() {
        val callback = cancelledCallback
        dismiss()
        callback?.invoke()
    }

    private fun clearReferences() {
        rootView = null
        selectedCallback = null
        cancelledCallback = null
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): DisplaySize {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return DisplaySize(
            width = metrics.widthPixels.coerceAtLeast(1),
            height = metrics.heightPixels.coerceAtLeast(1),
        )
    }

    @Suppress("DEPRECATION")
    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun rounded(color: Int, radius: Float) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()

    private data class DisplaySize(val width: Int, val height: Int)

    private class BackHandlingFrameLayout(
        context: Context,
        private val onBackPressed: () -> Unit,
    ) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private class SelectionView(
        context: Context,
        private val screenSize: DisplaySize,
        private val onSelectionStarted: () -> Unit,
        private val onSelectionTooSmall: () -> Unit,
        private val onSelected: (ScreenRegion) -> Unit,
    ) : View(context) {
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(155, 0, 0, 0)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 33, 150, 243)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(100, 181, 246)
            strokeWidth = dp(2).toFloat()
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(80, 255, 255, 255)
            strokeWidth = dp(1).toFloat()
        }
        private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val selection = RectF()
        private val currentPoint = PointF()
        private val gridFractions = floatArrayOf(1f / 3f, 2f / 3f)
        private var startPoint: PointF? = null
        private var activePointerId = INVALID_POINTER_ID
        private var selecting = false
        private var confirmed = false
        private val location = IntArray(2)
        private val visibleSelection = RectF()

        init {
            isClickable = true
            contentDescription = context.getString(R.string.selection_content_description)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (selection.isEmpty) {
                canvas.drawPaint(dimPaint)
                return
            }

            getLocationOnScreen(location)
            visibleSelection.set(selection)
            visibleSelection.offset(
                -location[0].toFloat(),
                -location[1].toFloat(),
            )
            val left = visibleSelection.left.coerceIn(0f, width.toFloat())
            val top = visibleSelection.top.coerceIn(0f, height.toFloat())
            val right = visibleSelection.right.coerceIn(0f, width.toFloat())
            val bottom = visibleSelection.bottom.coerceIn(0f, height.toFloat())

            // Leave the selected area bright and dim everything around it.
            canvas.drawRect(0f, 0f, width.toFloat(), top, dimPaint)
            canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRect(0f, top, left, bottom, dimPaint)
            canvas.drawRect(right, top, width.toFloat(), bottom, dimPaint)

            canvas.drawRect(visibleSelection, fillPaint)
            canvas.drawRect(visibleSelection, borderPaint)

            for (fraction in gridFractions) {
                val x = visibleSelection.left + visibleSelection.width() * fraction
                val y = visibleSelection.top + visibleSelection.height() * fraction
                canvas.drawLine(x, visibleSelection.top, x, visibleSelection.bottom, gridPaint)
                canvas.drawLine(visibleSelection.left, y, visibleSelection.right, y, gridPaint)
            }

            val handleRadius = dp(4).toFloat()
            drawHandle(canvas, visibleSelection.left, visibleSelection.top, handleRadius)
            drawHandle(canvas, visibleSelection.right, visibleSelection.top, handleRadius)
            drawHandle(canvas, visibleSelection.left, visibleSelection.bottom, handleRadius)
            drawHandle(canvas, visibleSelection.right, visibleSelection.bottom, handleRadius)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (confirmed) return true
            return when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = event.getPointerId(0)
                    val point = pointFor(event, 0)
                    startPoint = PointF(point.x, point.y)
                    updateSelection(point.x, point.y)
                    selecting = true
                    onSelectionStarted()
                    invalidate()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(activePointerId)
                    if (selecting && index >= 0) {
                        val point = pointFor(event, index)
                        updateSelection(point.x, point.y)
                        invalidate()
                    }
                    true
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == activePointerId) {
                        resetSelection()
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val index = event.findPointerIndex(activePointerId)
                    if (selecting && index >= 0) {
                        val point = pointFor(event, index)
                        updateSelection(point.x, point.y)
                        selecting = false
                        val region = toScreenRegion()
                        if (region != null) {
                            confirmed = true
                            onSelected(region)
                        } else {
                            resetSelection()
                            onSelectionTooSmall()
                        }
                    } else {
                        resetSelection()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    resetSelection()
                    true
                }

                else -> true
            }
        }

        private fun pointFor(event: MotionEvent, pointerIndex: Int): PointF {
            getLocationOnScreen(location)
            val x = (event.getX(pointerIndex) + location[0])
                .coerceIn(0f, screenSize.width.toFloat())
            val y = (event.getY(pointerIndex) + location[1])
                .coerceIn(0f, screenSize.height.toFloat())
            currentPoint.set(x, y)
            return currentPoint
        }

        private fun drawHandle(canvas: Canvas, x: Float, y: Float, radius: Float) {
            canvas.drawCircle(x, y, radius, handleFillPaint)
            canvas.drawCircle(x, y, radius, borderPaint)
        }

        private fun updateSelection(x: Float, y: Float) {
            val start = startPoint ?: return
            selection.set(
                minOf(start.x, x),
                minOf(start.y, y),
                maxOf(start.x, x),
                maxOf(start.y, y),
            )
        }

        private fun toScreenRegion(): ScreenRegion? {
            val minSize = dp(MIN_SELECTION_SIZE_DP)
            if (selection.width() < minSize || selection.height() < minSize) return null
            val region = ScreenRegion(
                left = selection.left.toInt(),
                top = selection.top.toInt(),
                right = selection.right.toInt(),
                bottom = selection.bottom.toInt(),
                screenWidth = screenSize.width,
                screenHeight = screenSize.height,
            )
            return region.takeIf { it.isValid() }
        }

        private fun resetSelection() {
            activePointerId = INVALID_POINTER_ID
            startPoint = null
            selecting = false
            selection.setEmpty()
            invalidate()
        }

        private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

        private companion object {
            const val INVALID_POINTER_ID = -1
            const val MIN_SELECTION_SIZE_DP = 16
        }
    }
}
