package com.pulsereply.autoresponder.voice

import android.content.Context
import com.pulsereply.autoresponder.automation.AutomationCommand
import com.pulsereply.autoresponder.automation.NaturalLanguagePlanner
import com.pulsereply.autoresponder.automation.SafeWorkflowExecutor
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.engine.AppLauncher
import com.pulsereply.autoresponder.model.VoiceActionType
import com.pulsereply.autoresponder.service.PulseAccessibilityService

sealed class VoiceCommandOutcome {
    data class OpenedApp(val appName: String) : VoiceCommandOutcome()
    data class ToggledResponder(val enabled: Boolean) : VoiceCommandOutcome()
    data class RanAutomation(val summary: String) : VoiceCommandOutcome()
    data class UpdatedQuickFallback(val text: String) : VoiceCommandOutcome()
    data class Unrecognized(val transcript: String) : VoiceCommandOutcome()
}

object VoiceActionDispatcher {

    suspend fun handleTranscript(
        context: Context,
        rawText: String,
        confirmSensitive: suspend (AutomationCommand) -> Boolean = { false }
    ): VoiceCommandOutcome {
        val text = stripWakePhrase(rawText.trim())
        val lower = text.lowercase()
        if (lower.isEmpty()) return VoiceCommandOutcome.Unrecognized(rawText)

        // 1. User-configured custom voice phrases
        val shortcuts = AppRepository.shortcutsFlow.value
        val customMatch = shortcuts.firstOrNull { sc ->
            val p = sc.phrase.trim().lowercase()
            p.isNotEmpty() && (lower == p || lower.contains(p))
        }
        if (customMatch != null) {
            when (customMatch.actionType) {
                VoiceActionType.OPEN_APP -> {
                    if (AppLauncher.launchPackage(context, customMatch.targetPackage)) {
                        return VoiceCommandOutcome.OpenedApp(customMatch.targetLabel.ifEmpty { customMatch.targetPackage })
                    }
                }
                VoiceActionType.TOGGLE_AUTO_REPLY -> {
                    val state = AppRepository.toggleMaster()
                    return VoiceCommandOutcome.ToggledResponder(state)
                }
                VoiceActionType.SPEAK_STATUS -> {
                    val active = AppRepository.snapshot.settings.masterEnabled
                    val msg = if (active) "PulseReply is active" else "PulseReply is paused"
                    TtsManager.speak(context, msg)
                    return VoiceCommandOutcome.ToggledResponder(active)
                }
            }
        }

        // 2. Responder control phrases
        when {
            lower.contains("turn on auto") || lower.contains("enable auto") || lower.contains("start auto") -> {
                AppRepository.updateSettings { it.copy(masterEnabled = true) }
                return VoiceCommandOutcome.ToggledResponder(true)
            }
            lower.contains("turn off auto") || lower.contains("pause auto") || lower.contains("stop auto") -> {
                AppRepository.updateSettings { it.copy(masterEnabled = false) }
                return VoiceCommandOutcome.ToggledResponder(false)
            }
            lower == "stop automation" || lower == "emergency stop" -> {
                SafeWorkflowExecutor.emergencyStop()
                return VoiceCommandOutcome.RanAutomation("Emergency stop triggered")
            }
        }

        // 3. UI & Settings AI Automation Engine (Accessibility + Intents)
        val currentScreen = PulseAccessibilityService.latestSnapshotFlow.value
        val plan = NaturalLanguagePlanner.buildPlan(context, text, currentScreen)
        if (plan.isNotEmpty()) {
            val outcome = SafeWorkflowExecutor.executePlan(context, plan, confirmSensitive)
            return VoiceCommandOutcome.RanAutomation(outcome.message)
        }

        // 4. Fallback direct app name launch
        val directApp = AppLauncher.launchByQuery(context, lower)
        if (directApp != null) {
            return VoiceCommandOutcome.OpenedApp(directApp.label)
        }

        return VoiceCommandOutcome.Unrecognized(text)
    }

    private fun stripWakePhrase(input: String): String {
        val wake = AppRepository.snapshot.settings.wakePhrase.trim().lowercase()
        if (wake.isEmpty()) return input
        val lower = input.lowercase()
        return if (lower.startsWith(wake)) {
            input.substring(wake.length).trimStart(',', ' ', ':', '-')
        } else {
            input
        }
    }
}
