package com.pulsereply.autoresponder.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pulsereply.autoresponder.R
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.data.SecureVault
import com.pulsereply.autoresponder.email.GmailMatchResult
import com.pulsereply.autoresponder.email.GmailThreadMatcher
import com.pulsereply.autoresponder.email.GmailTransport
import com.pulsereply.autoresponder.engine.EchoGuard
import com.pulsereply.autoresponder.engine.EvaluationOutcome
import com.pulsereply.autoresponder.engine.NotificationParser
import com.pulsereply.autoresponder.engine.ParsedMessage
import com.pulsereply.autoresponder.engine.ReplyCapability
import com.pulsereply.autoresponder.engine.RuleEngine
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.model.ReplyLogEntry
import com.pulsereply.autoresponder.model.ReplyStatus
import com.pulsereply.autoresponder.model.SupportedApp
import com.pulsereply.autoresponder.ui.MainActivity
import com.pulsereply.autoresponder.voice.TtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AutoReplyListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        AppRepository.init(applicationContext)
        serviceScope.launch(Dispatchers.Main) {
            AppRepository.settingsFlow.collect { settings ->
                if (isConnected) syncForegroundKeepAlive(settings)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        _connectedFlow.value = true
        serviceScope.launch(Dispatchers.Main) {
            syncForegroundKeepAlive(AppRepository.snapshot.settings)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        _connectedFlow.value = false
        stopKeepAlive()
        if (isNotificationAccessGranted(applicationContext)) {
            runCatching {
                requestRebind(ComponentName(applicationContext, AutoReplyListenerService::class.java))
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isConnected = false
        _connectedFlow.value = false
        stopKeepAlive()
        serviceScope.cancel()
    }

    private fun syncForegroundKeepAlive(settings: AppSettings) {
        val wantForeground = settings.masterEnabled && settings.keepAliveForeground
        if (wantForeground && !inForeground) {
            runCatching {
                ensureKeepAliveChannel()
                val launchIntent = Intent(this, MainActivity::class.java)
                val pi = PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(this, CHANNEL_KEEPALIVE)
                    .setSmallIcon(R.drawable.ic_bolt)
                    .setContentTitle("PulseReply Active")
                    .setContentText("Monitoring ${settings.enabledPackages.size} apps for auto-reply")
                    .setPriority(NotificationCompat.PRIORITY_MIN)
                    .setOngoing(true)
                    .setSilent(true)
                    .setContentIntent(pi)
                    .build()

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        NOTIF_KEEPALIVE_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    startForeground(NOTIF_KEEPALIVE_ID, notif)
                }
                inForeground = true
            }
        } else if (!wantForeground && inForeground) {
            stopKeepAlive()
        }
    }

    private fun stopKeepAlive() {
        if (!inForeground) return
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        inForeground = false
    }

    private fun ensureKeepAliveChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_KEEPALIVE) != null) return
        val ch = NotificationChannel(
            CHANNEL_KEEPALIVE,
            "Auto-Responder Keep-Alive",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Keeps PulseReply connected reliably in the background"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val startElapsed = SystemClock.elapsedRealtime()
        val snap = AppRepository.snapshot
        val settings = snap.settings

        if (sbn.packageName == packageName) return
        if (!settings.enabledPackages.contains(sbn.packageName)) return
        if (!settings.masterEnabled) return

        val parsed = NotificationParser.parse(sbn, settings.ownDisplayNames) ?: return
        val nowMs = System.currentTimeMillis()

        if (EchoGuard.isSelfEcho(parsed.packageName, parsed.chatKey, parsed.text, nowMs)) {
            return
        }

        if (settings.bluetoothDrivingMode && !isBluetoothAudioConnected()) {
            if (settings.logSkippedEvents) {
                logOutcome(
                    parsed = parsed,
                    ruleName = null,
                    replyText = null,
                    status = ReplyStatus.SKIPPED_FILTER,
                    startElapsed = startElapsed,
                    note = "Bluetooth Driving Mode ON (no BT audio)"
                )
            }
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
            is EvaluationOutcome.FilteredOut -> {
                if (settings.logSkippedEvents) {
                    logOutcome(parsed, null, null, ReplyStatus.SKIPPED_FILTER, startElapsed, outcome.reason)
                }
                return
            }
            EvaluationOutcome.NoMatch -> {
                if (settings.logSkippedEvents) {
                    logOutcome(parsed, null, null, ReplyStatus.NO_MATCH, startElapsed, "No rule matched or cooldown active")
                }
                return
            }
            is EvaluationOutcome.Matched -> Unit
        }

        val cap = parsed.replyCapability
        if (cap != null) {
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
                logOutcome(
                    parsed = parsed,
                    ruleName = outcome.rule.name,
                    replyText = outcome.replyText,
                    status = if (sentOk) ReplyStatus.SENT else ReplyStatus.FAILED,
                    startElapsed = startElapsed,
                    note = if (cap is ReplyCapability.Compat) "Via WearableExtender" else null
                )
            }
            return
        }

        if (parsed.packageName == SupportedApp.GMAIL.packageName && settings.gmailSmtpEnabled) {
            val creds = SecureVault.getGmailCredentials(applicationContext)
            if (creds != null) {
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
                    handleGmailSmtpReply(
                        creds = creds,
                        parsed = parsed,
                        ruleName = outcome.rule.name,
                        replyText = outcome.replyText,
                        skipAutomated = settings.gmailSkipAutomated,
                        startElapsed = startElapsed
                    )
                }
                return
            }
        }

        val actionsFound = parsed.availableActionTitles.joinToString(", ").ifEmpty { "none" }
        logOutcome(
            parsed = parsed,
            ruleName = outcome.rule.name,
            replyText = outcome.replyText,
            status = ReplyStatus.NO_REMOTE_INPUT,
            startElapsed = startElapsed,
            note = "Actions: $actionsFound"
        )
    }

    private suspend fun handleGmailSmtpReply(
        creds: com.pulsereply.autoresponder.data.GmailCredentials,
        parsed: ParsedMessage,
        ruleName: String,
        replyText: String,
        skipAutomated: Boolean,
        startElapsed: Long
    ) {
        val headersResult = GmailTransport.fetchRecentHeaders(creds.email, creds.appPassword)
        if (headersResult.isFailure) {
            logOutcome(
                parsed = parsed,
                ruleName = ruleName,
                replyText = replyText,
                status = ReplyStatus.FAILED,
                startElapsed = startElapsed,
                note = "IMAP error: ${headersResult.exceptionOrNull()?.message}"
            )
            return
        }

        val match = GmailThreadMatcher.findAccurateMatch(
            myEmail = creds.email,
            notifTitle = parsed.sender,
            notifText = parsed.text,
            notifSubText = parsed.subText,
            postTimeMs = parsed.timestampMs,
            candidates = headersResult.getOrThrow(),
            skipAutomated = skipAutomated
        )

        when (match) {
            is GmailMatchResult.Skipped -> {
                logOutcome(
                    parsed = parsed,
                    ruleName = ruleName,
                    replyText = replyText,
                    status = ReplyStatus.SKIPPED_AMBIGUOUS,
                    startElapsed = startElapsed,
                    note = match.reason
                )
            }

            is GmailMatchResult.Matched -> {
                val candidate = match.candidate
                val sendRes = GmailTransport.sendThreadedReply(
                    fromEmail = creds.email,
                    appPassword = creds.appPassword,
                    toEmail = candidate.fromEmail,
                    subject = candidate.subject,
                    body = replyText,
                    inReplyTo = candidate.messageId,
                    references = candidate.references
                )
                if (sendRes.isSuccess) {
                    GmailThreadMatcher.markReplied(candidate.messageId)
                    logOutcome(
                        parsed = parsed,
                        ruleName = ruleName,
                        replyText = replyText,
                        status = ReplyStatus.SENT,
                        startElapsed = startElapsed,
                        note = "SMTP -> ${candidate.fromEmail}"
                    )
                } else {
                    logOutcome(
                        parsed = parsed,
                        ruleName = ruleName,
                        replyText = replyText,
                        status = ReplyStatus.FAILED,
                        startElapsed = startElapsed,
                        note = "SMTP error: ${sendRes.exceptionOrNull()?.message}"
                    )
                }
            }
        }
    }

    private fun logOutcome(
        parsed: ParsedMessage,
        ruleName: String?,
        replyText: String?,
        status: ReplyStatus,
        startElapsed: Long,
        note: String?
    ) {
        val latency = SystemClock.elapsedRealtime() - startElapsed
        AppRepository.addLog(
            ReplyLogEntry(
                packageName = parsed.packageName,
                appLabel = SupportedApp.labelFor(parsed.packageName),
                sender = parsed.sender,
                chatName = parsed.chatName,
                isGroup = parsed.isGroup,
                incomingText = parsed.text,
                matchedRuleName = ruleName,
                replyText = replyText,
                status = status,
                latencyMs = latency,
                diagnosticNote = note
            )
        )
    }

    private fun dispatchRemoteInput(capability: ReplyCapability, replyText: String): Boolean {
        return try {
            val intent = Intent()
            val bundle = Bundle()
            when (capability) {
                is ReplyCapability.Framework -> {
                    for (ri in capability.remoteInputs) {
                        bundle.putCharSequence(ri.resultKey, replyText)
                    }
                    RemoteInput.addResultsToIntent(capability.remoteInputs, intent, bundle)
                    capability.action.actionIntent.send(applicationContext, 0, intent)
                }
                is ReplyCapability.Compat -> {
                    for (ri in capability.remoteInputs) {
                        bundle.putCharSequence(ri.resultKey, replyText)
                    }
                    androidx.core.app.RemoteInput.addResultsToIntent(capability.remoteInputs, intent, bundle)
                    capability.action.actionIntent?.send(applicationContext, 0, intent) ?: return false
                }
            }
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
        private const val CHANNEL_KEEPALIVE = "pulsereply_keepalive"
        private const val NOTIF_KEEPALIVE_ID = 4101

        @Volatile
        var isConnected: Boolean = false
            private set

        private val _connectedFlow = MutableStateFlow(false)
        val connectedFlow: StateFlow<Boolean> = _connectedFlow.asStateFlow()

        fun isNotificationAccessGranted(context: Context): Boolean {
            val enabledListeners = android.provider.Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val target = ComponentName(context, AutoReplyListenerService::class.java).flattenToString()
            return enabledListeners.split(":").any { it.equals(target, ignoreCase = true) }
        }

        fun ensureReboundIfGranted(context: Context) {
            if (isNotificationAccessGranted(context) && !isConnected) {
                runCatching {
                    requestRebind(ComponentName(context, AutoReplyListenerService::class.java))
                }
            }
        }
    }
}
