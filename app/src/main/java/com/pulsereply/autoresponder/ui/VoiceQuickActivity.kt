package com.pulsereply.autoresponder.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pulsereply.autoresponder.voice.VoiceActionDispatcher
import com.pulsereply.autoresponder.voice.VoiceCommandOutcome
import kotlinx.coroutines.launch

class VoiceQuickActivity : AppCompatActivity() {

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            lifecycleScope.launch {
                val outcome = VoiceActionDispatcher.handleTranscript(this@VoiceQuickActivity, spoken)
                val toastText = when (outcome) {
                    is VoiceCommandOutcome.OpenedApp -> "Opened ${outcome.appName}"
                    is VoiceCommandOutcome.ToggledResponder ->
                        if (outcome.enabled) "PulseReply Active" else "PulseReply Paused"
                    is VoiceCommandOutcome.RanAutomation -> outcome.summary
                    is VoiceCommandOutcome.UpdatedQuickFallback -> "Updated reply"
                    is VoiceCommandOutcome.Unrecognized -> "Heard: ${outcome.transcript}"
                }
                Toast.makeText(this@VoiceQuickActivity, toastText, Toast.LENGTH_SHORT).show()
                finish()
            }
        } else {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a command (e.g. Open WhatsApp)")
        }
        runCatching { speechLauncher.launch(intent) }.onFailure {
            Toast.makeText(this, "No speech recognizer available", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
