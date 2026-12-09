package com.pulsereply.autoresponder.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.pulsereply.autoresponder.data.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground-armed wake-phrase monitor built on Android's official SpeechRecognizer.
 * Note: Android SpeechRecognizer operates on finite speech windows; when armed, it
 * restarts cleanly on completion/timeout while the screen is awake and the user keeps it active.
 */
object WakeWordSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var appCtx: Context? = null

    private val _statusFlow = MutableStateFlow("Wake monitor idle")
    val statusFlow: StateFlow<String> = _statusFlow.asStateFlow()

    fun start(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            _statusFlow.value = "Speech recognition unavailable on this device"
            return
        }
        active = true
        AppRepository.updateSettings { it.copy(wakeListeningEnabled = true) }
        mainHandler.post { beginCycle(ctx) }
    }

    fun stop() {
        active = false
        AppRepository.updateSettings { it.copy(wakeListeningEnabled = false) }
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            runCatching {
                recognizer?.stopListening()
                recognizer?.destroy()
            }
            recognizer = null
            _statusFlow.value = "Wake monitor paused"
        }
    }

    private fun beginCycle(ctx: Context) {
        if (!active) return
        runCatching { recognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = sr
        val wakePhrase = AppRepository.snapshot.settings.wakePhrase.trim().lowercase()
        _statusFlow.value = "Listening for \"$wakePhrase\"..."

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                if (active) {
                    mainHandler.postDelayed({ beginCycle(ctx) }, 650L)
                }
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()

                if (spoken.isNotEmpty()) {
                    val lower = spoken.lowercase()
                    if (wakePhrase.isEmpty() || lower.contains(wakePhrase)) {
                        val commandPart = if (wakePhrase.isNotEmpty()) {
                            lower.substringAfter(wakePhrase).trim()
                        } else {
                            spoken
                        }
                        if (commandPart.isNotEmpty()) {
                            _statusFlow.value = "Wake hit -> executing: $commandPart"
                            scope.launch {
                                val res = VoiceActionDispatcher.handleTranscript(ctx, commandPart)
                                _statusFlow.value = "Result: $res"
                            }
                        } else {
                            _statusFlow.value = "Wake heard — speak command after \"$wakePhrase\""
                        }
                    } else {
                        _statusFlow.value = "Ignored (no wake phrase): \"$spoken\""
                    }
                }
                if (active) {
                    mainHandler.postDelayed({ beginCycle(ctx) }, 450L)
                }
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { sr.startListening(intent) }.onFailure {
            _statusFlow.value = "Speech start error: ${it.message}"
            active = false
        }
    }
}
