/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.resolution

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager

/**
 * Auto resolution: FHD+ in battery saver or when the battery runs low off the charger, WQHD+
 * otherwise. A change restarts the visible apps, so it waits for the screen to go off.
 */
class ResolutionService : Service() {
    private var level = 100
    private var plugged = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, level)
                    plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
                Intent.ACTION_SCREEN_OFF -> applyWanted()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        })?.let { receiver.onReceive(this, it) }
        // Turning auto on with the screen off (e.g. at boot) can take effect at once.
        if (!getSystemService(PowerManager::class.java).isInteractive) applyWanted()
    }

    private fun applyWanted() {
        if (ResolutionUtils.getMode(this) != ResolutionUtils.Mode.AUTO) {
            stopSelf()
            return
        }
        val saver = getSystemService(PowerManager::class.java).isPowerSaveMode
        val low = !plugged && level <= ResolutionUtils.AUTO_LOW_BATTERY
        ResolutionUtils.apply(fhd = saver || low)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        unregisterReceiver(receiver)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
