/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel

import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.hardware.input.InputManagerGlobal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.util.DisplayMetrics
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManagerGlobal
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.lineageos.settings.gamepanel.ui.BackChip
import org.lineageos.settings.gamepanel.ui.CornerArc
import org.lineageos.settings.gamepanel.ui.FloatMenu
import org.lineageos.settings.gamepanel.ui.GrabLine
import org.lineageos.settings.gamepanel.ui.LaunchCover
import org.lineageos.settings.gamepanel.ui.MiniHint
import org.lineageos.settings.gamepanel.ui.TrashTarget
import org.lineageos.settings.utils.Logging

/**
 * An app floating over the game.
 *
 * The app runs on a virtual display of its own and lays itself out for a phone-sized screen. Its
 * picture is shown on a [SurfaceView] in a full-screen overlay, so moving, resizing and shrinking
 * only change where and how large that picture is drawn. The app never has to lay itself out
 * again, which is what keeps the window under the finger at the display's full refresh rate.
 *
 * Gestures, as on other phones with floating windows:
 *  - the line under the window: drag to move, flick to a top corner to shrink it there, flick up
 *    to close, flick down for full screen, tap for a small menu;
 *  - the bottom corners: resize;
 *  - the shrunk window: tap to enlarge, drag to move, push into the side edge to tuck it away,
 *    drop on the cross to close;
 *  - inwards from the window's own side edge: back.
 */
class FloatingApp(
    private val context: Context,
    val pkg: String,
    icon: Bitmap?,
    private val prefs: GamePanelPrefs,
    startMini: Boolean,
    /** Where the app was tapped in the panel; the window grows out of that point. */
    private val origin: PointF?,
    /** How many other shrunk windows already sit in the given top corner. */
    private val miniSlot: (FloatingApp, Boolean) -> Int,
    private val onClosed: (FloatingApp) -> Unit,
) {
    private enum class Mode { WINDOW, MINI, TUCKED, CLOSING }

    private enum class Grab { NONE, CONTENT, SIDE, LINE, CORNER, MINI }

    /** Position of the window's top-left corner and its scale. */
    private class Target(val x: Float, val y: Float, val s: Float)

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val Int.px get() = (this * density).toInt()

    private var screenW: Int
    private var screenH: Int

    /** Size the app is laid out and drawn at; the window shows it at [s] times that size. */
    private val contentW: Int
    private val contentH: Int

    private var x = 0f
    private var y = 0f
    private var s = 1f

    private var mode = if (startMini) Mode.MINI else Mode.WINDOW
    private var onRight = true
    private var launched = false
    private var released = false
    private var screenOn = true

    private val surface = SurfaceView(context)
    private val cover = LaunchCover(context, icon)
    private val frame = FrameLayout(context)
    private val line = GrabLine(context)
    private val arcs = listOf(CornerArc(context, left = true), CornerArc(context, left = false))
    private val hint = MiniHint(context)
    private val trash = TrashTarget(context)
    private val backChip = BackChip(context)
    private val menu = FloatMenu(
        context,
        onBack = ::sendBack,
        onMini = { goMini(true) },
        onFull = ::goFullScreen,
        onClose = { close() },
    )
    private val host = Host()

    private var display: VirtualDisplay? = null
    private val displayId get() = display?.display?.displayId ?: Display.INVALID_DISPLAY

    val isMini get() = mode == Mode.MINI
    val isMiniOnRight get() = onRight

    init {
        val bounds = windowManager.currentWindowMetrics.bounds
        screenW = bounds.width()
        screenH = bounds.height()
        if (screenW > screenH) {
            contentH = (screenH * 0.8f).toInt() and 1.inv()
            contentW = (contentH * 9 / 16) and 1.inv()
        } else {
            contentW = (screenW * 0.62f).toInt() and 1.inv()
            contentH = (contentW * 16 / 9) and 1.inv()
        }
    }

    // ---- Opening -------------------------------------------------------------------------------

    /** Creates the display, shows the window and starts the app in it. False: could not open. */
    fun open(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        val vd = createDisplay() ?: return false
        display = vd
        // The keyboard belongs on the phone's screen at its normal size, not inside the window.
        runCatching {
            WindowManagerGlobal.getWindowManagerService()!!.setDisplayImePolicy(
                displayId, WindowManager.DISPLAY_IME_POLICY_FALLBACK_DISPLAY,
            )
        }.onFailure { Logging.e(TAG, "setDisplayImePolicy failed", it) }

        buildViews()
        val target = if (mode == Mode.MINI) miniTarget(true) else homeTarget()
        s = target.s * 0.25f
        x = (origin?.x ?: (target.x + contentW * target.s / 2)) - contentW * s / 2
        y = (origin?.y ?: (target.y + contentH * target.s / 2)) - contentH * s / 2
        place()
        runCatching { windowManager.addView(host, hostParams()) }
            .onFailure {
                Logging.e(TAG, "addView failed", it)
                vd.release()
                display = null
                return false
            }
        springTo(target)
        showLine(mode == Mode.WINDOW)
        if (mode == Mode.WINDOW) flashArcs()

        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
            context.startActivityAsUser(intent, options.toBundle(), UserHandle.CURRENT)
        }.onFailure {
            Logging.e(TAG, "start failed for $pkg", it)
            destroy()
            return false
        }
        handler.postDelayed(::adoptIfElsewhere, ADOPT_DELAY_MS)
        return true
    }

    /** Chosen again in the panel while already floating: bring it back to full size. */
    fun reopen() {
        if (mode == Mode.MINI || mode == Mode.TUCKED) goWindow()
    }

    private fun createDisplay(): VirtualDisplay? = runCatching {
        context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            VirtualDisplayConfig.Builder(
                "GamePanel:$pkg",
                contentW,
                contentH,
                contentW * DisplayMetrics.DENSITY_DEFAULT / LOGICAL_WIDTH_DP,
            )
                .setFlags(DISPLAY_FLAGS)
                .setIgnoreActivitySizeRestrictions(true)
                .build(),
        )
    }.onFailure { Logging.e(TAG, "createVirtualDisplay failed", it) }.getOrNull()

    private fun buildViews() {
        val radius = CORNER_DP * density
        surface.setCornerRadius(radius)
        // An opaque surface gets a black layer behind it, which shows as a dark rim at the corners.
        surface.holder.setFormat(PixelFormat.TRANSLUCENT)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = attachSurface()
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                attachSurface()
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                display?.surface = null
            }
        })
        cover.setCornerRadius(radius)
        frame.outlineProvider = RoundOutline(radius)
        frame.elevation = SHADOW_DP * density
        frame.pivotX = 0f
        frame.pivotY = 0f
        frame.addView(surface, FrameLayout.LayoutParams(contentW, contentH))
        frame.addView(cover, FrameLayout.LayoutParams(contentW, contentH))

        fun add(view: View, w: Int, h: Int) = host.addView(view, FrameLayout.LayoutParams(w, h))
        add(hint, 1, 1)
        add(trash, TrashTarget.SIZE_DP.px, TrashTarget.SIZE_DP.px)
        add(frame, contentW, contentH)
        // Drawn over the window, so above its shadow's height.
        (arcs + line + trash + backChip + menu).forEach {
            it.outlineProvider = null
            it.elevation = (SHADOW_DP + 4) * density
        }
        arcs.forEach { add(it, CornerArc.SIZE_DP.px, CornerArc.SIZE_DP.px) }
        add(line, GrabLine.WIDTH_DP.px, GrabLine.HEIGHT_DP.px)
        add(backChip, BackChip.SIZE_DP.px, BackChip.SIZE_DP.px)
        add(menu, FrameLayout.LayoutParams.WRAP_CONTENT, FloatMenu.HEIGHT_DP.px)
    }

    private fun attachSurface() {
        if (mode == Mode.CLOSING) return
        val target = surface.holder.surface
        display?.surface = if (screenOn && target.isValid) target else null
    }

    private fun hostParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Split touch: one finger can stay on the game while another uses the window. The IM flag
        // next to "not focusable" keeps the keyboard in front of the window instead of behind it.
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        setTrustedOverlay()
        title = "GamePanelApp:$pkg"
    }

    // ---- The app's tasks -----------------------------------------------------------------------

    private fun tasksOn(display: Int): List<ActivityTaskManager.RootTaskInfo> = runCatching {
        ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(display)
            .filter { it.topActivity != null }
    }.getOrDefault(emptyList())

    fun onTasksChanged() {
        if (mode == Mode.CLOSING) return
        val running = tasksOn(displayId)
        if (running.isNotEmpty() && !launched) {
            launched = true
            handler.postDelayed(cover::dismiss, COVER_MS)
        }
        if (launched && running.none { it.visible }) {
            handler.removeCallbacks(closeIfEmpty)
            handler.postDelayed(closeIfEmpty, EMPTY_MS)
        }
    }

    /** Back on the app's first page, or a crash, would leave an empty window behind. */
    private val closeIfEmpty = Runnable {
        if (screenOn && mode != Mode.CLOSING && tasksOn(displayId).none { it.visible }) close()
    }

    /** An app that was already open may come up on the phone's screen; move it into the window. */
    private fun adoptIfElsewhere() {
        if (launched || mode == Mode.CLOSING) return
        if (tasksOn(displayId).isNotEmpty()) return onTasksChanged()
        val task = tasksOn(Display.DEFAULT_DISPLAY).firstOrNull { it.topActivity?.packageName == pkg }
        if (task != null) {
            runCatching { ActivityTaskManager.getService().moveRootTaskToDisplay(task.taskId, displayId) }
                .onFailure { Logging.e(TAG, "moving $pkg into its window failed", it) }
        }
        // A slow cold start gets some more time before the window gives up.
        handler.postDelayed({ if (!launched && tasksOn(displayId).isEmpty()) close() }, GIVE_UP_MS)
    }

    /** Leaves the app running in the background, under the game. */
    private fun parkTasks() {
        // Freezes the last picture in the window, so its exit does not flash an empty display.
        display?.surface = null
        tasksOn(displayId).forEach { task ->
            runCatching {
                ActivityTaskManager.getService()
                    .moveRootTaskToDisplayOnTopOrBottom(task.taskId, Display.DEFAULT_DISPLAY, false)
            }.onFailure {
                runCatching { ActivityTaskManager.getService().removeTask(task.taskId) }
            }
        }
    }

    /** With the screen off the app is paused like any other app. */
    fun setScreenOn(on: Boolean) {
        screenOn = on
        attachSurface()
    }

    // ---- Placement -----------------------------------------------------------------------------

    /** Largest scale that still leaves room for the line under the window. */
    private fun maxScale(): Float = min(
        screenW * 0.96f / contentW,
        (screenH - (TOP_MARGIN_DP + LINE_ZONE_DP) * density) / contentH,
    ).coerceAtLeast(MIN_SCALE)

    private fun roomX(scale: Float) = max(0f, screenW - contentW * scale)

    private fun roomY(scale: Float) = max(0f, screenH - contentH * scale - LINE_ZONE_DP * density)

    /** Where the user last left a window in this orientation. */
    private fun homeTarget(): Target {
        val saved = prefs.floatPlace(screenW > screenH)
        val scale = (saved?.get(2) ?: 1f).coerceIn(MIN_SCALE, maxScale())
        return Target(roomX(scale) * (saved?.get(0) ?: 0.6f), roomY(scale) * (saved?.get(1) ?: 0.35f), scale)
    }

    private fun savePlace(t: Target) = prefs.saveFloatPlace(
        screenW > screenH,
        floatArrayOf(
            if (roomX(t.s) > 0) t.x / roomX(t.s) else 0f,
            if (roomY(t.s) > 0) t.y / roomY(t.s) else 0f,
            t.s,
        ),
    )

    private fun miniScale() = min(screenW, screenH) * MINI_HEIGHT / contentH

    private fun miniTarget(right: Boolean, atY: Float? = null): Target {
        val scale = miniScale()
        val margin = MINI_MARGIN_DP * density
        val h = contentH * scale
        val top = atY ?: (margin + miniSlot(this, right) * (h + margin))
        return Target(
            if (right) screenW - contentW * scale - margin else margin,
            top.coerceIn(margin, max(margin, screenH - h - margin)),
            scale,
        )
    }

    /** The nearest place where the whole window, [scale] large, and its line are on screen. */
    private fun clamp(dx: Float = 0f, dy: Float = 0f, scale: Float = s): Target {
        val size = scale.coerceIn(MIN_SCALE, maxScale())
        val left = x + contentW * (s - size) / 2 + dx
        return Target(left.coerceIn(0f, roomX(size)), (y + dy).coerceIn(0f, roomY(size)), size)
    }

    private fun place() {
        frame.translationX = x
        frame.translationY = y
        frame.scaleX = s
        frame.scaleY = s
        val right = x + contentW * s
        val bottom = y + contentH * s
        line.translationX = (x + right - line.layoutParams.width) / 2
        line.translationY = bottom + LINE_GAP_DP * density
        val half = arcs[0].layoutParams.width / 2
        arcs[0].translationX = x - half
        arcs[1].translationX = right - half
        arcs.forEach {
            it.translationY = bottom - half
            it.cornerRadius = CORNER_DP * density * s
        }
        if (menu.open) placeMenu()
    }

    private fun placeMenu() {
        menu.translationX = (x + (contentW * s - menu.width) / 2)
            .coerceIn(0f, max(0f, (screenW - menu.width).toFloat()))
        menu.translationY = min(
            y + contentH * s - menu.height / 2,
            screenH - menu.height - 6 * density,
        )
    }

    private fun spring(minChange: Float, get: () -> Float, set: (Float) -> Unit) =
        SpringAnimation(this, object : FloatPropertyCompat<FloatingApp>("float") {
            override fun getValue(target: FloatingApp) = get()
            override fun setValue(target: FloatingApp, value: Float) {
                set(value)
                place()
            }
        }).apply {
            spring = SpringForce().setDampingRatio(0.84f).setStiffness(420f)
            minimumVisibleChange = minChange
            addEndListener { _, _, _, _ -> onSpringEnd() }
        }

    private val springX = spring(1f, { x }) { x = it }
    private val springY = spring(1f, { y }) { y = it }
    private val springS = spring(0.002f, { s }) { s = it }
    private var settled: (() -> Unit)? = null

    private fun springTo(t: Target, vx: Float = 0f, vy: Float = 0f, end: (() -> Unit)? = null) {
        settled = end
        // Touches go to where the window is heading, not to where it still is.
        updateRegion(t)
        springX.setStartVelocity(vx).animateToFinalPosition(t.x)
        springY.setStartVelocity(vy).animateToFinalPosition(t.y)
        springS.animateToFinalPosition(t.s)
    }

    private fun onSpringEnd() {
        if (springX.isRunning || springY.isRunning || springS.isRunning) return
        settled?.let {
            settled = null
            it()
        }
    }

    private fun stopSprings() {
        settled = null
        springX.cancel()
        springY.cancel()
        springS.cancel()
    }

    private fun showLine(show: Boolean) {
        line.animate().alpha(if (show) 1f else 0f).setDuration(140).start()
    }

    private fun flashArcs() = arcs.forEach { it.flash() }

    // ---- Modes ---------------------------------------------------------------------------------

    private fun goWindow() {
        mode = Mode.WINDOW
        springTo(homeTarget())
        showLine(true)
        flashArcs()
    }

    private fun goMini(right: Boolean, atY: Float? = null, vx: Float = 0f, vy: Float = 0f) {
        hideMenu()
        onRight = right
        mode = Mode.MINI
        showLine(false)
        springTo(miniTarget(right, atY), vx, vy)
    }

    /** Only a strip of the shrunk window stays on screen; a tap brings it back. */
    private fun goTucked(right: Boolean, vx: Float) {
        onRight = right
        mode = Mode.TUCKED
        val mini = miniTarget(right, y)
        val peek = PEEK_DP * density
        springTo(Target(if (right) screenW - peek else peek - contentW * mini.s, mini.y, mini.s), vx)
    }

    private fun goFullScreen() {
        val task = tasksOn(displayId).firstOrNull { it.visible } ?: return close()
        mode = Mode.CLOSING
        hideMenu()
        showLine(false)
        val scale = max(screenW / contentW.toFloat(), screenH / contentH.toFloat())
        springTo(Target((screenW - contentW * scale) / 2, (screenH - contentH * scale) / 2, scale))
        handler.postDelayed({
            display?.surface = null
            runCatching {
                val atm = ActivityTaskManager.getService()
                atm.moveRootTaskToDisplay(task.taskId, Display.DEFAULT_DISPLAY)
                atm.setFocusedRootTask(task.taskId)
            }.onFailure { Logging.e(TAG, "full screen failed", it) }
            handler.postDelayed(::release, FULL_HANDOVER_MS)
        }, FULL_GROW_MS)
    }

    /** Closes the window with a short exit; [flyUp] throws it off the top of the screen. */
    fun close(flyUp: Boolean = false, vy: Float = 0f) {
        if (mode == Mode.CLOSING) return
        mode = Mode.CLOSING
        hideMenu()
        showLine(false)
        trash.show(false)
        parkTasks()
        val w = contentW * s
        val h = contentH * s
        springTo(
            if (flyUp) Target(x + w * 0.1f, -h * 1.1f, s * 0.8f) else Target(x + w / 2, y + h / 2, 0.01f),
            vy = vy,
            end = ::release,
        )
        handler.postDelayed(::release, CLOSE_TIMEOUT_MS)
    }

    /** Removes the window at once, without an exit. */
    fun destroy() {
        mode = Mode.CLOSING
        release()
    }

    private fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        stopSprings()
        parkTasks()
        display?.release()
        display = null
        runCatching { windowManager.removeViewImmediate(host) }
        onClosed(this)
    }

    // ---- Menu ----------------------------------------------------------------------------------

    private val autoHideMenu = Runnable { hideMenu() }

    private fun toggleMenu() {
        if (menu.open) return hideMenu()
        menu.show()
        menu.post {
            placeMenu()
            updateRegion()
        }
        handler.removeCallbacks(autoHideMenu)
        handler.postDelayed(autoHideMenu, MENU_MS)
    }

    private fun hideMenu() {
        handler.removeCallbacks(autoHideMenu)
        if (!menu.open) return
        menu.hide()
        updateRegion()
    }

    // ---- Touch region --------------------------------------------------------------------------

    private val region = Region()

    /** Everything outside this region goes straight to the game. */
    private fun updateRegion(at: Target = Target(x, y, s)) {
        region.setEmpty()
        val r = Rect(
            at.x.toInt(), at.y.toInt(),
            (at.x + contentW * at.s).toInt(), (at.y + contentH * at.s).toInt(),
        )
        when (mode) {
            Mode.CLOSING -> Unit
            Mode.MINI -> region.set(r)
            Mode.TUCKED -> {
                r.inset(-TUCK_TOUCH_DP.px, 0)
                region.set(r)
            }
            Mode.WINDOW -> {
                region.set(r)
                val half = LINE_TOUCH_DP.px / 2
                region.union(Rect(r.centerX() - half, r.bottom, r.centerX() + half, r.bottom + LINE_ZONE_DP.px))
                val c = CORNER_TOUCH_DP.px
                region.union(Rect(r.left - c / 2, r.bottom - c, r.left + c, r.bottom + c / 2))
                region.union(Rect(r.right - c, r.bottom - c, r.right + c / 2, r.bottom + c / 2))
                if (menu.open) region.union(menuRect())
            }
        }
        host.requestLayout()
    }

    private fun menuRect(): Rect {
        val left = menu.translationX.toInt()
        val top = menu.translationY.toInt()
        return Rect(left, top, left + menu.width, top + menu.height)
    }

    // ---- Touch ---------------------------------------------------------------------------------

    private var grab = Grab.NONE
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var startS = 1f
    private var fromLeft = false
    private var moved = false
    private var hotCorner = 0
    private var overTrash = false
    private var velocity: VelocityTracker? = null

    private fun onTouch(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            grab = pick(e.x, e.y)
            if (grab == Grab.NONE) return false
            if (grab != Grab.CONTENT && grab != Grab.SIDE) stopSprings()
            if (grab != Grab.LINE) hideMenu()
            downX = e.x
            downY = e.y
            startX = x
            startY = y
            startS = s
            moved = false
            hotCorner = 0
            overTrash = false
            velocity = VelocityTracker.obtain()
        }
        velocity?.addMovement(e)
        when (grab) {
            Grab.CONTENT -> {
                // Skips the wait for the next frame: the app batches its own touches anyway.
                if (action == MotionEvent.ACTION_DOWN) host.requestUnbufferedDispatch(e)
                forward(e)
                if (action == MotionEvent.ACTION_UP) watchKeyboard(e)
            }
            Grab.SIDE -> onSide(e)
            Grab.LINE -> onLine(e)
            Grab.CORNER -> onCorner(e)
            Grab.MINI -> onMini(e)
            Grab.NONE -> Unit
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            velocity?.recycle()
            velocity = null
            grab = Grab.NONE
        }
        return true
    }

    private fun pick(px: Float, py: Float): Grab {
        if (mode == Mode.CLOSING) return Grab.NONE
        if (mode != Mode.WINDOW) return Grab.MINI
        val right = x + contentW * s
        val bottom = y + contentH * s
        val c = CORNER_TOUCH_DP * density
        // Corners are grabbed on and just outside the rounded edge, not inside the app.
        val low = py > bottom - c * 0.35f
        val atLeft = low && px < x + c * 0.35f || py > bottom && px < x + c
        val atRight = low && px > right - c * 0.35f || py > bottom && px > right - c
        return when {
            atLeft || atRight -> {
                fromLeft = atLeft
                Grab.CORNER
            }
            py > bottom -> Grab.LINE
            px < x || px > right || py < y -> Grab.NONE
            px < x + SIDE_DP * density || px > right - SIDE_DP * density -> {
                fromLeft = px < (x + right) / 2
                Grab.SIDE
            }
            else -> Grab.CONTENT
        }
    }

    private fun passedSlop(e: MotionEvent): Boolean {
        if (!moved && hypot(e.x - downX, e.y - downY) > SLOP_DP * density) {
            moved = true
            // Start from here, so the window does not jump by the slop.
            downX = e.x
            downY = e.y
        }
        return moved
    }

    private fun follow(e: MotionEvent) {
        x = startX + e.x - downX
        y = startY + e.y - downY
        place()
    }

    /**
     * Keeps the line under the finger. Pushed up against the top of the screen, the window gets
     * smaller instead of sliding out of sight, until it has the size it will have in the corner.
     */
    private fun followLine(e: MotionEvent) {
        val centre = startX + contentW * startS / 2 + e.x - downX
        val bottom = startY + contentH * startS + e.y - downY
        val top = min(startY, MINI_MARGIN_DP * density)
        s = ((bottom - top) / contentH).coerceIn(min(miniScale(), startS), startS)
        x = centre - contentW * s / 2
        y = bottom - contentH * s
        place()
    }

    private fun onLine(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> line.press(true)
            MotionEvent.ACTION_MOVE -> if (passedSlop(e)) {
                hideMenu()
                followLine(e)
                aimAtCorner(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                line.press(false)
                hint.show(false)
                if (moved) dropWindow(e) else toggleMenu()
            }
            MotionEvent.ACTION_CANCEL -> {
                line.press(false)
                hint.show(false)
                springTo(clamp(scale = startS))
            }
        }
    }

    private fun dropWindow(e: MotionEvent) {
        velocity?.computeCurrentVelocity(1000)
        val vx = velocity?.xVelocity ?: 0f
        val vy = velocity?.yVelocity ?: 0f
        // Only a short, fast swipe is a flick; moving the window around never closes it.
        val flick = e.eventTime - e.downTime < FLICK_MS && hypot(vx, vy) > FLICK_DP * density
        when {
            hotCorner != 0 -> goMini(hotCorner > 0, vx = vx, vy = vy)
            flick && vy < 0 && abs(vx) > abs(vy) * 0.35f -> goMini(vx > 0, vx = vx, vy = vy)
            flick && vy < 0 -> close(flyUp = true, vy = vy)
            flick && vy > abs(vx) -> goFullScreen()
            else -> {
                val target = clamp(vx * GLIDE, vy * GLIDE, startS)
                springTo(target, vx, vy)
                savePlace(target)
            }
        }
    }

    /** Shows where the window will land once it is in a top corner or pushed small enough. */
    private fun aimAtCorner(px: Float, py: Float) {
        val side = screenW * CORNER_AIM_W
        val inCorner = py < screenH * CORNER_AIM_H && (px < side || px > screenW - side)
        val small = s < (startS + miniScale()) / 2
        val now = if (!inCorner && !small) 0 else if (px > screenW / 2) 1 else -1
        if (now == hotCorner) return
        hotCorner = now
        if (now != 0) {
            val t = miniTarget(now > 0)
            hint.place(t.x, t.y, contentW * t.s, contentH * t.s, CORNER_DP * density * t.s)
            host.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
        }
        hint.show(now != 0)
    }

    private fun onCorner(e: MotionEvent) {
        val arc = arcs[if (fromLeft) 0 else 1]
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                arc.press(true)
                // The opposite side of the window stays where it is.
                startX = if (fromLeft) x + contentW * s else x
            }
            MotionEvent.ACTION_MOVE -> if (passedSlop(e)) {
                val w = if (fromLeft) startX - e.x else e.x - startX
                // Whichever way the finger pulls further decides; the shape stays the same.
                s = max(w / contentW, (e.y - y) / contentH).coerceIn(MIN_SCALE, maxScale())
                if (fromLeft) x = startX - contentW * s
                place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                arc.press(false)
                val target = clamp()
                springTo(target)
                if (moved) savePlace(target)
            }
        }
    }

    private fun onMini(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (passedSlop(e)) {
                trash.placeAt(screenW / 2f, screenH - TrashTarget.SIZE_DP * density)
                trash.show(true)
                follow(e)
                val near = hypot(e.x - trash.centerX, e.y - trash.centerY) < TRASH_DP * density
                if (near != overTrash) {
                    overTrash = near
                    trash.highlight(near)
                    if (near) host.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
                }
            }
            MotionEvent.ACTION_UP -> {
                trash.show(false)
                when {
                    moved && overTrash -> close()
                    moved -> dropMini()
                    mode == Mode.TUCKED -> goMini(onRight, y)
                    else -> goWindow()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                trash.show(false)
                goMini(onRight, y)
            }
        }
    }

    private fun dropMini() {
        velocity?.computeCurrentVelocity(1000)
        val vx = velocity?.xVelocity ?: 0f
        val vy = velocity?.yVelocity ?: 0f
        val w = contentW * s
        val right = x + w / 2 + vx * GLIDE > screenW / 2
        val outside = max(-x, x + w - screenW) / w
        val outward = if (right) vx else -vx
        if (outside > TUCK_OUTSIDE || outside > 0 && outward > FLICK_DP * density) {
            goTucked(right, vx)
        } else {
            goMini(right, y + vy * GLIDE, vx, vy)
        }
    }

    // ---- Back from the window's side edge ------------------------------------------------------

    /** The first touch near the side edge, kept until it is clear it is not a back swipe. */
    private var heldDown: MotionEvent? = null

    /** Held still: the app gets the touch after all, for its long presses. */
    private val giveUpBack = Runnable {
        if (grab == Grab.SIDE && !moved) {
            releaseHeld()
            grab = Grab.CONTENT
        }
    }

    private fun onSide(e: MotionEvent) {
        val inward = if (fromLeft) e.x - downX else downX - e.x
        val slop = SLOP_DP * density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                heldDown = MotionEvent.obtain(e)
                handler.postDelayed(giveUpBack, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = abs(e.y - downY)
                if (!moved && (dy > slop && dy > inward || inward < -slop)) {
                    releaseHeld()
                    grab = Grab.CONTENT
                    forward(e)
                } else if (moved || inward > slop) {
                    moved = true
                    val edge = if (fromLeft) x else x + contentW * s
                    backChip.follow(edge, downY, fromLeft, inward / (BACK_DP * density))
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Two fingers: the app's own gesture, such as a pinch.
                backChip.finish(false)
                releaseHeld()
                grab = Grab.CONTENT
                forward(e)
            }
            MotionEvent.ACTION_UP -> if (moved) {
                val back = inward > BACK_DP * density
                backChip.finish(back)
                dropHeld()
                if (back) sendBack()
            } else {
                releaseHeld()
                forward(e)
                watchKeyboard(e)
            }
            MotionEvent.ACTION_CANCEL -> {
                backChip.finish(false)
                dropHeld()
            }
        }
    }

    private fun releaseHeld() {
        heldDown?.let(::forward)
        dropHeld()
    }

    private fun dropHeld() {
        handler.removeCallbacks(giveUpBack)
        heldDown?.recycle()
        heldDown = null
    }

    // ---- Input into the app --------------------------------------------------------------------

    /** Hands a touch to the app, translated from the screen to the app's own display. */
    private fun forward(e: MotionEvent) {
        val n = e.pointerCount
        val props = Array(n) { i -> MotionEvent.PointerProperties().also { e.getPointerProperties(i, it) } }
        val coords = Array(n) { MotionEvent.PointerCoords() }
        fun load(history: Int) {
            for (i in 0 until n) {
                if (history < 0) e.getPointerCoords(i, coords[i])
                else e.getHistoricalPointerCoords(i, history, coords[i])
                coords[i].x = (coords[i].x - x) / s
                coords[i].y = (coords[i].y - y) / s
            }
        }
        val history = e.historySize
        load(if (history > 0) 0 else -1)
        val out = MotionEvent.obtain(
            e.downTime,
            if (history > 0) e.getHistoricalEventTime(0) else e.eventTime,
            e.action, n, props, coords, e.metaState, e.buttonState, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        for (h in 1 until history) {
            load(h)
            out.addBatch(e.getHistoricalEventTime(h), coords, e.metaState)
        }
        if (history > 0) {
            load(-1)
            out.addBatch(e.eventTime, coords, e.metaState)
        }
        inject(out)
        out.recycle()
    }

    private fun sendBack() {
        hideMenu()
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(
                KeyEvent(
                    now, now, action, KeyEvent.KEYCODE_BACK, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY, InputDevice.SOURCE_KEYBOARD,
                ),
            )
        }
    }

    private fun inject(event: InputEvent) {
        if (displayId == Display.INVALID_DISPLAY) return
        event.displayId = displayId
        runCatching { InputManagerGlobal.getInstance().injectInputEvent(event, INJECT_ASYNC) }
            .onFailure { Logging.e(TAG, "inject failed", it) }
    }

    // ---- Keyboard ------------------------------------------------------------------------------

    /** Top edge of the open keyboard, 0 while there is none. */
    private var keyboardTop = 0
    private var keyboardChecks = 0

    /** Where the app was last tapped, on its own display: most likely the text field in use. */
    private var tapY = 0f

    /** After a tap in the app the keyboard may open; follow it until it is gone again. */
    private fun watchKeyboard(up: MotionEvent) {
        if (hypot(up.x - downX, up.y - downY) < SLOP_DP * 2 * density) tapY = (up.y - y) / s
        keyboardChecks = KEYBOARD_CHECKS
        handler.removeCallbacks(checkKeyboard)
        handler.postDelayed(checkKeyboard, KEYBOARD_MS)
    }

    private val checkKeyboard = object : Runnable {
        override fun run() {
            if (mode == Mode.CLOSING) return
            val ime = WindowInsets.Type.ime()
            val insets = windowManager.currentWindowMetrics.windowInsets
            val top = if (insets.isVisible(ime)) screenH - insets.getInsets(ime).bottom else 0
            if (top != keyboardTop) {
                keyboardTop = top
                if (mode == Mode.WINDOW && grab == Grab.NONE) avoidKeyboard()
            }
            if (keyboardTop > 0 || keyboardChecks-- > 0) handler.postDelayed(this, KEYBOARD_MS)
        }
    }

    /** Lifts the window only as far as the tapped text field needs to clear the keyboard. */
    private fun avoidKeyboard() {
        if (keyboardTop == 0) return springTo(homeTarget())
        val room = FIELD_DP * contentW / LOGICAL_WIDTH_DP
        val field = y + min(tapY + room, contentH.toFloat()) * s
        if (field > keyboardTop) springTo(Target(x, y - (field - keyboardTop), s))
    }

    // ---- Overlay window ------------------------------------------------------------------------

    private fun onScreenSize(w: Int, h: Int) {
        if (w == screenW && h == screenH || w == 0 || h == 0) return
        screenW = w
        screenH = h
        when (mode) {
            Mode.WINDOW -> springTo(homeTarget())
            Mode.MINI -> springTo(miniTarget(onRight))
            Mode.TUCKED -> goTucked(onRight, 0f)
            Mode.CLOSING -> Unit
        }
    }

    private inner class Host : FrameLayout(context), ViewTreeObserver.OnComputeInternalInsetsListener {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnComputeInternalInsetsListener(this)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnComputeInternalInsetsListener(this)
            super.onDetachedFromWindow()
        }

        override fun onComputeInternalInsets(info: ViewTreeObserver.InternalInsetsInfo) {
            info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            info.touchableRegion.set(region)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            post { onScreenSize(w, h) }
        }

        /** Only the menu's buttons handle their own touches. */
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean =
            !(menu.open && menuRect().contains(e.x.toInt(), e.y.toInt()))

        override fun onTouchEvent(e: MotionEvent): Boolean = onTouch(e)
    }

    private class RoundOutline(private val radius: Float) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) =
            outline.setRoundRect(0, 0, view.width, view.height, radius)
    }

    companion object {
        private const val TAG = "FloatingApp"

        /** Width the app believes its screen has: a normal phone, whatever the window's size. */
        private const val LOGICAL_WIDTH_DP = 400

        private const val DISPLAY_FLAGS =
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_FOCUS

        private const val INJECT_ASYNC = 0 // InputManager.INJECT_INPUT_EVENT_MODE_ASYNC

        private const val CORNER_DP = 24
        private const val SHADOW_DP = 14
        private const val TOP_MARGIN_DP = 6
        private const val LINE_GAP_DP = 5
        private const val LINE_ZONE_DP = 26
        private const val LINE_TOUCH_DP = 132
        private const val CORNER_TOUCH_DP = 34
        private const val SIDE_DP = 12
        private const val BACK_DP = 34
        private const val SLOP_DP = 6
        private const val TRASH_DP = 60
        private const val PEEK_DP = 14
        private const val TUCK_TOUCH_DP = 12
        private const val MINI_MARGIN_DP = 10

        private const val MIN_SCALE = 0.6f
        private const val MINI_HEIGHT = 0.44f
        private const val TUCK_OUTSIDE = 0.4f
        private const val CORNER_AIM_W = 0.14f
        private const val CORNER_AIM_H = 0.26f

        /** Seconds of travel a released window glides on for. */
        private const val GLIDE = 0.09f
        private const val FLICK_MS = 300L
        private const val FLICK_DP = 900

        private const val COVER_MS = 450L
        private const val EMPTY_MS = 500L
        private const val ADOPT_DELAY_MS = 1800L
        private const val GIVE_UP_MS = 6000L
        private const val HOLD_MS = 160L
        private const val MENU_MS = 3000L
        private const val FULL_GROW_MS = 160L
        private const val FULL_HANDOVER_MS = 260L
        private const val CLOSE_TIMEOUT_MS = 700L
        private const val KEYBOARD_MS = 150L

        /** Height kept free under a tapped text field, in the app's own dp. */
        private const val FIELD_DP = 48f
        private const val KEYBOARD_CHECKS = 10
    }
}
