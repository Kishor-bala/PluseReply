package com.pulsereply.autoresponder.automation

import android.accessibilityservice.AccessibilityService
import android.content.Context
import com.pulsereply.autoresponder.engine.AppLauncher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

object SafeWorkflowExecutor {

    private const val MAX_STEPS = 15
    private const val STEP_TIMEOUT_MS = 12_000L

    private val stopFlag = AtomicBoolean(false)

    private val _runningFlow = MutableStateFlow(false)
    val runningFlow: StateFlow<Boolean> = _runningFlow.asStateFlow()

    private val _logsFlow = MutableStateFlow<List<ExecutionLogEntry>>(emptyList())
    val logsFlow: StateFlow<List<ExecutionLogEntry>> = _logsFlow.asStateFlow()

    fun emergencyStop() {
        stopFlag.set(true)
        _runningFlow.value = false
        appendLog("EMERGENCY STOP", false, false, "Automation halted by user")
    }

    fun clearLogs() {
        _logsFlow.value = emptyList()
    }

    suspend fun executePlan(
        context: Context,
        steps: List<AutomationCommand>,
        confirmSensitive: suspend (AutomationCommand) -> Boolean
    ): ActionOutcome {
        if (steps.isEmpty()) {
            return ActionOutcome(false, "No executable steps in plan")
        }
        if (steps.size > MAX_STEPS) {
            return ActionOutcome(false, "Plan rejected: exceeds $MAX_STEPS-step safety cap")
        }

        stopFlag.set(false)
        _runningFlow.value = true
        var lastOutcome = ActionOutcome(true, "Completed")

        try {
            for ((idx, cmd) in steps.withIndex()) {
                if (stopFlag.get()) {
                    lastOutcome = ActionOutcome(false, "Aborted by Emergency Stop at step ${idx + 1}")
                    break
                }

                val lockState = ScreenStateMonitor.check(context)
                if (!lockState.canAutomate) {
                    val reason = if (!lockState.screenAwake) "Screen is off" else "Device is locked"
                    lastOutcome = ActionOutcome(false, "Safety stop: $reason")
                    appendLog(cmd.toSummary(), false, false, lastOutcome.message)
                    break
                }

                if (cmd.requiresConfirmation) {
                    val approved = confirmSensitive(cmd)
                    if (!approved) {
                        lastOutcome = ActionOutcome(false, "Cancelled sensitive step: ${cmd.toSummary()}")
                        appendLog(cmd.toSummary(), false, false, lastOutcome.message)
                        break
                    }
                }

                val stepOutcome = withTimeoutOrNull(STEP_TIMEOUT_MS) {
                    executeSingleCommand(context, cmd)
                } ?: ActionOutcome(false, "Step timed out after ${STEP_TIMEOUT_MS}ms")

                appendLog(
                    summary = "${idx + 1}/${steps.size}: ${cmd.toSummary()}",
                    success = stepOutcome.success,
                    verified = stepOutcome.verifiedStateChange,
                    detail = stepOutcome.message
                )
                lastOutcome = stepOutcome

                if (!stepOutcome.success) break
                delay(180L)
            }
        } finally {
            _runningFlow.value = false
        }
        return lastOutcome
    }

    suspend fun executeSingleCommand(context: Context, cmd: AutomationCommand): ActionOutcome {
        if (stopFlag.get()) return ActionOutcome(false, "Stopped")
        return when (cmd.action) {
            AutomationActionType.INSPECT_SCREEN -> UiAutomationEngine.inspectCurrentScreen(context)
            AutomationActionType.CLICK -> UiAutomationEngine.clickNode(context, cmd.target)
            AutomationActionType.TAP -> {
                val x = cmd.target.x
                val y = cmd.target.y
                if (x == null || y == null) ActionOutcome(false, "Missing x/y coordinates")
                else UiAutomationEngine.tapCoordinates(context, x, y)
            }
            AutomationActionType.LONG_PRESS -> UiAutomationEngine.longPress(context, cmd.target)
            AutomationActionType.SWIPE -> {
                val dir = runCatching {
                    SwipeDirection.valueOf((cmd.direction ?: "UP").uppercase())
                }.getOrDefault(SwipeDirection.UP)
                UiAutomationEngine.swipe(context, dir)
            }
            AutomationActionType.SCROLL -> {
                val dir = when ((cmd.direction ?: "DOWN").uppercase()) {
                    "UP", "BACKWARD" -> ScrollDirection.BACKWARD
                    else -> ScrollDirection.FORWARD
                }
                UiAutomationEngine.scroll(context, dir)
            }
            AutomationActionType.TYPE_TEXT -> {
                val txt = cmd.text ?: return ActionOutcome(false, "Missing text to enter")
                UiAutomationEngine.typeText(
                    context,
                    cmd.target,
                    txt,
                    if (cmd.append) TextInputMode.APPEND else TextInputMode.REPLACE
                )
            }
            AutomationActionType.CLEAR_TEXT -> UiAutomationEngine.clearText(context, cmd.target)
            AutomationActionType.TOGGLE_SWITCH -> UiAutomationEngine.toggleSwitch(context, cmd.target, cmd.desiredChecked)
            AutomationActionType.WAIT_FOR_ELEMENT -> UiAutomationEngine.waitForElement(
                context,
                cmd.target,
                cmd.timeoutMs
            ) { stopFlag.get() }
            AutomationActionType.LAUNCH_APP -> {
                val query = cmd.target.text ?: cmd.text.orEmpty()
                val launched = AppLauncher.launchByQuery(context, query)
                if (launched != null) {
                    delay(650L)
                    ActionOutcome(true, "Launched ${launched.label}", verifiedStateChange = true)
                } else {
                    ActionOutcome(false, "App '$query' not found")
                }
            }
            AutomationActionType.OPEN_SETTINGS -> executeSettingsCommand(context, cmd.text.orEmpty())
            AutomationActionType.GLOBAL_ACTION -> {
                val (id, label) = when ((cmd.text ?: "BACK").uppercase()) {
                    "HOME" -> AccessibilityService.GLOBAL_ACTION_HOME to "Home"
                    "RECENTS" -> AccessibilityService.GLOBAL_ACTION_RECENTS to "Recents"
                    "NOTIFICATIONS" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS to "Notifications"
                    "QUICK_SETTINGS" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS to "Quick Settings"
                    else -> AccessibilityService.GLOBAL_ACTION_BACK to "Back"
                }
                UiAutomationEngine.performGlobal(context, id, label)
            }
        }
    }

    private suspend fun executeSettingsCommand(context: Context, key: String): ActionOutcome {
        return when {
            key == "wifi_on" -> SettingsAutomation.attemptWifiToggle(context, true)
            key == "wifi_off" -> SettingsAutomation.attemptWifiToggle(context, false)
            key == "wifi" -> SettingsAutomation.openWifiSettings(context)
            key == "hotspot_on" -> SettingsAutomation.attemptHotspotToggle(context, true)
            key == "hotspot_off" -> SettingsAutomation.attemptHotspotToggle(context, false)
            key == "hotspot" -> SettingsAutomation.openHotspotSettings(context)
            key == "bluetooth" -> SettingsAutomation.openBluetoothSettings(context)
            key == "mobile_network" -> SettingsAutomation.openMobileNetworkSettings(context)
            key.startsWith("brightness:") -> {
                val pct = key.substringAfter(":").toIntOrNull() ?: 60
                SettingsAutomation.adjustBrightness(context, pct)
            }
            else -> SettingsAutomation.openWifiSettings(context)
        }
    }

    private fun appendLog(summary: String, success: Boolean, verified: Boolean, detail: String) {
        val entry = ExecutionLogEntry(
            commandSummary = summary,
            success = success,
            verified = verified,
            detail = detail
        )
        _logsFlow.value = listOf(entry) + _logsFlow.value.take(79)
    }
}
