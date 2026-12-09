package com.pulsereply.autoresponder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.engine.ContactCache
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.model.ReplyLogEntry
import com.pulsereply.autoresponder.model.ReplyStatus
import com.pulsereply.autoresponder.model.SupportedApp
import com.pulsereply.autoresponder.service.AutoReplyListenerService
import com.pulsereply.autoresponder.service.PulseAccessibilityService

class DashboardPage(
    context: Context,
    private val onRequestMic: () -> Unit,
    private val onRequestContacts: () -> Unit,
    private val onOpenVoiceSheet: () -> Unit,
    private val onJumpToTestSimulator: () -> Unit
) : ScrollView(context) {

    private val rootCol = UiKit.column(context, padH = 16, padV = 12)
    private val statusPill: TextView
    private val statusHeadline: TextView
    private val statusSub: TextView
    private val masterSwitch: MaterialSwitch
    private val heroCard = UiKit.card(context, UiKit.SURFACE_CARD, radiusDp = 24)
    private val sentCountMetric: TextView
    private val latencyMetric: TextView
    private val rulesMetric: TextView
    private val appChipGroup: ChipGroup
    private val checklistCol = UiKit.column(context)

    init {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(rootCol)

        // Hero Live Status Card
        val heroInner = UiKit.column(context, padH = 20, padV = 20)
        val topRow = UiKit.row(context)
        statusPill = UiKit.pillBadge(context, "PAUSED", UiKit.ACCENT_WARN_DIM, UiKit.ACCENT_WARN)
        masterSwitch = UiKit.switchControl(context)
        masterSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (AppRepository.snapshot.settings.masterEnabled != isChecked) {
                AppRepository.updateSettings { it.copy(masterEnabled = isChecked) }
                UiKit.springPop(heroCard)
            }
        }
        topRow.addView(statusPill)
        topRow.addView(UiKit.flexSpacer(context))
        topRow.addView(masterSwitch)

        statusHeadline = UiKit.heading(context, "Automation Paused", sizeSp = 22f).apply {
            setPadding(0, UiKit.dp(context, 14), 0, UiKit.dp(context, 4))
        }
        statusSub = UiKit.body(context, "Grant notification access and flip the switch to automate replies.")

        val actionRow = UiKit.row(context).apply {
            setPadding(0, UiKit.dp(context, 16), 0, 0)
        }
        val voiceBtn = UiKit.tonalButton(context, "Voice Command").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 48), 1f)
            setOnClickListener {
                UiKit.springPop(this)
                onOpenVoiceSheet()
            }
        }
        val testBtn = UiKit.outlineButton(context, "Test Rules").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 48), 1f).apply {
                marginStart = UiKit.dp(context, 10)
            }
            setOnClickListener { onJumpToTestSimulator() }
        }
        actionRow.addView(voiceBtn)
        actionRow.addView(testBtn)

        heroInner.addView(topRow)
        heroInner.addView(statusHeadline)
        heroInner.addView(statusSub)
        heroInner.addView(actionRow)
        heroCard.addView(heroInner)
        rootCol.addView(heroCard)

        // Telemetry Strip
        val metricsRow = UiKit.row(context).apply {
            setPadding(0, 0, 0, UiKit.dp(context, 12))
        }
        sentCountMetric = addMetricTile(metricsRow, "Replies Sent")
        metricsRow.addView(UiKit.spacer(context, widthDp = 8))
        latencyMetric = addMetricTile(metricsRow, "Avg Speed")
        metricsRow.addView(UiKit.spacer(context, widthDp = 8))
        rulesMetric = addMetricTile(metricsRow, "Active Rules")
        rootCol.addView(metricsRow)

        // Target Apps Card
        rootCol.addView(UiKit.sectionLabel(context, "Monitored Channels"))
        val appsCard = UiKit.card(context)
        val appsInner = UiKit.column(context, padH = 16, padV = 14)
        appsInner.addView(UiKit.body(context, "Tap to toggle which apps PulseReply intercepts:", sizeSp = 12.5f))
        appsInner.addView(UiKit.spacer(context, heightDp = 10))
        appChipGroup = ChipGroup(context).apply {
            chipSpacingHorizontal = UiKit.dp(context, 8)
            chipSpacingVertical = UiKit.dp(context, 6)
        }
        SupportedApp.entries.forEach { app ->
            val chip = UiKit.filterChip(context, app.displayName).apply {
                tag = app.packageName
                setOnCheckedChangeListener { _, checked ->
                    val current = AppRepository.snapshot.settings.enabledPackages
                    val updated = if (checked) current + app.packageName else current - app.packageName
                    if (updated != current) {
                        AppRepository.updateSettings { it.copy(enabledPackages = updated) }
                    }
                }
            }
            appChipGroup.addView(chip)
        }
        appsInner.addView(appChipGroup)
        appsCard.addView(appsInner)
        rootCol.addView(appsCard)

        // System Permissions Checklist
        rootCol.addView(UiKit.sectionLabel(context, "System Readiness"))
        val permCard = UiKit.card(context)
        checklistCol.setPadding(UiKit.dp(context, 16), UiKit.dp(context, 8), UiKit.dp(context, 16), UiKit.dp(context, 8))
        permCard.addView(checklistCol)
        rootCol.addView(permCard)
        rootCol.addView(UiKit.spacer(context, heightDp = 80))
    }

    private fun addMetricTile(parent: LinearLayout, caption: String): TextView {
        val card = UiKit.card(context, UiKit.SURFACE_ELEVATED, radiusDp = 16).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val box = UiKit.column(context, padH = 14, padV = 12)
        val valueTv = UiKit.metricValue(context, "0", sizeSp = 20f)
        val labelTv = UiKit.body(context, caption, UiKit.TEXT_MUTED, sizeSp = 11.5f)
        box.addView(valueTv)
        box.addView(labelTv)
        card.addView(box)
        parent.addView(card)
        return valueTv
    }

    fun render(settings: AppSettings, activeRulesCount: Int, logs: List<ReplyLogEntry>) {
        val hasListener = AutoReplyListenerService.isNotificationAccessGranted(context)
        val isBound = AutoReplyListenerService.isConnected
        val isArmed = settings.masterEnabled && hasListener && isBound

        if (masterSwitch.isChecked != settings.masterEnabled) {
            masterSwitch.isChecked = settings.masterEnabled
        }

        when {
            !hasListener -> {
                statusPill.text = "SETUP NEEDED"
                statusPill.setTextColor(UiKit.ACCENT_WARN)
                statusPill.background = UiKit.roundedSurface(UiKit.ACCENT_WARN_DIM, 99, context)
                statusHeadline.text = "Notification Access Off"
                statusSub.text = "Enable PulseReply in Notification Access below so WhatsApp, Instagram, and Gmail notifications can be read."
            }
            !isBound -> {
                statusPill.text = "DISCONNECTED"
                statusPill.setTextColor(UiKit.ACCENT_WARN)
                statusPill.background = UiKit.roundedSurface(UiKit.ACCENT_WARN_DIM, 99, context)
                statusHeadline.text = "Listener Disconnected by OS"
                statusSub.text = "Permission is granted, but Android unbound the background service. Tap Rebind below or toggle Notification Access off/on."
            }
            isArmed -> {
                statusPill.text = "ACTIVE"
                statusPill.setTextColor(UiKit.ACCENT_ACTIVE)
                statusPill.background = UiKit.roundedSurface(UiKit.ACCENT_ACTIVE_DIM, 99, context)
                statusHeadline.text = "Auto-Responder Live"
                val btNote = if (settings.bluetoothDrivingMode) " (Bluetooth Driving Mode)" else ""
                statusSub.text = "Service bound & listening across ${settings.enabledPackages.size} apps$btNote."
            }
            else -> {
                statusPill.text = "PAUSED"
                statusPill.setTextColor(UiKit.TEXT_SECONDARY)
                statusPill.background = UiKit.roundedSurface(UiKit.SURFACE_ELEVATED, 99, context)
                statusHeadline.text = "Automation Paused"
                statusSub.text = "Notification listener connected. Flip the switch above or use the Quick Settings tile to arm."
            }
        }

        val sentLogs = logs.filter { it.status == ReplyStatus.SENT }
        sentCountMetric.text = sentLogs.size.toString()
        val avgMs = if (sentLogs.isEmpty()) 0L else sentLogs.map { it.latencyMs }.average().toLong()
        latencyMetric.text = "${avgMs}ms"
        rulesMetric.text = activeRulesCount.toString()

        for (i in 0 until appChipGroup.childCount) {
            val chip = appChipGroup.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
            val pkg = chip.tag as? String ?: continue
            val shouldCheck = settings.enabledPackages.contains(pkg)
            if (chip.isChecked != shouldCheck) chip.isChecked = shouldCheck
        }

        refreshChecklist(hasListener, isBound)
    }

    private fun refreshChecklist(hasListener: Boolean, isBound: Boolean) {
        checklistCol.removeAllViews()
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasContacts = ContactCache.hasContactsPermission(context)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)

        addCheckRow(
            title = "Notification Access",
            subtitle = "Required to read & reply to WA / IG / Gmail",
            granted = hasListener,
            actionLabel = if (hasListener) "Ready" else "Grant"
        ) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val hasAccessibility = PulseAccessibilityService.isAccessibilityEnabled(context)
        addCheckRow(
            title = "UI Accessibility Service",
            subtitle = "Enables AI Lab touch, typing, scroll & UI inspection",
            granted = hasAccessibility,
            actionLabel = if (hasAccessibility) "Ready" else "Enable"
        ) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        if (hasListener && !isBound) {
            addCheckRow(
                title = "Live Service Binding",
                subtitle = "OS suspended listener — tap to rebind or toggle access",
                granted = false,
                actionLabel = "Rebind"
            ) {
                AutoReplyListenerService.ensureReboundIfGranted(context)
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        addCheckRow(
            title = "Microphone (Speech-to-Text)",
            subtitle = "Voice commands to open apps & dictate replies",
            granted = hasMic,
            actionLabel = if (hasMic) "Ready" else "Allow"
        ) { onRequestMic() }

        addCheckRow(
            title = "Contacts Filter (Optional)",
            subtitle = "Enables Saved Contacts / Unknown Leads scopes",
            granted = hasContacts,
            actionLabel = if (hasContacts) "Ready" else "Allow"
        ) { onRequestContacts() }

        addCheckRow(
            title = "Unrestricted Battery",
            subtitle = "Prevents OEM background sleep killing listener",
            granted = ignoringBattery,
            actionLabel = if (ignoringBattery) "Ready" else "Optimize"
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                    )
                }.onFailure {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
    }

    private fun addCheckRow(
        title: String,
        subtitle: String,
        granted: Boolean,
        actionLabel: String,
        onClick: () -> Unit
    ) {
        val row = UiKit.row(context).apply {
            setPadding(0, UiKit.dp(context, 10), 0, UiKit.dp(context, 10))
        }
        val textCol = UiKit.column(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(context, 12)
            }
        }
        textCol.addView(UiKit.body(context, title, UiKit.TEXT_PRIMARY, 14.5f))
        textCol.addView(UiKit.body(context, subtitle, UiKit.TEXT_MUTED, 12f))

        val badge = UiKit.pillBadge(
            context,
            actionLabel,
            if (granted) UiKit.ACCENT_ACTIVE_DIM else UiKit.ACCENT_WARN_DIM,
            if (granted) UiKit.ACCENT_ACTIVE else UiKit.ACCENT_WARN
        ).apply {
            gravity = Gravity.CENTER
            minHeight = UiKit.dp(context, 34)
            setOnClickListener { if (!granted) onClick() }
        }
        row.setOnClickListener { if (!granted) onClick() }
        row.addView(textCol)
        row.addView(badge)
        checklistCol.addView(row)
    }
}
