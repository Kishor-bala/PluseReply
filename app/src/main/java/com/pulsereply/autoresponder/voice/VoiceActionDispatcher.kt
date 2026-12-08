package com.pulsereply.autoresponder.voice

import android.content.Context
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.engine.AppLauncher
import com.pulsereply.autoresponder.model.VoiceActionType

sealed class VoiceCommandOutcome {
    data class OpenedApp(val appName: String) : VoiceCommandOutcome()
    data class ToggledResponder(val enabled: Boolean) : VoiceCommandOutcome()
    data class UpdatedQuickFallback(val text: String) : VoiceCommandOutcome()
    data class Unrecognized(val transcript: String) : VoiceCommandOutcome()
}

object VoiceActionDispatcher {

    suspend fun handleTranscript(context: Context, rawText: String): VoiceCommandOutcome {
        val text = rawText.trim()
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

        // 2. Built-in responder control phrases
        when {
            lower.contains("turn on") || lower.contains("enable auto") || lower.contains("start auto") -> {
                AppRepository.updateSettings { it.copy(masterEnabled = true) }
                return VoiceCommandOutcome.ToggledResponder(true)
            }
            lower.contains("turn off") || lower.contains("pause auto") || lower.contains("stop auto") -> {
                AppRepository.updateSettings { it.copy(masterEnabled = false) }
                return VoiceCommandOutcome.ToggledResponder(false)
            }
        }

        // 3. Built-in app launching ("open whatsapp", "launch instagram", "start gmail")
        val launchPrefixes = listOf("open ", "launch ", "start ", "go to ")
        for (prefix in launchPrefixes) {
            if (lower.startsWith(prefix)) {
                val query = lower.removePrefix(prefix).trim()
                val launched = AppLauncher.launchByQuery(context, query)
                if (launched != null) {
                    return VoiceCommandOutcome.OpenedApp(launched.label)
                }
            }
        }

        // 4. Direct app name match if user just speaks an app name
        val directApp = AppLauncher.launchByQuery(context, lower)
        if (directApp != null) {
            return VoiceCommandOutcome.OpenedApp(directApp.label)
        }

        return VoiceCommandOutcome.Unrecognized(text)
    }
}
