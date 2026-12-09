package com.pulsereply.autoresponder.automation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.delay

object SettingsAutomation {

    fun openWifiSettings(context: Context): ActionOutcome {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        return launchSettingsIntent(context, intent, "Opened Wi-Fi settings")
    }

    suspend fun attemptWifiToggle(context: Context, enable: Boolean): ActionOutcome {
        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val before = wifiMgr?.isWifiEnabled

        if (before == enable) {
            return ActionOutcome(
                success = true,
                message = "Wi-Fi is already ${if (enable) "enabled" else "disabled"}",
                verifiedStateChange = false
            )
        }

        // Open visible Wi-Fi panel/settings (Android 10+ blocks silent WifiManager.setWifiEnabled)
        val openRes = launchSettingsIntent(
            context,
            Intent(Settings.ACTION_WIFI_SETTINGS),
            "Opened Wi-Fi settings"
        )
        if (!openRes.success) return openRes

        delay(750L)

        // Try interacting with visible Switch in the Settings UI via Accessibility
        val toggleRes = UiAutomationEngine.toggleSwitch(
            context,
            ActionTarget(type = "switch", index = 0),
            desiredChecked = enable
        )

        delay(450L)
        val after = wifiMgr?.isWifiEnabled
        if (after == enable) {
            return ActionOutcome(
                success = true,
                message = "Verified Wi-Fi is now ${if (enable) "ON" else "OFF"}",
                verifiedStateChange = true,
                snapshotAfter = toggleRes.snapshotAfter
            )
        }

        return ActionOutcome(
            success = false,
            message = "Opened Wi-Fi settings, but Android 10+ restricts programmatic Wi-Fi toggling and Funtouch OS UI toggle did not confirm state change (current: $after). Please tap the Wi-Fi switch directly.",
            osRestricted = true,
            snapshotAfter = toggleRes.snapshotAfter
        )
    }

    fun openHotspotSettings(context: Context): ActionOutcome {
        val candidates = listOf(
            Intent().apply {
                component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
            },
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            val res = launchSettingsIntent(context, intent, "Opened Hotspot / Tethering settings")
            if (res.success) return res
        }
        return ActionOutcome(false, "Unable to open Hotspot settings on this device", osRestricted = true)
    }

    suspend fun attemptHotspotToggle(context: Context, enable: Boolean): ActionOutcome {
        val openRes = openHotspotSettings(context)
        if (!openRes.success) return openRes

        delay(800L)
        val snap = UiAutomationEngine.inspectCurrentScreen(context).snapshotAfter
        val hotspotNode = snap?.nodes?.firstOrNull { node ->
            node.role == "switch" ||
                node.text.contains("hotspot", ignoreCase = true) ||
                node.contentDescription.contains("hotspot", ignoreCase = true)
        }

        if (hotspotNode == null) {
            return ActionOutcome(
                success = false,
                message = "Opened Tethering settings, but no accessible Hotspot switch was detected on screen. Android blocks ordinary apps from directly toggling hotspot.",
                osRestricted = true,
                snapshotAfter = snap
            )
        }

        val toggleRes = UiAutomationEngine.toggleSwitch(
            context,
            ActionTarget(type = "switch", index = 0),
            desiredChecked = enable
        )

        return if (toggleRes.verifiedStateChange) {
            toggleRes.copy(message = "Hotspot switch updated via visible Settings UI (${toggleRes.message})")
        } else {
            ActionOutcome(
                success = false,
                message = "Android/OEM restricts programmatic hotspot control and visible toggle state could not be verified. Please toggle it manually in the opened screen.",
                osRestricted = true,
                snapshotAfter = toggleRes.snapshotAfter
            )
        }
    }

    fun openBluetoothSettings(context: Context): ActionOutcome =
        launchSettingsIntent(
            context,
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            "Opened Bluetooth settings (Android 13+ requires manual/visible toggle)"
        )

    fun openMobileNetworkSettings(context: Context): ActionOutcome {
        val primary = launchSettingsIntent(
            context,
            Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
            "Opened Mobile Network settings"
        )
        if (primary.success) return primary
        return launchSettingsIntent(
            context,
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
            "Opened Mobile Data / Roaming settings"
        )
    }

    fun adjustBrightness(context: Context, percent: Int): ActionOutcome {
        if (!Settings.System.canWrite(context)) {
            val permIntent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            launchSettingsIntent(context, permIntent, "Requested Modify System Settings permission")
            return ActionOutcome(
                success = false,
                message = "Android requires 'Modify system settings' permission to adjust brightness. Opened permission screen.",
                osRestricted = true
            )
        }

        val clamped = percent.coerceIn(5, 100)
        val value255 = (clamped * 255) / 100
        return runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                value255
            )
            val verified = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS
            )
            ActionOutcome(
                success = true,
                message = "Brightness set to $clamped% (verified raw=$verified/255)",
                verifiedStateChange = true
            )
        }.getOrElse { err ->
            ActionOutcome(false, "Failed to update brightness: ${err.message}", osRestricted = true)
        }
    }

    private fun launchSettingsIntent(context: Context, intent: Intent, okMessage: String): ActionOutcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            ActionOutcome(true, okMessage, verifiedStateChange = true)
        }.getOrElse { err ->
            ActionOutcome(false, "Failed to open settings screen: ${err.message}", osRestricted = true)
        }
    }
}
