package com.pulsereply.autoresponder.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.pulsereply.autoresponder.automation.ActionTarget
import com.pulsereply.autoresponder.automation.AutomationActionType
import com.pulsereply.autoresponder.automation.AutomationCommand
import com.pulsereply.autoresponder.automation.ExecutionLogEntry
import com.pulsereply.autoresponder.automation.NaturalLanguagePlanner
import com.pulsereply.autoresponder.automation.SafeWorkflowExecutor
import com.pulsereply.autoresponder.automation.SavedFormProfile
import com.pulsereply.autoresponder.automation.ScreenHierarchySnapshot
import com.pulsereply.autoresponder.automation.ScreenStateMonitor
import com.pulsereply.autoresponder.automation.SettingsAutomation
import com.pulsereply.autoresponder.automation.SwipeDirection
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.data.SecureVault
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.service.PulseAccessibilityService
import com.pulsereply.autoresponder.voice.WakeWordSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

class AutomationLabPage(
    context: Context,
    private val uiScope: CoroutineScope,
    private val onSpeakAiCommand: () -> Unit,
    private val onRequestMic: () -> Unit
) : ScrollView(context) {

    private val rootCol = UiKit.column(context, padH = 16, padV = 12)
    private val accessPill: TextView
    private val lockStatusTv: TextView
    private val wakeStatusTv: TextView
    private val wakeSwitch: MaterialSwitch
    private val commandEt: EditText
    private val lastResultTv: TextView
    private val execLogsCol = UiKit.column(context)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    init {
        isVerticalScrollBarEnabled = false
        addView(rootCol)

        // 1. Accessibility & Emergency Stop Card
        val statusCard = UiKit.card(context, UiKit.SURFACE_CARD, radiusDp = 22)
        val sCol = UiKit.column(context, padH = 16, padV = 16)
        val topRow = UiKit.row(context)
        topRow.addView(UiKit.heading(context, "AI UI & Input Engine", 18f))
        topRow.addView(UiKit.flexSpacer(context))
        accessPill = UiKit.pillBadge(context, "Disabled", UiKit.ACCENT_WARN_DIM, UiKit.ACCENT_WARN)
        topRow.addView(accessPill)
        sCol.addView(topRow)

        lockStatusTv = UiKit.body(context, "Checking screen & lock state...", UiKit.TEXT_SECONDARY, 12.5f).apply {
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 12))
        }
        sCol.addView(lockStatusTv)

        val ctrlRow = UiKit.row(context)
        val enableAccBtn = UiKit.outlineButton(context, "Accessibility Settings").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 46), 1f)
            setOnClickListener {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val stopBtn = UiKit.tonalButton(context, "STOP AUTOMATION", UiKit.ACCENT_ERR, UiKit.TEXT_PRIMARY).apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 46), 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
            setOnClickListener {
                UiKit.springPop(this)
                SafeWorkflowExecutor.emergencyStop()
                WakeWordSession.stop()
                lastResultTv.setTextColor(UiKit.ACCENT_ERR)
                lastResultTv.text = "Emergency Stop triggered."
            }
        }
        ctrlRow.addView(enableAccBtn)
        ctrlRow.addView(stopBtn)
        sCol.addView(ctrlRow)
        statusCard.addView(sCol)
        rootCol.addView(statusCard)

        // 2. Wake-Phrase Voice Monitor Card
        val wakeCard = UiKit.card(context)
        val wCol = UiKit.column(context, padH = 16, padV = 12)
        val wRow = UiKit.row(context)
        val wTextCol = UiKit.column(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        wTextCol.addView(UiKit.body(context, "Wake-Phrase Mode (\"hey pulse\")", UiKit.TEXT_PRIMARY, 14f))
        wakeStatusTv = UiKit.body(context, "Wake monitor idle", UiKit.TEXT_MUTED, 12f)
        wTextCol.addView(wakeStatusTv)
        wakeSwitch = UiKit.switchControl(context)
        wakeSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    wakeSwitch.isChecked = false
                    onRequestMic()
                    return@setOnCheckedChangeListener
                }
                WakeWordSession.start(context)
            } else {
                WakeWordSession.stop()
            }
        }
        wRow.addView(wTextCol)
        wRow.addView(wakeSwitch)
        wCol.addView(wRow)
        wakeCard.addView(wCol)
        rootCol.addView(wakeCard)

        // 3. Natural Language AI Command Runner
        rootCol.addView(UiKit.sectionLabel(context, "AI Natural Language Command"))
        val aiCard = UiKit.card(context, UiKit.SURFACE_ELEVATED, radiusDp = 20)
        val aiCol = UiKit.column(context, padH = 16, padV = 14)

        commandEt = EditText(context).apply {
            hint = "e.g. Open Chrome, Scroll down, Click Continue, Turn on hotspot..."
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
        }
        aiCol.addView(commandEt)

        val presetScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 10))
        }
        val presetRow = UiKit.row(context)
        listOf(
            "Open Chrome",
            "Search for Python tutorials",
            "Open Gmail and compose an email",
            "Fill this form with my saved information",
            "Open Wi-Fi settings",
            "Turn on hotspot",
            "Scroll down",
            "Click the Continue button"
        ).forEach { sample ->
            val pill = UiKit.pillBadge(context, sample, UiKit.SURFACE_CARD, UiKit.ACCENT_INFO).apply {
                setOnClickListener { commandEt.setText(sample) }
            }
            presetRow.addView(pill)
            presetRow.addView(UiKit.spacer(context, widthDp = 6))
        }
        presetScroll.addView(presetRow)
        aiCol.addView(presetScroll)

        val aiBtnRow = UiKit.row(context)
        val runAiBtn = UiKit.tonalButton(context, "Run AI Plan").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 46), 1f)
            setOnClickListener {
                UiKit.springPop(this)
                runInstruction(commandEt.text?.toString().orEmpty())
            }
        }
        val voiceAiBtn = UiKit.outlineButton(context, "Speak").apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(context, 46)).apply {
                marginStart = UiKit.dp(context, 8)
            }
            setOnClickListener { onSpeakAiCommand() }
        }
        aiBtnRow.addView(runAiBtn)
        aiBtnRow.addView(voiceAiBtn)
        aiCol.addView(aiBtnRow)

        val cfgRow = UiKit.row(context).apply { setPadding(0, UiKit.dp(context, 10), 0, 0) }
        val profileBtn = UiKit.outlineButton(context, "Saved Form Info").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f)
            setOnClickListener { openSavedProfileDialog() }
        }
        val geminiBtn = UiKit.outlineButton(context, "Gemini AI Key").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 40), 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
            setOnClickListener { openGeminiKeyDialog() }
        }
        cfgRow.addView(profileBtn)
        cfgRow.addView(geminiBtn)
        aiCol.addView(cfgRow)

        lastResultTv = UiKit.body(context, "Ready. Actions run one step at a time with verification.", UiKit.TEXT_SECONDARY, 12.5f).apply {
            setPadding(0, UiKit.dp(context, 10), 0, 0)
        }
        aiCol.addView(lastResultTv)
        aiCard.addView(aiCol)
        rootCol.addView(aiCard)

        // 4. Testing & Debugging Controls (All 10 Requested Actions)
        rootCol.addView(UiKit.sectionLabel(context, "Accessibility Testing Controls"))
        val testCard = UiKit.card(context)
        val tCol = UiKit.column(context, padH = 16, padV = 14)

        val argRow = UiKit.row(context)
        val targetEt = EditText(context).apply {
            hint = "Element text/hint or App name"
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val inputEt = EditText(context).apply {
            hint = "Text to type"
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
        }
        argRow.addView(targetEt)
        argRow.addView(inputEt)
        tCol.addView(argRow)

        val coordRow = UiKit.row(context).apply { setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 8)) }
        val xEt = EditText(context).apply {
            hint = "X (px)"
            setText("540")
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val yEt = EditText(context).apply {
            hint = "Y (px)"
            setText("1200")
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
        }
        val swipeSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                SwipeDirection.entries.map { "Swipe ${it.name}" }
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginStart = UiKit.dp(context, 8)
            }
        }
        coordRow.addView(xEt)
        coordRow.addView(yEt)
        coordRow.addView(swipeSpinner)
        tCol.addView(coordRow)

        // Button rows covering all 10 requested test buttons
        addButtonPair(
            tCol,
            "1. Inspect Screen" to {
                runSingle(AutomationCommand(AutomationActionType.INSPECT_SCREEN))
            },
            "2. Tap Coordinates" to {
                val x = xEt.text?.toString()?.toFloatOrNull() ?: 540f
                val y = yEt.text?.toString()?.toFloatOrNull() ?: 1200f
                runSingle(AutomationCommand(AutomationActionType.TAP, target = ActionTarget(x = x, y = y)))
            }
        )
        addButtonPair(
            tCol,
            "3. Click Element" to {
                val label = targetEt.text?.toString()?.trim().orEmpty()
                runSingle(AutomationCommand(AutomationActionType.CLICK, target = ActionTarget(text = label, index = if (label.isEmpty()) 0 else null)))
            },
            "4. Enter Text" to {
                val label = targetEt.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val value = inputEt.text?.toString().orEmpty()
                runSingle(
                    AutomationCommand(
                        AutomationActionType.TYPE_TEXT,
                        target = ActionTarget(text = label, hint = label, type = "text_field", index = if (label == null) 0 else null),
                        text = value
                    )
                )
            }
        )
        addButtonPair(
            tCol,
            "5. Clear Text" to {
                val label = targetEt.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                runSingle(
                    AutomationCommand(
                        AutomationActionType.CLEAR_TEXT,
                        target = ActionTarget(text = label, hint = label, type = "text_field", index = if (label == null) 0 else null)
                    )
                )
            },
            "6. Swipe" to {
                val dir = SwipeDirection.entries[swipeSpinner.selectedItemPosition]
                runSingle(AutomationCommand(AutomationActionType.SWIPE, direction = dir.name))
            }
        )
        addButtonPair(
            tCol,
            "7. Scroll Forward" to {
                runSingle(AutomationCommand(AutomationActionType.SCROLL, direction = "DOWN"))
            },
            "8. Launch App" to {
                val app = targetEt.text?.toString()?.trim().orEmpty().ifEmpty { "Chrome" }
                runSingle(AutomationCommand(AutomationActionType.LAUNCH_APP, target = ActionTarget(text = app)))
            }
        )
        addButtonPair(
            tCol,
            "9. View Hierarchy JSON" to { showHierarchyDialog() },
            "10. Stop Automation" to {
                SafeWorkflowExecutor.emergencyStop()
                lastResultTv.setTextColor(UiKit.ACCENT_ERR)
                lastResultTv.text = "Automation stopped."
            }
        )

        testCard.addView(tCol)
        rootCol.addView(testCard)

        // 5. Settings Automation Strip (Android 16 Transparent Panels & Toggles)
        rootCol.addView(UiKit.sectionLabel(context, "Settings & Hardware Panels"))
        val setCard = UiKit.card(context)
        val setCol = UiKit.column(context, padH = 16, padV = 12)
        addButtonPair(
            setCol,
            "Wi-Fi Panel" to { showOutcome(SettingsAutomation.openWifiSettings(context)) },
            "Attempt Wi-Fi On" to {
                uiScope.launch(Dispatchers.Main) { showOutcome(SettingsAutomation.attemptWifiToggle(context, true)) }
            }
        )
        addButtonPair(
            setCol,
            "Hotspot Settings" to { showOutcome(SettingsAutomation.openHotspotSettings(context)) },
            "Attempt Hotspot On" to {
                uiScope.launch(Dispatchers.Main) { showOutcome(SettingsAutomation.attemptHotspotToggle(context, true)) }
            }
        )
        addButtonPair(
            setCol,
            "Bluetooth Settings" to { showOutcome(SettingsAutomation.openBluetoothSettings(context)) },
            "Mobile Network" to { showOutcome(SettingsAutomation.openMobileNetworkSettings(context)) }
        )
        val brightBtn = UiKit.outlineButton(context, "Set Brightness 50% (Requires Modify Settings)").apply {
            setOnClickListener { showOutcome(SettingsAutomation.adjustBrightness(context, 50)) }
        }
        setCol.addView(brightBtn)
        setCard.addView(setCol)
        rootCol.addView(setCard)

        // 6. Execution Log
        val logHeader = UiKit.row(context)
        logHeader.addView(UiKit.sectionLabel(context, "Automation Execution Log"))
        logHeader.addView(UiKit.flexSpacer(context))
        val clearBtn = UiKit.pillBadge(context, "Clear", UiKit.SURFACE_ELEVATED, UiKit.TEXT_SECONDARY).apply {
            setOnClickListener { SafeWorkflowExecutor.clearLogs() }
        }
        logHeader.addView(clearBtn)
        rootCol.addView(logHeader)

        val logCard = UiKit.card(context)
        execLogsCol.setPadding(UiKit.dp(context, 14), UiKit.dp(context, 10), UiKit.dp(context, 14), UiKit.dp(context, 10))
        logCard.addView(execLogsCol)
        rootCol.addView(logCard)
        rootCol.addView(UiKit.spacer(context, heightDp = 80))
    }

    private fun addButtonPair(
        parent: LinearLayout,
        left: Pair<String, () -> Unit>,
        right: Pair<String, () -> Unit>
    ) {
        val row = UiKit.row(context).apply { setPadding(0, 0, 0, UiKit.dp(context, 8)) }
        val b1 = UiKit.outlineButton(context, left.first).apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 44), 1f)
            setOnClickListener { left.second() }
        }
        val b2 = UiKit.outlineButton(context, right.first).apply {
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 44), 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
            setOnClickListener { right.second() }
        }
        row.addView(b1)
        row.addView(b2)
        parent.addView(row)
    }

    private fun runSingle(cmd: AutomationCommand) {
        uiScope.launch(Dispatchers.Main) {
            val outcome = SafeWorkflowExecutor.executePlan(context, listOf(cmd)) { askUserConfirmation(it) }
            showOutcome(outcome)
        }
    }

    private fun runInstruction(instruction: String) {
        if (instruction.isBlank()) return
        uiScope.launch(Dispatchers.Main) {
            lastResultTv.setTextColor(UiKit.ACCENT_INFO)
            lastResultTv.text = "Planning & validating steps..."
            val snap = PulseAccessibilityService.instance?.refreshSnapshot()
            val plan = NaturalLanguagePlanner.buildPlan(context, instruction, snap)
            if (plan.isEmpty()) {
                lastResultTv.setTextColor(UiKit.ACCENT_WARN)
                lastResultTv.text = "Could not map instruction to a safe action."
                return@launch
            }
            val outcome = SafeWorkflowExecutor.executePlan(context, plan) { askUserConfirmation(it) }
            showOutcome(outcome)
        }
    }

    private suspend fun askUserConfirmation(cmd: AutomationCommand): Boolean =
        suspendCancellableCoroutine { cont ->
            AlertDialog.Builder(context)
                .setTitle("Confirm Sensitive Action")
                .setMessage("${cmd.reason.ifEmpty { "PulseReply is about to perform a sensitive UI action:" }}\n\n${cmd.toSummary()}")
                .setPositiveButton("Allow") { _, _ -> if (cont.isActive) cont.resume(true) }
                .setNegativeButton("Cancel") { _, _ -> if (cont.isActive) cont.resume(false) }
                .setOnCancelListener { if (cont.isActive) cont.resume(false) }
                .show()
        }

    private fun showOutcome(outcome: com.pulsereply.autoresponder.automation.ActionOutcome) {
        lastResultTv.setTextColor(
            when {
                outcome.success -> UiKit.ACCENT_ACTIVE
                outcome.osRestricted -> UiKit.ACCENT_WARN
                else -> UiKit.ACCENT_ERR
            }
        )
        val verifiedTag = if (outcome.verifiedStateChange) " [Verified]" else ""
        lastResultTv.text = "${outcome.message}$verifiedTag"
    }

    private fun showHierarchyDialog() {
        val snap: ScreenHierarchySnapshot? =
            PulseAccessibilityService.instance?.refreshSnapshot() ?: PulseAccessibilityService.latestSnapshotFlow.value
        val jsonText = snap?.toJsonString(pretty = true)
            ?: "Accessibility service not connected. Enable PulseReply UI Automation in Settings first."

        val tv = TextView(context).apply {
            text = jsonText
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(UiKit.TEXT_PRIMARY)
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 12), UiKit.dp(context, 16), UiKit.dp(context, 12))
        }
        val scroll = ScrollView(context).apply { addView(tv) }
        AlertDialog.Builder(context)
            .setTitle("Accessibility Hierarchy JSON")
            .setView(scroll)
            .setPositiveButton("Copy JSON") { _, _ ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("UiHierarchy", jsonText))
                Toast.makeText(context, "Copied hierarchy JSON", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openSavedProfileDialog() {
        val curr = AppRepository.savedProfileFlow.value
        val box = UiKit.column(context, padH = 20, padV = 12)
        val nameEt = EditText(context).apply { hint = "Full Name"; setText(curr.fullName) }
        val emailEt = EditText(context).apply { hint = "Email"; setText(curr.email) }
        val phoneEt = EditText(context).apply { hint = "Phone"; setText(curr.phone) }
        val cityEt = EditText(context).apply { hint = "City"; setText(curr.city) }
        box.addView(nameEt); box.addView(emailEt); box.addView(phoneEt); box.addView(cityEt)

        AlertDialog.Builder(context)
            .setTitle("Saved Form Information")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                AppRepository.updateSavedProfile(
                    SavedFormProfile(
                        fullName = nameEt.text?.toString()?.trim().orEmpty(),
                        email = emailEt.text?.toString()?.trim().orEmpty(),
                        phone = phoneEt.text?.toString()?.trim().orEmpty(),
                        city = cityEt.text?.toString()?.trim().orEmpty()
                    )
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openGeminiKeyDialog() {
        val curr = SecureVault.getGeminiApiKey(context).orEmpty()
        val box = UiKit.column(context, padH = 20, padV = 12)
        val keyEt = EditText(context).apply {
            hint = "Optional Gemini API Key (for complex AI plans)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(curr)
        }
        box.addView(keyEt)
        AlertDialog.Builder(context)
            .setTitle("Gemini Planner API Key")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> SecureVault.saveGeminiApiKey(context, keyEt.text?.toString().orEmpty()) }
            .setNeutralButton("Clear") { _, _ -> SecureVault.saveGeminiApiKey(context, "") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun render(
        settings: AppSettings,
        accConnected: Boolean,
        wakeStatus: String,
        logs: List<ExecutionLogEntry>
    ) {
        val accEnabled = PulseAccessibilityService.isAccessibilityEnabled(context)
        when {
            accConnected -> {
                accessPill.text = "Connected"
                accessPill.setTextColor(UiKit.ACCENT_ACTIVE)
                accessPill.background = UiKit.roundedSurface(UiKit.ACCENT_ACTIVE_DIM, 99, context)
            }
            accEnabled -> {
                accessPill.text = "Binding..."
                accessPill.setTextColor(UiKit.ACCENT_INFO)
                accessPill.background = UiKit.roundedSurface(UiKit.ACCENT_INFO_DIM, 99, context)
            }
            else -> {
                accessPill.text = "Not Enabled"
                accessPill.setTextColor(UiKit.ACCENT_WARN)
                accessPill.background = UiKit.roundedSurface(UiKit.ACCENT_WARN_DIM, 99, context)
            }
        }

        val dev = ScreenStateMonitor.check(context)
        lockStatusTv.text = "Screen: ${if (dev.screenAwake) "Awake" else "Off"} · Lock: ${if (dev.deviceUnlocked) "Unlocked" else "Locked"}"
        wakeStatusTv.text = wakeStatus
        if (wakeSwitch.isChecked != settings.wakeListeningEnabled) {
            wakeSwitch.isChecked = settings.wakeListeningEnabled
        }

        execLogsCol.removeAllViews()
        if (logs.isEmpty()) {
            execLogsCol.addView(UiKit.body(context, "No automation steps executed yet.", UiKit.TEXT_MUTED, 12.5f))
            return
        }
        logs.take(25).forEach { entry ->
            val tag = if (entry.success) "OK" else "FAIL"
            val ver = if (entry.verified) " [Verified]" else ""
            val line = UiKit.body(
                context,
                "[${timeFmt.format(Date(entry.timestampMs))}] $tag$ver ${entry.commandSummary}\n→ ${entry.detail}",
                if (entry.success) UiKit.TEXT_PRIMARY else UiKit.ACCENT_WARN,
                12f
            ).apply {
                setPadding(0, UiKit.dp(context, 4), 0, UiKit.dp(context, 6))
            }
            execLogsCol.addView(line)
        }
    }
}
