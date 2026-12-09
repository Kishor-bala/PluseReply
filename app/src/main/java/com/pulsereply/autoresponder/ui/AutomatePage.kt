package com.pulsereply.autoresponder.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.data.SecureVault
import com.pulsereply.autoresponder.email.GmailTransport
import com.pulsereply.autoresponder.engine.AppLauncher
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.model.LaunchableApp
import com.pulsereply.autoresponder.model.SupportedApp
import com.pulsereply.autoresponder.model.VoiceActionType
import com.pulsereply.autoresponder.model.VoiceShortcut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AutomatePage(
    context: Context,
    private val uiScope: CoroutineScope,
    private val onStartVoiceCommand: () -> Unit,
    private val onRequestBluetooth: () -> Unit
) : ScrollView(context) {

    private val rootCol = UiKit.column(context, padH = 16, padV = 12)
    private val voiceStatusTv: TextView
    private val shortcutsCol = UiKit.column(context)
    private val btSwitch: MaterialSwitch
    private val ttsSwitch: MaterialSwitch
    private val quietSwitch: MaterialSwitch
    private val keepAliveSwitch: MaterialSwitch
    private val logSkipsSwitch: MaterialSwitch
    private val gmailSmtpSwitch: MaterialSwitch
    private val gmailBotSwitch: MaterialSwitch
    private val gmailStatusPill: TextView
    private val cooldownTv: TextView

    init {
        isVerticalScrollBarEnabled = false
        addView(rootCol)

        // Voice STT Command Card
        val voiceCard = UiKit.card(context, UiKit.SURFACE_CARD, radiusDp = 22)
        val vCol = UiKit.column(context, padH = 18, padV = 18)
        vCol.addView(UiKit.heading(context, "Voice STT & App Launcher", 18f))
        vCol.addView(UiKit.spacer(context, heightDp = 4))
        voiceStatusTv = UiKit.body(
            context,
            "Say \"Open WhatsApp\", \"Open Instagram\", \"Turn on auto reply\", or any custom voice shortcut.",
            UiKit.TEXT_SECONDARY,
            13f
        )
        vCol.addView(voiceStatusTv)
        vCol.addView(UiKit.spacer(context, heightDp = 14))

        val speakBtn = UiKit.tonalButton(context, "Tap to Speak Command").apply {
            setOnClickListener {
                UiKit.springPop(this)
                onStartVoiceCommand()
            }
        }
        vCol.addView(speakBtn)

        // Quick 1-Tap App Launch Strip
        vCol.addView(UiKit.spacer(context, heightDp = 12))
        val quickRow = UiKit.row(context)
        listOf(
            SupportedApp.WHATSAPP to "WhatsApp",
            SupportedApp.INSTAGRAM to "Instagram",
            SupportedApp.GMAIL to "Gmail"
        ).forEachIndexed { idx, (app, label) ->
            val btn = UiKit.outlineButton(context, label).apply {
                layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 42), 1f).apply {
                    if (idx > 0) marginStart = UiKit.dp(context, 8)
                }
                setOnClickListener { AppLauncher.launchPackage(context, app.packageName) }
            }
            quickRow.addView(btn)
        }
        vCol.addView(quickRow)
        voiceCard.addView(vCol)
        rootCol.addView(voiceCard)

        // Custom Voice Phrase -> App Launcher Shortcuts
        val scHeader = UiKit.row(context)
        scHeader.addView(UiKit.sectionLabel(context, "Custom Voice Shortcuts"))
        scHeader.addView(UiKit.flexSpacer(context))
        val addScBtn = UiKit.pillBadge(context, "+ Add Phrase", UiKit.ACCENT_ACTIVE_DIM, UiKit.ACCENT_ACTIVE).apply {
            setOnClickListener { openAddShortcutDialog() }
        }
        scHeader.addView(addScBtn)
        rootCol.addView(scHeader)

        val scCard = UiKit.card(context)
        shortcutsCol.setPadding(UiKit.dp(context, 16), UiKit.dp(context, 10), UiKit.dp(context, 16), UiKit.dp(context, 10))
        scCard.addView(shortcutsCol)
        rootCol.addView(scCard)

        // Smart Context & Guardrails
        rootCol.addView(UiKit.sectionLabel(context, "Smart Triggers & Guardrails"))
        val advCard = UiKit.card(context)
        val advCol = UiKit.column(context, padH = 16, padV = 12)

        btSwitch = addToggleRow(advCol, "Bluetooth Driving Mode", "Auto-reply only when connected to car/headset Bluetooth") { checked ->
            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                onRequestBluetooth()
            }
            AppRepository.updateSettings { it.copy(bluetoothDrivingMode = checked) }
        }
        ttsSwitch = addToggleRow(advCol, "Voice Readout (TTS)", "Speak incoming notifications aloud via Android TTS") { checked ->
            AppRepository.updateSettings { it.copy(ttsReadIncoming = checked) }
        }
        quietSwitch = addToggleRow(advCol, "Quiet Hours (23:00 – 07:00)", "Automatically pause replies overnight") { checked ->
            AppRepository.updateSettings { it.copy(quietHoursEnabled = checked) }
        }
        keepAliveSwitch = addToggleRow(advCol, "Keep-Alive Foreground Service", "Silent notification prevents Vivo/Android from killing the listener") { checked ->
            AppRepository.updateSettings { it.copy(keepAliveForeground = checked) }
        }
        logSkipsSwitch = addToggleRow(advCol, "Diagnostic Skip Logging", "Record in Logs when a rule misses, cools down, or gets filtered") { checked ->
            AppRepository.updateSettings { it.copy(logSkippedEvents = checked) }
        }

        val cdRow = UiKit.row(context).apply { setPadding(0, UiKit.dp(context, 10), 0, UiKit.dp(context, 4)) }
        cooldownTv = UiKit.body(context, "Global chat cooldown: 15s", UiKit.TEXT_PRIMARY, 14f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cdBtn = UiKit.pillBadge(context, "Cycle", UiKit.SURFACE_ELEVATED, UiKit.ACCENT_INFO).apply {
            setOnClickListener {
                val options = listOf(0, 15, 30, 60, 300)
                val curr = AppRepository.snapshot.settings.globalCooldownSeconds
                val next = options[(options.indexOf(curr) + 1) % options.size]
                AppRepository.updateSettings { it.copy(globalCooldownSeconds = next) }
            }
        }
        cdRow.addView(cooldownTv)
        cdRow.addView(cdBtn)
        advCol.addView(cdRow)

        advCard.addView(advCol)
        rootCol.addView(advCard)

        // Gmail SMTP Auto-Reply Card (Encrypted On-Device Vault)
        val gmHeader = UiKit.row(context)
        gmHeader.addView(UiKit.sectionLabel(context, "Gmail SMTP Auto-Reply"))
        gmHeader.addView(UiKit.flexSpacer(context))
        gmailStatusPill = UiKit.pillBadge(context, "Not Set", UiKit.ACCENT_WARN_DIM, UiKit.ACCENT_WARN)
        gmHeader.addView(gmailStatusPill)
        rootCol.addView(gmHeader)

        val gmCard = UiKit.card(context)
        val gmCol = UiKit.column(context, padH = 16, padV = 12)
        gmCol.addView(
            UiKit.body(
                context,
                "Matches incoming Gmail notifications against IMAP PEEK headers (sender + subject) and sends threaded SMTP replies.",
                UiKit.TEXT_SECONDARY,
                12.5f
            )
        )
        gmCol.addView(UiKit.spacer(context, heightDp = 6))
        gmailSmtpSwitch = addToggleRow(gmCol, "Enable Gmail SMTP Reply", "Used automatically when Gmail has no inline notification reply") { checked ->
            AppRepository.updateSettings { it.copy(gmailSmtpEnabled = checked) }
        }
        gmailBotSwitch = addToggleRow(gmCol, "Skip No-Reply & Bots", "Ignores noreply@, notifications@, and newsletters") { checked ->
            AppRepository.updateSettings { it.copy(gmailSkipAutomated = checked) }
        }
        gmCol.addView(UiKit.spacer(context, heightDp = 6))
        val gmBtn = UiKit.tonalButton(context, "Configure & Test Gmail SMTP").apply {
            setOnClickListener { openGmailConfigDialog() }
        }
        gmCol.addView(gmBtn)
        gmCard.addView(gmCol)
        rootCol.addView(gmCard)
        rootCol.addView(UiKit.spacer(context, heightDp = 80))
    }

    private fun addToggleRow(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        onToggle: (Boolean) -> Unit
    ): MaterialSwitch {
        val row = UiKit.row(context).apply { setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 8)) }
        val textCol = UiKit.column(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(context, 10)
            }
        }
        textCol.addView(UiKit.body(context, title, UiKit.TEXT_PRIMARY, 14f))
        textCol.addView(UiKit.body(context, subtitle, UiKit.TEXT_MUTED, 12f))
        val sw = UiKit.switchControl(context)
        sw.setOnCheckedChangeListener { _, checked -> onToggle(checked) }
        row.addView(textCol)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    fun updateVoiceStatus(message: String) {
        voiceStatusTv.text = message
    }

    fun render(settings: AppSettings, shortcuts: List<VoiceShortcut>) {
        if (btSwitch.isChecked != settings.bluetoothDrivingMode) btSwitch.isChecked = settings.bluetoothDrivingMode
        if (ttsSwitch.isChecked != settings.ttsReadIncoming) ttsSwitch.isChecked = settings.ttsReadIncoming
        if (quietSwitch.isChecked != settings.quietHoursEnabled) quietSwitch.isChecked = settings.quietHoursEnabled
        if (keepAliveSwitch.isChecked != settings.keepAliveForeground) keepAliveSwitch.isChecked = settings.keepAliveForeground
        if (logSkipsSwitch.isChecked != settings.logSkippedEvents) logSkipsSwitch.isChecked = settings.logSkippedEvents
        if (gmailSmtpSwitch.isChecked != settings.gmailSmtpEnabled) gmailSmtpSwitch.isChecked = settings.gmailSmtpEnabled
        if (gmailBotSwitch.isChecked != settings.gmailSkipAutomated) gmailBotSwitch.isChecked = settings.gmailSkipAutomated
        cooldownTv.text = "Global chat cooldown: ${settings.globalCooldownSeconds}s"

        val creds = SecureVault.getGmailCredentials(context)
        if (creds != null) {
            gmailStatusPill.text = creds.email
            gmailStatusPill.setTextColor(UiKit.ACCENT_ACTIVE)
            gmailStatusPill.background = UiKit.roundedSurface(UiKit.ACCENT_ACTIVE_DIM, 99, context)
        } else {
            gmailStatusPill.text = "Not Set"
            gmailStatusPill.setTextColor(UiKit.ACCENT_WARN)
            gmailStatusPill.background = UiKit.roundedSurface(UiKit.ACCENT_WARN_DIM, 99, context)
        }

        shortcutsCol.removeAllViews()
        if (shortcuts.isEmpty()) {
            shortcutsCol.addView(UiKit.body(context, "No custom shortcuts yet.", UiKit.TEXT_MUTED))
            return
        }
        shortcuts.forEach { sc ->
            val row = UiKit.row(context).apply { setPadding(0, UiKit.dp(context, 8), 0, UiKit.dp(context, 8)) }
            val textCol = UiKit.column(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(UiKit.body(context, "\"${sc.phrase}\"", UiKit.TEXT_PRIMARY, 14f))
            textCol.addView(UiKit.body(context, "${sc.actionType.label} -> ${sc.targetLabel.ifEmpty { sc.targetPackage }}", UiKit.TEXT_MUTED, 12f))
            val del = UiKit.pillBadge(context, "Remove", UiKit.SURFACE_ELEVATED, UiKit.ACCENT_ERR).apply {
                setOnClickListener { AppRepository.deleteShortcut(sc.id) }
            }
            row.addView(textCol)
            row.addView(del)
            shortcutsCol.addView(row)
        }
    }

    private fun openAddShortcutDialog() {
        uiScope.launch(Dispatchers.Main) {
            val apps: List<LaunchableApp> = AppLauncher.loadLaunchableApps(context)
            val box = UiKit.column(context, padH = 20, padV = 12)
            val phraseEt = EditText(context).apply {
                hint = "Voice phrase (e.g., open messages)"
            }
            val spinner = Spinner(context).apply {
                adapter = ArrayAdapter(
                    context,
                    android.R.layout.simple_spinner_dropdown_item,
                    apps.map { it.label }
                )
            }
            box.addView(phraseEt)
            box.addView(UiKit.spacer(context, heightDp = 10))
            box.addView(spinner)

            AlertDialog.Builder(context)
                .setTitle("New Voice App Shortcut")
                .setView(box)
                .setPositiveButton("Save") { _, _ ->
                    val phrase = phraseEt.text?.toString()?.trim().orEmpty()
                    val selected = apps.getOrNull(spinner.selectedItemPosition)
                    if (phrase.isNotEmpty() && selected != null) {
                        AppRepository.upsertShortcut(
                            VoiceShortcut(
                                phrase = phrase,
                                actionType = VoiceActionType.OPEN_APP,
                                targetPackage = selected.packageName,
                                targetLabel = selected.label
                            )
                        )
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun openGmailConfigDialog() {
        val existing = SecureVault.getGmailCredentials(context)
        val box = UiKit.column(context, padH = 20, padV = 14)

        val emailEt = EditText(context).apply {
            hint = "Gmail address (e.g. you@gmail.com)"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(existing?.email.orEmpty())
        }
        val passEt = EditText(context).apply {
            hint = "16-char Google App Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(existing?.appPassword.orEmpty())
        }
        val testStatus = UiKit.body(
            context,
            "Stored locally with AndroidKeyStore AES-GCM encryption.",
            UiKit.TEXT_MUTED,
            12f
        )
        val testBtn = UiKit.outlineButton(context, "Test IMAP + SMTP Connection")

        box.addView(emailEt)
        box.addView(UiKit.spacer(context, heightDp = 8))
        box.addView(passEt)
        box.addView(UiKit.spacer(context, heightDp = 10))
        box.addView(testBtn)
        box.addView(UiKit.spacer(context, heightDp = 8))
        box.addView(testStatus)

        testBtn.setOnClickListener {
            val email = emailEt.text?.toString().orEmpty()
            val pass = passEt.text?.toString().orEmpty()
            testBtn.isEnabled = false
            testStatus.setTextColor(UiKit.ACCENT_INFO)
            testStatus.text = "Testing IMAP & SMTP..."
            uiScope.launch(Dispatchers.Main) {
                val res = GmailTransport.testConnection(email, pass)
                testBtn.isEnabled = true
                if (res.isSuccess) {
                    testStatus.setTextColor(UiKit.ACCENT_ACTIVE)
                    testStatus.text = res.getOrNull() ?: "Verified!"
                } else {
                    testStatus.setTextColor(UiKit.ACCENT_ERR)
                    testStatus.text = res.exceptionOrNull()?.message ?: "Connection failed"
                }
            }
        }

        AlertDialog.Builder(context)
            .setTitle("Gmail SMTP Credentials")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                SecureVault.saveGmailCredentials(
                    context,
                    emailEt.text?.toString().orEmpty(),
                    passEt.text?.toString().orEmpty()
                )
                render(AppRepository.snapshot.settings, AppRepository.shortcutsFlow.value)
            }
            .setNeutralButton("Clear") { _, _ ->
                SecureVault.clearGmailCredentials(context)
                render(AppRepository.snapshot.settings, AppRepository.shortcutsFlow.value)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
