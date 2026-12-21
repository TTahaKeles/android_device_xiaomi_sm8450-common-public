/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.graphics.PathParser
import kotlin.math.abs
import kotlin.math.min
import org.lineageos.settings.R

/*
 * The parts of a floating window that are drawn straight on the overlay. Plain views: they move
 * with the finger every frame, and a view's position changes without a new layout or composition.
 */

private val EaseOut = PathInterpolator(0.2f, 0f, 0f, 1f)

private fun View.dp(value: Float) = value * resources.displayMetrics.density

private fun strokePaint(width: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = width
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
    this.color = color
}

/** The thin line under a floating window. It widens a little while it is held. */
class GrabLine(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        // Keeps the line readable on a bright game.
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x66000000)
    }
    private var held = 0f
    private var animator: ValueAnimator? = null

    fun press(on: Boolean) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(held, if (on) 1f else 0f).apply {
            duration = 180
            interpolator = EaseOut
            addUpdateListener {
                held = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = dp(40f + 12f * held)
        val h = dp(3f + held)
        val left = (width - w) / 2
        val top = (height - h) / 2
        canvas.drawRoundRect(left, top, left + w, top + h, h / 2, h / 2, paint)
    }

    companion object {
        const val WIDTH_DP = 64
        const val HEIGHT_DP = 14
    }
}

/** Arc around a lower corner of the window: shown while resizing, and briefly when it opens. */
@SuppressLint("ViewConstructor")
class CornerArc(context: Context, private val left: Boolean) : View(context) {
    private val paint = strokePaint(dp(3f), 0xF2FFFFFF.toInt()).apply {
        setShadowLayer(dp(2f), 0f, dp(0.5f), 0x66000000)
    }
    private val oval = RectF()

    /** Radius of the window's corner on screen; the arc runs alongside it. */
    var cornerRadius = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        alpha = 0f
    }

    fun press(on: Boolean) {
        animate().cancel()
        animate().alpha(if (on) 1f else 0f).setStartDelay(0).setDuration(140).start()
    }

    fun flash() {
        animate().cancel()
        animate().alpha(0.85f).setStartDelay(220).setDuration(160).withEndAction {
            animate().alpha(0f).setStartDelay(900).setDuration(320).start()
        }.start()
    }

    /** This view is centred on the window's corner, so its own centre is the corner point. */
    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f + if (left) cornerRadius else -cornerRadius
        val cy = height / 2f - cornerRadius
        val r = cornerRadius + dp(5f)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, if (left) 107f else 17f, 56f, false, paint)
    }

    companion object {
        const val SIZE_DP = 48
    }
}

/** Outline in the top corner that shows where the window lands when it is let go. */
class MiniHint(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val edge = strokePaint(dp(1.5f), 0xE6FFFFFF.toInt()).apply {
        // Visible on a bright game too.
        setShadowLayer(dp(2f), 0f, 0f, 0x4D000000)
    }
    private val box = RectF()
    private var radius = 0f

    init {
        alpha = 0f
    }

    fun place(left: Float, top: Float, w: Float, h: Float, corner: Float) {
        radius = corner
        translationX = left
        translationY = top
        layoutParams = layoutParams.apply {
            width = w.toInt()
            height = h.toInt()
        }
    }

    fun show(on: Boolean) {
        animate().cancel()
        if (on) {
            scaleX = 0.9f
            scaleY = 0.9f
        }
        animate().alpha(if (on) 1f else 0f).scaleX(1f).scaleY(1f)
            .setDuration(if (on) 180 else 120).setInterpolator(EaseOut).start()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = dp(3f)
        box.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(box, radius, radius, fill)
        canvas.drawRoundRect(box, radius, radius, edge)
    }
}

/** Cross at the bottom of the screen: a shrunk window dropped on it closes. */
class TrashTarget(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = LineIcon("M7 7l10 10M17 7L7 17", 2f)
    private var shown = false
    private var hot = false

    var centerX = 0f
        private set
    var centerY = 0f
        private set

    init {
        alpha = 0f
    }

    fun placeAt(x: Float, y: Float) {
        centerX = x
        centerY = y
        translationX = x - layoutParams.width / 2
        if (!shown) translationY = y - layoutParams.height / 2 + dp(24f)
    }

    fun show(on: Boolean) {
        if (on == shown) return
        shown = on
        if (!on) highlight(false)
        animate().alpha(if (on) 1f else 0f)
            .translationY(centerY - layoutParams.height / 2 + if (on) 0f else dp(24f))
            .setDuration(200).setInterpolator(EaseOut).start()
    }

    fun highlight(on: Boolean) {
        hot = on
        val size = if (on) 1.2f else 1f
        animate().scaleX(size).scaleY(size).setDuration(160).setInterpolator(EaseOut).start()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = min(width, height) / 2f - dp(4f)
        fill.color = if (hot) 0xE6D93A34.toInt() else 0xCC1C1D20.toInt()
        canvas.drawCircle(width / 2f, height / 2f, r, fill)
        icon.draw(canvas, width / 2f, height / 2f, dp(24f), Color.WHITE)
    }

    companion object {
        const val SIZE_DP = 56
    }
}

/** Arrow that comes out of the window's side edge during a back swipe. */
class BackChip(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE61C1D20.toInt() }
    private val icon = LineIcon("M14 7l-5 5 5 5", 2.2f)
    private var mirrored = false

    init {
        alpha = 0f
    }

    /** [progress] 1 means letting go now goes back. */
    fun follow(edge: Float, y: Float, fromLeft: Boolean, progress: Float) {
        animate().cancel()
        val p = progress.coerceIn(0f, 1.25f)
        val size = layoutParams.width
        mirrored = !fromLeft
        alpha = (p * 1.4f).coerceAtMost(1f)
        scaleX = 0.7f + 0.3f * p.coerceAtMost(1f)
        scaleY = scaleX
        translationX = edge - size / 2 + (if (fromLeft) 1 else -1) * dp(22f) * p
        translationY = y - size / 2
        invalidate()
    }

    fun finish(went: Boolean) {
        val size = if (went) 1.15f else 0.6f
        animate().alpha(0f).scaleX(size).scaleY(size).setDuration(150).start()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(width / 2f, height / 2f, width / 2f - dp(1f), fill)
        if (mirrored) canvas.scale(-1f, 1f, width / 2f, height / 2f)
        icon.draw(canvas, width / 2f, height / 2f, dp(20f), Color.WHITE)
    }

    companion object {
        const val SIZE_DP = 34
    }
}

/** What the window shows until the app has drawn its first screen. */
@SuppressLint("ViewConstructor")
class LaunchCover(context: Context, private val icon: Bitmap?) : View(context) {
    private val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = Rect()

    init {
        setBackgroundColor(context.getColor(android.R.color.system_neutral1_900))
    }

    fun setCornerRadius(radius: Float) {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        clipToOutline = true
    }

    fun dismiss() {
        animate().alpha(0f).setDuration(200).withEndAction { visibility = GONE }.start()
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = icon ?: return
        val half = (width * 0.14f).toInt()
        place.set(width / 2 - half, height / 2 - half, width / 2 + half, height / 2 + half)
        canvas.drawBitmap(bitmap, null, place, iconPaint)
    }
}

/** Small bar that opens on a tap on the line: back, shrink, full screen, close. */
@SuppressLint("ViewConstructor")
class FloatMenu(
    context: Context,
    onBack: () -> Unit,
    onMini: () -> Unit,
    onFull: () -> Unit,
    onClose: () -> Unit,
) : LinearLayout(context) {
    var open = false
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        visibility = GONE
        val pad = dp(6f).toInt()
        setPadding(pad, 0, pad, 0)
        background = GradientDrawable().apply {
            setColor(0xEB1C1D20.toInt())
            cornerRadius = dp(HEIGHT_DP / 2f)
            setStroke(dp(0.75f).toInt().coerceAtLeast(1), 0x26FFFFFF)
        }
        button("M14 6l-6 6 6 6", R.string.game_panel_float_back, onBack)
        button("M4 5h16v14H4zM13 8h4v4h-4z", R.string.game_panel_caption_shrink, onMini)
        button("M9 4H4v5M15 4h5v5M9 20H4v-5M15 20h5v-5", R.string.game_panel_float_full, onFull)
        button("M7 7l10 10M17 7L7 17", R.string.game_panel_caption_close, onClose)
    }

    private fun button(path: String, @StringRes label: Int, onClick: () -> Unit) {
        val icon = LineIcon(path, 1.9f)
        val view = object : View(context) {
            override fun onDraw(canvas: Canvas) =
                icon.draw(canvas, width / 2f, height / 2f, dp(20f), Color.WHITE)
        }
        view.contentDescription = context.getString(label)
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        view.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, mask)
        view.setOnClickListener { onClick() }
        addView(view, LayoutParams(dp(42f).toInt(), LayoutParams.MATCH_PARENT))
    }

    fun show() {
        open = true
        animate().cancel()
        visibility = VISIBLE
        alpha = 0f
        scaleX = 0.8f
        scaleY = 0.8f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(170).setInterpolator(EaseOut)
            .withEndAction(null).start()
    }

    fun hide() {
        open = false
        animate().cancel()
        animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(120)
            .withEndAction { if (!open) visibility = GONE }.start()
    }

    companion object {
        const val HEIGHT_DP = 42
    }
}

/**
 * The thin pill on the screen's edge. Pulling it inwards drags the panel in with the finger;
 * sliding it along the edge moves it. It fades back while it is not used.
 */
@SuppressLint("ViewConstructor")
class EdgeHandle(
    context: Context,
    val onRight: Boolean,
    private val listener: Listener,
) : View(context) {

    interface Listener {
        fun onPullStart()

        /** Distance pulled inwards so far, in pixels. */
        fun onPull(distance: Float)

        /** Inward speed in pixels per second at the end of the pull. */
        fun onPullEnd(velocity: Float)
        fun onTap()
        fun onMoveBy(dy: Float)
        fun onMoveEnd()
    }

    private enum class Drag { NONE, PULL, MOVE }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        setShadowLayer(dp(2f), 0f, 0f, 0x59000000)
    }
    private val slop = dp(5f)
    private var drag = Drag.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var tracker: VelocityTracker? = null
    private val rest = Runnable { animate().alpha(REST_ALPHA).setDuration(500).start() }

    init {
        alpha = REST_ALPHA
        wake()
    }

    /** Shows the pill clearly for a moment. */
    fun wake() {
        visibility = VISIBLE
        removeCallbacks(rest)
        animate().alpha(1f).setDuration(120).start()
        postDelayed(rest, REST_AFTER_MS)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // The system's back swipe starts on the same edge; keep it off the handle.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    override fun onDraw(canvas: Canvas) {
        val w = dp(3.5f)
        val h = dp(46f)
        val edge = dp(4f)
        val left = if (onRight) width - edge - w else edge
        val top = (height - h) / 2
        canvas.drawRoundRect(left, top, left + w, top + h, w / 2, w / 2, paint)
    }

    /** Raw coordinates: the handle's own window moves while it is dragged along the edge. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                wake()
                drag = Drag.NONE
                downX = e.rawX
                downY = e.rawY
                tracker = VelocityTracker.obtain()
                track(e)
            }
            MotionEvent.ACTION_MOVE -> {
                track(e)
                val inward = if (onRight) downX - e.rawX else e.rawX - downX
                val along = abs(e.rawY - downY)
                if (drag == Drag.NONE && inward > slop && inward > along) {
                    drag = Drag.PULL
                    listener.onPullStart()
                } else if (drag == Drag.NONE && along > slop * 2 && along > inward) {
                    drag = Drag.MOVE
                    lastY = e.rawY
                }
                if (drag == Drag.PULL) {
                    listener.onPull(inward - slop)
                } else if (drag == Drag.MOVE) {
                    listener.onMoveBy(e.rawY - lastY)
                    lastY = e.rawY
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val up = e.actionMasked == MotionEvent.ACTION_UP
                track(e)
                tracker?.computeCurrentVelocity(1000)
                val speed = (tracker?.xVelocity ?: 0f) * if (onRight) -1 else 1
                tracker?.recycle()
                tracker = null
                when (drag) {
                    Drag.PULL -> listener.onPullEnd(speed)
                    Drag.MOVE -> {
                        listener.onMoveEnd()
                        wake()
                    }
                    Drag.NONE -> if (up) listener.onTap()
                }
                drag = Drag.NONE
            }
        }
        return true
    }

    private fun track(e: MotionEvent) {
        val raw = MotionEvent.obtain(e)
        raw.offsetLocation(e.rawX - e.x, e.rawY - e.y)
        tracker?.addMovement(raw)
        raw.recycle()
    }

    companion object {
        const val WIDTH_DP = 20
        const val HEIGHT_DP = 88
        private const val REST_ALPHA = 0.45f
        private const val REST_AFTER_MS = 2500L
    }
}

/** Line icon given as path data on a 24 by 24 grid. */
private class LineIcon(data: String, private val stroke: Float) {
    private val source: Path = PathParser.createPathFromPathData(data)
    private val path = Path()
    private val matrix = Matrix()
    private val paint = strokePaint(stroke, Color.WHITE)

    fun draw(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val k = size / 24f
        matrix.setScale(k, k)
        matrix.postTranslate(cx - size / 2, cy - size / 2)
        source.transform(matrix, path)
        paint.strokeWidth = stroke * k
        paint.color = color
        canvas.drawPath(path, paint)
    }
}
