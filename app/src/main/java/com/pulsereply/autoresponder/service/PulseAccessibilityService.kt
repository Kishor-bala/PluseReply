package com.pulsereply.autoresponder.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.pulsereply.autoresponder.automation.ScreenHierarchySnapshot
import com.pulsereply.autoresponder.automation.UiInspector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PulseAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastAutoCaptureMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connectedFlow.value = true
        refreshSnapshot()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        // Lightweight throttle (~250ms) so passive monitoring stays fast and low-overhead
        if (now - lastAutoCaptureMs >= 250L) {
            lastAutoCaptureMs = now
            _latestSnapshotFlow.value = UiInspector.captureScreen(this)
        }
    }

    override fun onInterrupt() {
        // No persistent resources held across interrupts
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        _connectedFlow.value = false
    }

    fun refreshSnapshot(): ScreenHierarchySnapshot {
        val snap = UiInspector.captureScreen(this)
        _latestSnapshotFlow.value = snap
        lastAutoCaptureMs = snap.capturedAtMs
        return snap
    }

    companion object {
        @Volatile
        var instance: PulseAccessibilityService? = null
            private set

        private val _connectedFlow = MutableStateFlow(false)
        val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

        private val _latestSnapshotFlow = MutableStateFlow<ScreenHierarchySnapshot?>(null)
        val latestSnapshotFlow: StateFlow<ScreenHierarchySnapshot?> = _latestSnapshotFlow.asStateFlow()

        fun isAccessibilityEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val target = ComponentName(context, PulseAccessibilityService::class.java).flattenToString()
            return enabled.split(":").any { it.equals(target, ignoreCase = true) }
        }
    }
}
