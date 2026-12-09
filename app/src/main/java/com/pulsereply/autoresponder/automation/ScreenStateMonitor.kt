package com.pulsereply.autoresponder.automation

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

data class DeviceAwakeStatus(
    val screenAwake: Boolean,
    val deviceUnlocked: Boolean
) {
    val canAutomate: Boolean get() = screenAwake && deviceUnlocked
}

/**
 * Checks physical screen power and lock-screen state.
 * Never attempts to bypass Android lock-screen security.
 */
object ScreenStateMonitor {

    fun check(context: Context): DeviceAwakeStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val awake = pm.isInteractive
        val unlocked = !km.isKeyguardLocked && !km.isDeviceLocked
        return DeviceAwakeStatus(screenAwake = awake, deviceUnlocked = unlocked)
    }
}
