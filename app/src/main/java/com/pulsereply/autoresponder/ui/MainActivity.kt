package com.pulsereply.autoresponder.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pulsereply.autoresponder.automation.AutomationCommand
import com.pulsereply.autoresponder.automation.SafeWorkflowExecutor
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.service.AutoReplyListenerService
import com.pulsereply.autoresponder.service.PulseAccessibilityService
import com.pulsereply.autoresponder.voice.TtsManager
import com.pulsereply.autoresponder.voice.VoiceActionDispatcher
import com.pulsereply.autoresponder.voice.VoiceCommandOutcome
import com.pulsereply.autoresponder.voice.WakeWordSession
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private enum class Tab(val label: String) {
        HOME("Home"),
        RULES("Rules"),
        AUTOMATE("Automate"),
        LAB("AI Lab"),
        LOGS("Logs")
    }

    private var activeTab = Tab.HOME
    private var pendingDictationCallback: ((String) -> Unit)? = null

    private lateinit var pageHost: FrameLayout
    private lateinit var dashboardPage: DashboardPage
    private lateinit var rulesPage: RulesPage
    private lateinit var automatePage: AutomatePage
    private lateinit var automationLabPage: AutomationLabPage
    private lateinit var logsPage: LogsPage
    private val tabButtons = HashMap<Tab, TextView>()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) refreshAllNow()
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            pendingDictationCallback = null
            return@registerForActivityResult
        }
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            .orEmpty()

        val dictationTarget = pendingDictationCallback
        pendingDictationCallback = null
        if (dictationTarget != null) {
            if (spoken.isNotBlank()) dictationTarget(spoken)
            return@registerForActivityResult
        }

        lifecycleScope.launch {
            val outcome = VoiceActionDispatcher.handleTranscript(this@MainActivity, spoken) { cmd ->
                confirmSensitiveVoiceAction(cmd)
            }
            val statusText = when (outcome) {
                is VoiceCommandOutcome.OpenedApp -> "Launched ${outcome.appName}"
                is VoiceCommandOutcome.ToggledResponder ->
                    if (outcome.enabled) "Auto-Responder Active" else "Auto-Responder Paused"
                is VoiceCommandOutcome.RanAutomation -> outcome.summary
                is VoiceCommandOutcome.UpdatedQuickFallback -> "Quick reply updated"
                is VoiceCommandOutcome.Unrecognized -> "Heard \"$spoken\" — no matching command or app"
            }
            automatePage.updateVoiceStatus(statusText)
            Toast.makeText(this@MainActivity, statusText, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val root = UiKit.column(this).apply {
            setBackgroundColor(UiKit.BG_CANVAS)
        }

        // Top Header Bar
        val topBar = UiKit.row(this).apply {
            setPadding(UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 14), UiKit.dp(this@MainActivity, 18), UiKit.dp(this@MainActivity, 8))
        }
        val titleCol = UiKit.column(this)
        titleCol.addView(UiKit.heading(this, "PulseReply", 22f))
        titleCol.addView(UiKit.body(this, "WhatsApp · Instagram · Gmail", UiKit.TEXT_MUTED, 12f))
        topBar.addView(titleCol)
        root.addView(topBar)

        // Pages
        dashboardPage = DashboardPage(
            context = this,
            onRequestMic = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onRequestContacts = { permLauncher.launch(Manifest.permission.READ_CONTACTS) },
            onOpenVoiceSheet = { launchVoiceRecognizer(dictationCallback = null) },
            onJumpToTestSimulator = { selectTab(Tab.LOGS) }
        )
        rulesPage = RulesPage(this) { rule ->
            RuleEditorSheet.show(this, rule) { onDictated ->
                launchVoiceRecognizer(dictationCallback = onDictated)
            }
        }
        automatePage = AutomatePage(
            context = this,
            uiScope = lifecycleScope,
            onStartVoiceCommand = { launchVoiceRecognizer(dictationCallback = null) },
            onRequestBluetooth = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    permLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
        )
        automationLabPage = AutomationLabPage(
            context = this,
            uiScope = lifecycleScope,
            onSpeakAiCommand = { launchVoiceRecognizer(dictationCallback = null) },
            onRequestMic = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        )
        logsPage = LogsPage(this)

        pageHost = FrameLayout(this).apply {
            addView(dashboardPage)
            addView(rulesPage)
            addView(automatePage)
            addView(automationLabPage)
            addView(logsPage)
        }
        root.addView(pageHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Tonal Bottom Tab Strip
        val navBar = UiKit.row(this, Gravity.CENTER).apply {
            background = UiKit.roundedSurface(
                UiKit.SURFACE_CARD, 0, this@MainActivity,
                strokeColor = UiKit.OUTLINE_HAIRLINE, strokeDp = 1
            )
            setPadding(UiKit.dp(this@MainActivity, 10), UiKit.dp(this@MainActivity, 8), UiKit.dp(this@MainActivity, 10), UiKit.dp(this@MainActivity, 8))
        }
        Tab.entries.forEach { tab ->
            val btn = TextView(this).apply {
                text = tab.label
                textSize = 11.5f
                gravity = Gravity.CENTER
                minHeight = UiKit.dp(this@MainActivity, 44)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = UiKit.dp(this@MainActivity, 3)
                    marginEnd = UiKit.dp(this@MainActivity, 3)
                }
                setOnClickListener {
                    UiKit.springPop(this)
                    selectTab(tab)
                }
            }
            tabButtons[tab] = btn
            navBar.addView(btn)
        }
        root.addView(navBar)

        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            topBar.setPadding(
                UiKit.dp(this, 18),
                bars.top + UiKit.dp(this, 12),
                UiKit.dp(this, 18),
                UiKit.dp(this, 8)
            )
            navBar.setPadding(
                UiKit.dp(this, 10),
                UiKit.dp(this, 8),
                UiKit.dp(this, 10),
                bars.bottom + UiKit.dp(this, 8)
            )
            insets
        }

        selectTab(Tab.HOME, animate = false)
        observeState()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        AutoReplyListenerService.ensureReboundIfGranted(this)
        refreshAllNow()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            WakeWordSession.stop()
            TtsManager.shutdown()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        AppRepository.settingsFlow,
                        AppRepository.rulesFlow,
                        AppRepository.logsFlow,
                        AppRepository.shortcutsFlow,
                        AutoReplyListenerService.connectedFlow
                    ) { settings, rules, logs, shortcuts, _ ->
                        Quad(settings, rules, logs, shortcuts)
                    }.collect { (settings, rules, logs, shortcuts) ->
                        dashboardPage.render(settings, rules.count { it.enabled }, logs)
                        rulesPage.render(rules)
                        automatePage.render(settings, shortcuts)
                        logsPage.render(logs)
                    }
                }
                launch {
                    combine(
                        AppRepository.settingsFlow,
                        PulseAccessibilityService.connectedFlow,
                        WakeWordSession.statusFlow,
                        SafeWorkflowExecutor.logsFlow
                    ) { settings, accConnected, wakeStatus, execLogs ->
                        Quad(settings, accConnected, wakeStatus, execLogs)
                    }.collect { (settings, accConnected, wakeStatus, execLogs) ->
                        automationLabPage.render(settings, accConnected, wakeStatus, execLogs)
                    }
                }
            }
        }
    }

    private suspend fun confirmSensitiveVoiceAction(cmd: AutomationCommand): Boolean =
        suspendCancellableCoroutine { cont ->
            AlertDialog.Builder(this)
                .setTitle("Confirm Voice Automation")
                .setMessage("${cmd.reason.ifEmpty { "Confirm sensitive action:" }}\n\n${cmd.toSummary()}")
                .setPositiveButton("Allow") { _, _ -> if (cont.isActive) cont.resume(true) }
                .setNegativeButton("Cancel") { _, _ -> if (cont.isActive) cont.resume(false) }
                .setOnCancelListener { if (cont.isActive) cont.resume(false) }
                .show()
        }

    private fun refreshAllNow() {
        val snap = AppRepository.snapshot
        dashboardPage.render(
            snap.settings,
            snap.compiledRules.count { it.rule.enabled },
            AppRepository.logsFlow.value
        )
        automationLabPage.render(
            snap.settings,
            PulseAccessibilityService.instance != null,
            WakeWordSession.statusFlow.value,
            SafeWorkflowExecutor.logsFlow.value
        )
    }

    private fun selectTab(tab: Tab, animate: Boolean = true) {
        activeTab = tab
        val map = mapOf(
            Tab.HOME to dashboardPage,
            Tab.RULES to rulesPage,
            Tab.AUTOMATE to automatePage,
            Tab.LAB to automationLabPage,
            Tab.LOGS to logsPage
        )
        map.forEach { (t, view) ->
            if (t == tab) {
                view.visibility = View.VISIBLE
                if (animate) UiKit.fadeSlideIn(view)
            } else {
                view.visibility = View.GONE
            }
        }
        tabButtons.forEach { (t, btn) ->
            val selected = t == tab
            btn.setTextColor(if (selected) UiKit.ACCENT_ACTIVE else UiKit.TEXT_SECONDARY)
            btn.background = if (selected) {
                UiKit.roundedSurface(UiKit.ACCENT_ACTIVE_DIM, 14, this)
            } else {
                null
            }
        }
    }

    private fun launchVoiceRecognizer(dictationCallback: ((String) -> Unit)?) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        pendingDictationCallback = dictationCallback
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(
                RecognizerIntent.EXTRA_PROMPT,
                if (dictationCallback != null) "Speak your auto-reply template"
                else "Say a command (e.g. Open WhatsApp)"
            )
        }
        runCatching { speechLauncher.launch(intent) }.onFailure {
            pendingDictationCallback = null
            Toast.makeText(this, "No speech recognition service installed", Toast.LENGTH_SHORT).show()
        }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
