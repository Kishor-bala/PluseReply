package com.pulsereply.autoresponder.service

import android.Manifest
import android.app.PendingIntent
import android.app.RemoteInput
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.engine.EchoGuard
import com.pulsereply.autoresponder.engine.EvaluationOutcome
import com.pulsereply.autoresponder.engine.NotificationParser
import com.pulsereply.autoresponder.engine.ReplyCapability
import com.pulsereply.autoresponder.engine.RuleEngine
import com.pulsereply.autoresponder.model.ReplyLogEntry
import com.pulsereply.autoresponder.model.ReplyStatus
import com.pulsereply.autoresponder.model.SupportedApp
import com.pulsereply.autoresponder.voice.TtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AutoReplyListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        AppRepository.init(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onDestroy() {
        super.onDestroy()
        isConnected = false
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val startElapsed = SystemClock.elapsedRealtime()
        val snap = AppRepository.snapshot
        val settings = snap.settings

        if (!settings.masterEnabled) return
        if (sbn.packageName == packageName) return
        if (!settings.enabledPackages.contains(sbn.packageName)) return

        if (settings.bluetoothDrivingMode && !isBluetoothAudioConnected()) {
            return
        }

        val parsed = NotificationParser.parse(sbn, settings.ownDisplayNames) ?: return
        val nowMs = System.currentTimeMillis()

        if (EchoGuard.isSelfEcho(parsed.packageName, parsed.chatKey, parsed.text, nowMs)) {
            return
        }

        if (settings.ttsReadIncoming) {
            TtsManager.speak(applicationContext, "${parsed.sender} says: ${parsed.text}")
        }

        val outcome = RuleEngine.evaluate(
            context = applicationContext,
            snapshot = snap,
            packageName = parsed.packageName,
            sender = parsed.sender,
            chatName = parsed.chatName,
            chatKey = parsed.chatKey,
            isGroup = parsed.isGroup,
            incomingText = parsed.text,
            nowMs = nowMs
        )

        when (outcome) {
            is EvaluationOutcome.Matched -> {
                val cap = parsed.replyCapability
                if (cap == null) {
                    val latency = SystemClock.elapsedRealtime() - startElapsed
                    AppRepository.addLog(
                        ReplyLogEntry(
                            packageName = parsed.packageName,
                            appLabel = SupportedApp.labelFor(parsed.packageName),
                            sender = parsed.sender,
                            chatName = parsed.chatName,
                            isGroup = parsed.isGroup,
                            incomingText = parsed.text,
                            matchedRuleName = outcome.rule.name,
                            replyText = outcome.replyText,
                            status = ReplyStatus.NO_REMOTE_INPUT,
                            latencyMs = latency
                        )
                    )
                    return
                }

                // Mark echo/cooldown immediately before async delay so rapid bursts don't double-fire
                EchoGuard.recordSent(
                    parsed.packageName,
                    parsed.chatKey,
                    outcome.replyText,
                    outcome.rule.id,
                    nowMs
                )

                val delayMs = outcome.rule.delaySeconds.coerceIn(0, 30) * 1000L
                serviceScope.launch {
                    if (delayMs > 0L) delay(delayMs)
                    val sentOk = dispatchRemoteInput(cap, outcome.replyText)
                    val latency = SystemClock.elapsedRealtime() - startElapsed
                    AppRepository.addLog(
                        ReplyLogEntry(
                            packageName = parsed.packageName,
                            appLabel = SupportedApp.labelFor(parsed.packageName),
                            sender = parsed.sender,
                            chatName = parsed.chatName,
                            isGroup = parsed.isGroup,
                            incomingText = parsed.text,
                            matchedRuleName = outcome.rule.name,
                            replyText = outcome.replyText,
                            status = if (sentOk) ReplyStatus.SENT else ReplyStatus.FAILED,
                            latencyMs = latency
                        )
                    )
                }
            }

            is EvaluationOutcome.FilteredOut -> Unit
            EvaluationOutcome.NoMatch -> Unit
        }
    }

    private fun dispatchRemoteInput(capability: ReplyCapability, replyText: String): Boolean {
        return try {
            val intent = Intent()
            val bundle = Bundle()
            for (remoteInput in capability.remoteInputs) {
                bundle.putCharSequence(remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(capability.remoteInputs, intent, bundle)
            capability.action.actionIntent.send(applicationContext, 0, intent)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun isBluetoothAudioConnected(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching {
            val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: BluetoothAdapter.getDefaultAdapter() ?: return false
            if (!adapter.isEnabled) return false
            val a2dp = adapter.getProfileConnectionState(BluetoothProfile.A2DP)
            val headset = adapter.getProfileConnectionState(BluetoothProfile.HEADSET)
            a2dp == BluetoothProfile.STATE_CONNECTED || headset == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        fun isNotificationAccessGranted(context: Context): Boolean {
            val enabledListeners = android.provider.Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val target = ComponentName(context, AutoReplyListenerService::class.java).flattenToString()
            return enabledListeners.split(":").any { it.equals(target, ignoreCase = true) }
        }
    }
}
