/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.resolution

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.os.UserHandle
import android.util.Log
import android.view.Display
import android.view.WindowManagerGlobal
import androidx.preference.PreferenceManager
import kotlin.math.roundToInt

/**
 * Screen resolution like HyperOS: the panel only has a WQHD+ mode, so FHD+ is the same mode
 * rendered at 3/4 size and scaled up by the display hardware. The density follows the size so
 * the user's display size setting stays the same.
 */
object ResolutionUtils {
    private const val TAG = "Resolution"
    private const val KEY_MODE = "resolution_mode"

    enum class Mode { WQHD, FHD, AUTO }

    /** Auto switches to FHD+ at or below this battery level when not charging. */
    const val AUTO_LOW_BATTERY = 20

    private val wm get() = WindowManagerGlobal.getWindowManagerService()!!

    fun getMode(context: Context): Mode =
        PreferenceManager.getDefaultSharedPreferences(context).getString(KEY_MODE, null)
            ?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
            ?: if (isFhdActive()) Mode.FHD else Mode.WQHD

    fun setMode(context: Context, mode: Mode) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(KEY_MODE, mode.name).apply()
        when (mode) {
            Mode.WQHD -> apply(fhd = false)
            Mode.FHD -> apply(fhd = true)
            Mode.AUTO -> Unit // the service applies it at the next screen off
        }
        if (mode == Mode.AUTO) startService(context) else stopService(context)
    }

    fun isSupported(): Boolean = runCatching {
        val p = Point().also { wm.getInitialDisplaySize(Display.DEFAULT_DISPLAY, it) }
        minOf(p.x, p.y) >= 1440
    }.getOrDefault(false)

    fun isFhdActive(): Boolean = runCatching {
        val init = Point().also { wm.getInitialDisplaySize(Display.DEFAULT_DISPLAY, it) }
        val base = Point().also { wm.getBaseDisplaySize(Display.DEFAULT_DISPLAY, it) }
        minOf(base.x, base.y) < minOf(init.x, init.y)
    }.getOrDefault(false)

    /** Switches between the panel's full size and 3/4 of it, scaling the density along. */
    fun apply(fhd: Boolean) {
        runCatching {
            val d = Display.DEFAULT_DISPLAY
            val init = Point().also { wm.getInitialDisplaySize(d, it) }
            val base = Point().also { wm.getBaseDisplaySize(d, it) }
            val targetW = if (fhd) init.x * 3 / 4 else init.x
            val targetH = if (fhd) init.y * 3 / 4 else init.y
            if (base.x == targetW && base.y == targetH) return
            val density = (wm.getBaseDisplayDensity(d).toFloat() * targetW / base.x).roundToInt()
            if (fhd) wm.setForcedDisplaySize(d, targetW, targetH) else wm.clearForcedDisplaySize(d)
            if (density == wm.getInitialDisplayDensity(d)) {
                wm.clearForcedDisplayDensityForUser(d, UserHandle.USER_CURRENT)
            } else {
                wm.setForcedDisplayDensityForUser(d, density, UserHandle.USER_CURRENT)
            }
            Log.i(TAG, "Resolution ${targetW}x$targetH, density $density")
        }.onFailure { Log.e(TAG, "Failed to change resolution", it) }
    }

    fun startServiceIfAuto(context: Context) {
        if (getMode(context) == Mode.AUTO) startService(context)
    }

    private fun startService(context: Context) {
        context.startService(Intent(context, ResolutionService::class.java))
    }

    private fun stopService(context: Context) {
        context.stopService(Intent(context, ResolutionService::class.java))
    }
}
