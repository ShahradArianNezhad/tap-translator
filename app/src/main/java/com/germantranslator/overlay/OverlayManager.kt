package com.germantranslator.overlay

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** Creates and owns the draggable bubble and its touchable, pass-through result card. */
internal class OverlayManager(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var bubbleView: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var cardView: View? = null
    private var bubbleClick: (() -> Unit)? = null
    private var bubbleWasHiddenForCapture = false
    private var savedBubbleX = dp(16)
    private var savedBubbleY = dp(160)

    fun showBubble(onTap: () -> Unit) {
        bubbleClick = onTap
        if (bubbleView != null) return
        if (!Settings.canDrawOverlays(context)) return

        val bubble = TextView(context).apply {
            text = "DE→EN"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            alpha = 0.9f
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(33, 150, 243))
            }
            contentDescription = context.getString(R.string.bubble_content_description)
            isClickable = true
            isFocusable = false
            setOnClickListener { bubbleClick?.invoke() }
        }
        val params = WindowManager.LayoutParams(
            dp(BUBBLE_SIZE_DP),
            dp(BUBBLE_SIZE_DP),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedBubbleX
            y = savedBubbleY
        }

        installDragBehavior(bubble, params)
        try {
            windowManager.addView(bubble, params)
            bubbleView = bubble
            bubbleParams = params
        } catch (_: WindowManager.BadTokenException) {
            bubbleView = null
            bubbleParams = null
        } catch (_: SecurityException) {
            bubbleView = null
            bubbleParams = null
        }
    }

    fun showLoading(message: String) {
        val row = BackHandlingLinearLayout(context, ::dismissCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(15), dp(18), dp(15))
            background = rounded(Color.argb(232, 25, 29, 37), dp(16).toFloat())
            elevation = dp(12).toFloat()
            isClickable = true
        }
        val spinner = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
        }
        row.addView(spinner, LinearLayout.LayoutParams(dp(26), dp(26)))
        val status = TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 3
            setPadding(dp(12), 0, 0, 0)
        }
        row.addView(
            status,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        attachCard(row, estimatedCardHeight = dp(100))
    }

    fun showResult(originalText: String, translatedText: String) {
        val root = newWhiteCard()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        addCardHeader(root, content)

        val scroll = CappedScrollView(
            context,
            maxHeight = maxOf(dp(120), minOf(dp(410), screenSize().height * 55 / 100)),
        ).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        textColumn.addView(label(context.getString(R.string.label_german)), wrapParams())
        textColumn.addView(bodyText(originalText, isTranslation = false), wrapParams())
        textColumn.addView(View(context).apply {
            setBackgroundColor(Color.rgb(230, 233, 238))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(14)
            bottomMargin = dp(13)
        })
        textColumn.addView(label(context.getString(R.string.label_english)), wrapParams())
        textColumn.addView(bodyText(translatedText, isTranslation = true), wrapParams())
        scroll.addView(
            textColumn,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        attachCard(root, estimatedCardHeight = minOf(dp(470), screenSize().height * 70 / 100))
    }

    fun showError(message: String, actionLabel: String, onAction: (() -> Unit)?) {
        val root = newWhiteCard()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        addCardHeader(root, content)

        val detail = TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(Color.rgb(75, 85, 101))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        content.addView(detail, wrapParams())

        if (onAction != null) {
            val action = Button(context).apply {
                text = actionLabel
                isAllCaps = false
                textSize = 14f
                setTextColor(Color.WHITE)
                background = rounded(Color.rgb(33, 150, 243), dp(10).toFloat())
                setOnClickListener { onAction.invoke() }
            }
            content.addView(action, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply { topMargin = dp(14) })
        }

        attachCard(root, estimatedCardHeight = dp(230))
    }

    fun dismissCard() {
        cardView?.let(::removeSafely)
        cardView = null
    }

    /** Avoids including our own bubble/card in the captured frame. */
    fun hideForCapture() {
        dismissCard()
        bubbleView?.let { bubble ->
            bubbleWasHiddenForCapture = bubble.visibility == View.VISIBLE
            bubble.visibility = View.INVISIBLE
        }
    }

    fun restoreBubble() {
        if (bubbleWasHiddenForCapture) bubbleView?.visibility = View.VISIBLE
        bubbleWasHiddenForCapture = false
    }

    /** Removes stale windows on rotation, then restores only the persistent bubble. */
    fun onConfigurationChanged(@Suppress("UNUSED_PARAMETER") newConfig: Configuration?) {
        dismissCard()
        removeBubble()
        bubbleClick?.let(::showBubble)
    }

    fun removeAll() {
        dismissCard()
        removeBubble()
        bubbleClick = null
    }

    private fun addCardHeader(root: LinearLayout, content: LinearLayout) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = TextView(context).apply {
            text = context.getString(R.string.result_heading)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(104, 116, 133))
        }
        header.addView(heading, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        ))
        val close = TextView(context).apply {
            text = "✕"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(91, 101, 116))
            contentDescription = context.getString(R.string.close_result)
            setOnClickListener { dismissCard() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
        root.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(5) })
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    private fun newWhiteCard(): LinearLayout = BackHandlingLinearLayout(context, ::dismissCard).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(10), dp(16), dp(16))
        background = rounded(Color.WHITE, dp(16).toFloat())
        elevation = dp(12).toFloat()
        isClickable = true
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text
        textSize = 10f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(132, 142, 157))
        letterSpacing = 0.06f
        setPadding(0, dp(1), 0, dp(5))
    }

    private fun bodyText(text: String, isTranslation: Boolean) = TextView(context).apply {
        this.text = text
        textSize = if (isTranslation) 16f else 13f
        setTextColor(if (isTranslation) Color.rgb(25, 31, 40) else Color.rgb(103, 113, 128))
        setLineSpacing(dp(3).toFloat(), 1f)
        setTextIsSelectable(true)
    }

    private fun attachCard(view: View, estimatedCardHeight: Int) {
        dismissCard()
        if (!Settings.canDrawOverlays(context)) return

        val size = screenSize()
        val cardWidth = minOf(dp(CARD_WIDTH_DP), size.width - dp(24)).coerceAtLeast(dp(200))
        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            // Keep the card touchable for its close/retry buttons; touches outside it
            // continue through to Instagram or whichever app is underneath.
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bubbleParams?.x ?: savedBubbleX).coerceIn(
                dp(8),
                (size.width - cardWidth - dp(8)).coerceAtLeast(dp(8)),
            )
            val belowBubble = (bubbleParams?.y ?: savedBubbleY) + dp(BUBBLE_SIZE_DP + 12)
            val bottomLimit = size.height - dp(12)
            y = if (belowBubble + estimatedCardHeight <= bottomLimit) {
                belowBubble
            } else {
                ((bubbleParams?.y ?: savedBubbleY) - estimatedCardHeight - dp(12))
                    .coerceAtLeast(dp(8))
            }
        }

        try {
            windowManager.addView(view, params)
            cardView = view
        } catch (_: WindowManager.BadTokenException) {
            cardView = null
        } catch (_: SecurityException) {
            cardView = null
        }
    }

    private fun installDragBehavior(view: View, params: WindowManager.LayoutParams) {
        var downRawX = 0f
        var downRawY = 0f
        var originalX = 0
        var originalY = 0
        var dragged = false

        view.setOnTouchListener { touchedView, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    originalX = params.x
                    originalY = params.y
                    dragged = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragged && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        val size = screenSize()
                        params.x = (originalX + dx).coerceIn(0, (size.width - dp(BUBBLE_SIZE_DP)).coerceAtLeast(0))
                        params.y = (originalY + dy).coerceIn(0, (size.height - dp(BUBBLE_SIZE_DP)).coerceAtLeast(0))
                        savedBubbleX = params.x
                        savedBubbleY = params.y
                        try {
                            windowManager.updateViewLayout(touchedView, params)
                        } catch (_: IllegalArgumentException) {
                            return@setOnTouchListener true
                        } catch (_: SecurityException) {
                            return@setOnTouchListener true
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    savedBubbleX = params.x
                    savedBubbleY = params.y
                    if (!dragged) touchedView.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
    }

    private fun removeBubble() {
        bubbleParams?.let {
            savedBubbleX = it.x
            savedBubbleY = it.y
        }
        bubbleView?.let(::removeSafely)
        bubbleView = null
        bubbleParams = null
        bubbleWasHiddenForCapture = false
    }

    private fun removeSafely(view: View) {
        try {
            windowManager.removeView(view)
        } catch (_: IllegalArgumentException) {
            // The system may already have removed an overlay if the permission changed.
        } catch (_: SecurityException) {
            // Permission was revoked while the window was visible.
        }
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): ScreenSize {
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return ScreenSize(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
    }

    @Suppress("DEPRECATION")
    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun wrapParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private data class ScreenSize(val width: Int, val height: Int)

    private class BackHandlingLinearLayout(
        context: Context,
        private val onBackPressed: () -> Unit,
    ) : LinearLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private class CappedScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availableHeight = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                maxHeight
            } else {
                minOf(View.MeasureSpec.getSize(heightMeasureSpec), maxHeight)
            }
            super.onMeasure(
                widthMeasureSpec,
                View.MeasureSpec.makeMeasureSpec(availableHeight, View.MeasureSpec.AT_MOST),
            )
        }
    }

    private companion object {
        const val BUBBLE_SIZE_DP = 60
        const val CARD_WIDTH_DP = 300
    }
}
