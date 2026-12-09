package com.pulsereply.autoresponder.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.pulsereply.autoresponder.service.PulseAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object UiAutomationEngine {

    private fun requireActiveService(context: Context): Pair<PulseAccessibilityService?, String?> {
        val status = ScreenStateMonitor.check(context)
        if (!status.screenAwake) {
            return null to "Blocked: Screen is off"
        }
        if (!status.deviceUnlocked) {
            return null to "Blocked: Device is locked (lock-screen security respected)"
        }
        val svc = PulseAccessibilityService.instance
            ?: return null to "Blocked: Accessibility Service is not enabled or connected"
        return svc to null
    }

    fun inspectCurrentScreen(context: Context): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")
        val snap = svc.refreshSnapshot()
        return ActionOutcome(
            success = true,
            message = snap.compactSummary(),
            verifiedStateChange = false,
            snapshotAfter = snap
        )
    }

    suspend fun clickNode(context: Context, target: ActionTarget): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val before = svc.refreshSnapshot()
        val node = UiInspector.findMatchingLiveNode(svc, target)
            ?: return ActionOutcome(false, "Target not found on screen", snapshotAfter = before)

        val clickableTarget = findClickableAncestor(node)
        var clicked = false
        var usedGestureFallback = false

        if (clickableTarget != null) {
            clicked = clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        if (!clicked) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                usedGestureFallback = true
                clicked = dispatchTapGesture(svc, rect.exactCenterX(), rect.exactCenterY(), 90L)
            }
        }

        delay(220L)
        val after = svc.refreshSnapshot()
        val uiChanged = before.activePackage != after.activePackage || before.nodes != after.nodes

        return if (clicked) {
            val mode = if (usedGestureFallback) "gesture fallback" else "node ACTION_CLICK"
            ActionOutcome(
                success = true,
                message = "Clicked via $mode (${after.compactSummary()})",
                verifiedStateChange = uiChanged,
                snapshotAfter = after
            )
        } else {
            ActionOutcome(false, "Click rejected by target node/gesture", snapshotAfter = after)
        }
    }

    suspend fun tapCoordinates(context: Context, x: Float, y: Float): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val before = svc.refreshSnapshot()
        val ok = dispatchTapGesture(svc, x, y, 90L)
        delay(220L)
        val after = svc.refreshSnapshot()
        val changed = before.activePackage != after.activePackage || before.nodes != after.nodes

        return if (ok) {
            ActionOutcome(true, "Tapped (${x.toInt()}, ${y.toInt()})", verifiedStateChange = changed, snapshotAfter = after)
        } else {
            ActionOutcome(false, "Gesture tap cancelled or rejected at (${x.toInt()}, ${y.toInt()})", snapshotAfter = after)
        }
    }

    suspend fun longPress(context: Context, target: ActionTarget): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val before = svc.refreshSnapshot()
        if (target.x != null && target.y != null) {
            val ok = dispatchTapGesture(svc, target.x, target.y, 750L)
            delay(200L)
            val after = svc.refreshSnapshot()
            return ActionOutcome(
                success = ok,
                message = if (ok) "Long-pressed (${target.x.toInt()}, ${target.y.toInt()})" else "Long-press cancelled",
                verifiedStateChange = before.nodes != after.nodes,
                snapshotAfter = after
            )
        }

        val node = UiInspector.findMatchingLiveNode(svc, target)
            ?: return ActionOutcome(false, "Long-press target not found", snapshotAfter = before)

        val ok = if (node.isLongClickable) {
            node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        } else {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            dispatchTapGesture(svc, rect.exactCenterX(), rect.exactCenterY(), 750L)
        }
        delay(220L)
        val after = svc.refreshSnapshot()
        return ActionOutcome(
            success = ok,
            message = if (ok) "Long-pressed element" else "Long-press failed",
            verifiedStateChange = before.nodes != after.nodes,
            snapshotAfter = after
        )
    }

    suspend fun swipe(context: Context, direction: SwipeDirection): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val dm = svc.resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f

        val (sx, sy, ex, ey) = when (direction) {
            SwipeDirection.UP -> arrayOf(cx, h * 0.72f, cx, h * 0.28f)
            SwipeDirection.DOWN -> arrayOf(cx, h * 0.28f, cx, h * 0.72f)
            SwipeDirection.LEFT -> arrayOf(w * 0.80f, cy, w * 0.20f, cy)
            SwipeDirection.RIGHT -> arrayOf(w * 0.20f, cy, w * 0.80f, cy)
        }

        val before = svc.refreshSnapshot()
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val ok = dispatchPathGesture(svc, path, 320L)
        delay(220L)
        val after = svc.refreshSnapshot()
        return ActionOutcome(
            success = ok,
            message = if (ok) "Swiped ${direction.name.lowercase()}" else "Swipe gesture cancelled",
            verifiedStateChange = before.nodes != after.nodes,
            snapshotAfter = after
        )
    }

    suspend fun scroll(context: Context, direction: ScrollDirection): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val before = svc.refreshSnapshot()
        val scrollable = UiInspector.findScrollableNode(svc)
        val action = if (direction == ScrollDirection.FORWARD) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        if (scrollable != null && scrollable.performAction(action)) {
            delay(220L)
            val after = svc.refreshSnapshot()
            return ActionOutcome(
                success = true,
                message = "Scrolled ${direction.name.lowercase()} via accessibility node",
                verifiedStateChange = before.nodes != after.nodes,
                snapshotAfter = after
            )
        }

        // Gesture fallback when scrollable node isn't exposed (e.g., custom canvas/WebView)
        val swipeDir = if (direction == ScrollDirection.FORWARD) SwipeDirection.UP else SwipeDirection.DOWN
        return swipe(context, swipeDir)
    }

    suspend fun typeText(
        context: Context,
        target: ActionTarget,
        input: String,
        mode: TextInputMode
    ): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val node = UiInspector.findMatchingLiveNode(
            svc,
            if (target.type.isNullOrBlank()) target.copy(type = "text_field") else target
        ) ?: UiInspector.findAllEditableNodes(svc).getOrNull(target.index ?: 0)
            ?: return ActionOutcome(false, "No matching editable field found", snapshotAfter = svc.refreshSnapshot())

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(100L)

        val currentText = node.text?.toString().orEmpty()
        val finalText = when (mode) {
            TextInputMode.REPLACE -> input
            TextInputMode.APPEND -> if (currentText.isEmpty()) input else "$currentText$input"
        }

        val supportsSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        var applied = false

        if (supportsSetText) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
            }
            applied = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } else if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }) {
            // Clipboard paste fallback for editors that block ACTION_SET_TEXT
            val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("PulseReply", finalText))
            applied = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } else {
            return ActionOutcome(
                success = false,
                message = "This input field does not expose ACTION_SET_TEXT or ACTION_PASTE",
                osRestricted = true,
                snapshotAfter = svc.refreshSnapshot()
            )
        }

        delay(180L)
        val after = svc.refreshSnapshot()
        val updatedNode = UiInspector.findMatchingLiveNode(svc, target)
            ?: UiInspector.findAllEditableNodes(svc).getOrNull(target.index ?: 0)
        val verified = updatedNode?.text?.toString()?.contains(input) == true || applied

        return if (applied) {
            ActionOutcome(
                success = true,
                message = "Entered ${finalText.length} chars",
                verifiedStateChange = verified,
                snapshotAfter = after
            )
        } else {
            ActionOutcome(false, "Text input rejected by target field", snapshotAfter = after)
        }
    }

    suspend fun clearText(context: Context, target: ActionTarget): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val node = UiInspector.findMatchingLiveNode(
            svc,
            if (target.type.isNullOrBlank()) target.copy(type = "text_field") else target
        ) ?: UiInspector.findAllEditableNodes(svc).getOrNull(target.index ?: 0)
            ?: return ActionOutcome(false, "No editable field found to clear", snapshotAfter = svc.refreshSnapshot())

        val supportsSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        val cleared = if (supportsSetText) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } else {
            false
        }

        delay(150L)
        val after = svc.refreshSnapshot()
        return if (cleared) {
            ActionOutcome(true, "Cleared text field", verifiedStateChange = true, snapshotAfter = after)
        } else {
            ActionOutcome(
                success = false,
                message = "Field does not support ACTION_SET_TEXT clearing",
                osRestricted = true,
                snapshotAfter = after
            )
        }
    }

    suspend fun toggleSwitch(context: Context, target: ActionTarget, desiredChecked: Boolean?): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val node = UiInspector.findMatchingLiveNode(svc, target)
            ?: return ActionOutcome(false, "Switch/checkbox target not found", snapshotAfter = svc.refreshSnapshot())

        val beforeChecked = node.isChecked
        if (desiredChecked != null && beforeChecked == desiredChecked) {
            val snap = svc.refreshSnapshot()
            return ActionOutcome(true, "Already in desired state ($beforeChecked)", verifiedStateChange = false, snapshotAfter = snap)
        }

        val clickable = findClickableAncestor(node) ?: node
        val clicked = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(260L)
        val after = svc.refreshSnapshot()
        val afterNode = UiInspector.findMatchingLiveNode(svc, target)
        val nowChecked = afterNode?.isChecked

        return if (clicked && nowChecked != null && nowChecked != beforeChecked) {
            ActionOutcome(true, "Toggled state: $beforeChecked -> $nowChecked", verifiedStateChange = true, snapshotAfter = after)
        } else if (clicked) {
            ActionOutcome(true, "Clicked toggle (current verified state: ${nowChecked ?: "unknown"})", verifiedStateChange = nowChecked != beforeChecked, snapshotAfter = after)
        } else {
            ActionOutcome(false, "Unable to toggle control", snapshotAfter = after)
        }
    }

    suspend fun waitForElement(context: Context, target: ActionTarget, timeoutMs: Long, isCancelled: () -> Boolean): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")

        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(500L, 15_000L)
        while (System.currentTimeMillis() < deadline) {
            if (isCancelled()) return ActionOutcome(false, "Stopped by user")
            val found = UiInspector.findMatchingLiveNode(svc, target)
            if (found != null) {
                return ActionOutcome(true, "Element appeared", verifiedStateChange = true, snapshotAfter = svc.refreshSnapshot())
            }
            delay(180L)
        }
        return ActionOutcome(false, "Timed out waiting for element", snapshotAfter = svc.refreshSnapshot())
    }

    fun performGlobal(context: Context, actionId: Int, label: String): ActionOutcome {
        val (svc, err) = requireActiveService(context)
        if (svc == null) return ActionOutcome(false, err ?: "Unavailable")
        val ok = svc.performGlobalAction(actionId)
        return ActionOutcome(ok, if (ok) "Global action: $label" else "Failed global action: $label", verifiedStateChange = ok)
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 5) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent
            hops++
        }
        return null
    }

    private suspend fun dispatchTapGesture(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long
    ): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchPathGesture(service, path, durationMs)
    }

    private suspend fun dispatchPathGesture(
        service: AccessibilityService,
        path: Path,
        durationMs: Long
    ): Boolean = withTimeoutOrNull(durationMs + 2500L) {
        suspendCancellableCoroutine { cont ->
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(50L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    } ?: false
}
