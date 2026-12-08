package com.pulsereply.autoresponder.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

object TtsManager {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var pendingText: String? = null

    fun speak(context: Context, text: String) {
        if (text.isBlank()) return
        if (ready && tts != null) {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "pulse_${System.currentTimeMillis()}")
            return
        }
        pendingText = text
        if (tts == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    ready = true
                    pendingText?.let { queued ->
                        pendingText = null
                        tts?.speak(queued, TextToSpeech.QUEUE_ADD, null, "pulse_init")
                    }
                }
            }
        }
    }

    fun shutdown() {
        ready = false
        pendingText = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
