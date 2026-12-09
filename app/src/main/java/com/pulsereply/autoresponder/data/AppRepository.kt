package com.pulsereply.autoresponder.data

import android.content.Context
import com.pulsereply.autoresponder.automation.SavedFormProfile
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.model.AutoReplyRule
import com.pulsereply.autoresponder.model.ChatScope
import com.pulsereply.autoresponder.model.ContactScope
import com.pulsereply.autoresponder.model.MatchType
import com.pulsereply.autoresponder.model.ReplyLogEntry
import com.pulsereply.autoresponder.model.ReplyStatus
import com.pulsereply.autoresponder.model.SupportedApp
import com.pulsereply.autoresponder.model.VoiceActionType
import com.pulsereply.autoresponder.model.VoiceShortcut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

data class CompiledRule(
    val rule: AutoReplyRule,
    val keywordTokens: List<String>,
    val compiledRegex: Pattern?,
    val normalizedContacts: Set<String>,
    val replyVariants: List<String>
)

data class EngineSnapshot(
    val settings: AppSettings,
    val compiledRules: List<CompiledRule>
)

object AppRepository {

    private const val STORE_FILE = "pulsereply_store_v1.json"
    private const val MAX_LOGS = 200

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveMutex = Mutex()

    private lateinit var storeFile: File

    @Volatile
    var snapshot: EngineSnapshot = EngineSnapshot(AppSettings(), emptyList())
        private set

    private val _settingsFlow = MutableStateFlow(AppSettings())
    val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    private val _rulesFlow = MutableStateFlow<List<AutoReplyRule>>(emptyList())
    val rulesFlow: StateFlow<List<AutoReplyRule>> = _rulesFlow.asStateFlow()

    private val _logsFlow = MutableStateFlow<List<ReplyLogEntry>>(emptyList())
    val logsFlow: StateFlow<List<ReplyLogEntry>> = _logsFlow.asStateFlow()

    private val _shortcutsFlow = MutableStateFlow<List<VoiceShortcut>>(emptyList())
    val shortcutsFlow: StateFlow<List<VoiceShortcut>> = _shortcutsFlow.asStateFlow()

    private val _savedProfileFlow = MutableStateFlow(SavedFormProfile())
    val savedProfileFlow: StateFlow<SavedFormProfile> = _savedProfileFlow.asStateFlow()

    // Tracks first-contact timestamp per "packageName:chatKey" for WELCOME rules
    private val seenContacts = ConcurrentHashMap<String, Long>()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            storeFile = File(context.applicationContext.filesDir, STORE_FILE)
            loadFromDisk()
            initialized = true
        }
    }

    private fun loadFromDisk() {
        if (!storeFile.exists()) {
            val defaults = defaultRules()
            val defaultShortcuts = defaultVoiceShortcuts()
            val defaultSettings = AppSettings()
            applyState(defaultSettings, defaults, emptyList(), defaultShortcuts)
            persistAsync()
            return
        }
        runCatching {
            val root = JSONObject(storeFile.readText())
            val settings = parseSettings(root.optJSONObject("settings"))
            val rules = parseRules(root.optJSONArray("rules"))
            val logs = parseLogs(root.optJSONArray("logs"))
            val shortcuts = parseShortcuts(root.optJSONArray("shortcuts"))
            val profile = parseProfile(root.optJSONObject("profile"))
            val seenObj = root.optJSONObject("seenContacts")
            if (seenObj != null) {
                val keys = seenObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    seenContacts[k] = seenObj.optLong(k, 0L)
                }
            }
            _savedProfileFlow.value = profile
            applyState(settings, rules, logs, shortcuts)
        }.onFailure {
            applyState(AppSettings(), defaultRules(), emptyList(), defaultVoiceShortcuts())
        }
    }

    private fun applyState(
        settings: AppSettings,
        rules: List<AutoReplyRule>,
        logs: List<ReplyLogEntry>,
        shortcuts: List<VoiceShortcut>
    ) {
        val sortedRules = rules.sortedBy { it.priority }
        val compiled = sortedRules.map { compileRule(it) }
        snapshot = EngineSnapshot(settings, compiled)
        _settingsFlow.value = settings
        _rulesFlow.value = sortedRules
        _logsFlow.value = logs
        _shortcutsFlow.value = shortcuts
    }

    private fun compileRule(rule: AutoReplyRule): CompiledRule {
        val tokens = if (rule.matchType == MatchType.CONTAINS) {
            rule.pattern.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { if (rule.caseSensitive) it else it.lowercase() }
        } else {
            emptyList()
        }

        val regex = if (rule.matchType == MatchType.REGEX && rule.pattern.isNotBlank()) {
            runCatching {
                val raw = rule.pattern.trim()
                // Support friendly wildcard syntax if user writes * without regex anchors
                val expr = if (!raw.contains(".*") && raw.contains("*")) {
                    raw.split("*").joinToString(".*") { Regex.escape(it) }
                } else {
                    raw
                }
                val flags = if (rule.caseSensitive) 0 else Pattern.CASE_INSENSITIVE
                Pattern.compile(expr, flags)
            }.getOrNull()
        } else {
            null
        }

        val contacts = rule.contactList
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

        val variants = rule.replyTemplate.split("||")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(rule.replyTemplate) }

        return CompiledRule(
            rule = rule,
            keywordTokens = tokens,
            compiledRegex = regex,
            normalizedContacts = contacts,
            replyVariants = variants
        )
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settingsFlow.value)
        snapshot = snapshot.copy(settings = updated)
        _settingsFlow.value = updated
        persistAsync()
    }

    fun toggleMaster(): Boolean {
        val next = !_settingsFlow.value.masterEnabled
        updateSettings { it.copy(masterEnabled = next) }
        return next
    }

    fun upsertRule(rule: AutoReplyRule) {
        val current = _rulesFlow.value.toMutableList()
        val idx = current.indexOfFirst { it.id == rule.id }
        if (idx >= 0) {
            current[idx] = rule
        } else {
            current.add(rule)
        }
        val sorted = current.sortedBy { it.priority }
        snapshot = snapshot.copy(compiledRules = sorted.map { compileRule(it) })
        _rulesFlow.value = sorted
        persistAsync()
    }

    fun deleteRule(ruleId: String) {
        val updated = _rulesFlow.value.filterNot { it.id == ruleId }
        snapshot = snapshot.copy(compiledRules = updated.map { compileRule(it) })
        _rulesFlow.value = updated
        persistAsync()
    }

    fun toggleRuleEnabled(ruleId: String, enabled: Boolean) {
        val updated = _rulesFlow.value.map {
            if (it.id == ruleId) it.copy(enabled = enabled) else it
        }
        snapshot = snapshot.copy(compiledRules = updated.map { compileRule(it) })
        _rulesFlow.value = updated
        persistAsync()
    }

    fun addLog(entry: ReplyLogEntry) {
        val current = _logsFlow.value
        val updated = buildList(minOf(current.size + 1, MAX_LOGS)) {
            add(entry)
            for (i in 0 until minOf(current.size, MAX_LOGS - 1)) {
                add(current[i])
            }
        }
        _logsFlow.value = updated
        persistAsync()
    }

    fun clearLogs() {
        _logsFlow.value = emptyList()
        persistAsync()
    }

    fun upsertShortcut(shortcut: VoiceShortcut) {
        val current = _shortcutsFlow.value.toMutableList()
        val idx = current.indexOfFirst { it.id == shortcut.id }
        if (idx >= 0) current[idx] = shortcut else current.add(shortcut)
        _shortcutsFlow.value = current
        persistAsync()
    }

    fun deleteShortcut(id: String) {
        _shortcutsFlow.value = _shortcutsFlow.value.filterNot { it.id == id }
        persistAsync()
    }

    fun updateSavedProfile(profile: SavedFormProfile) {
        _savedProfileFlow.value = profile
        persistAsync()
    }

    fun shouldTriggerWelcome(contactKey: String, resetHours: Int, nowMs: Long): Boolean {
        val lastSeen = seenContacts[contactKey] ?: return true
        val windowMs = resetHours.coerceAtLeast(1) * 3_600_000L
        return (nowMs - lastSeen) >= windowMs
    }

    fun markContactSeen(contactKey: String, nowMs: Long) {
        seenContacts[contactKey] = nowMs
    }

    private fun persistAsync() {
        if (!initialized) return
        ioScope.launch {
            saveMutex.withLock {
                runCatching {
                    val json = serializeAll()
                    val temp = File(storeFile.parentFile, "$STORE_FILE.tmp")
                    temp.writeText(json.toString())
                    if (!temp.renameTo(storeFile)) {
                        storeFile.writeText(json.toString())
                    }
                }
            }
        }
    }

    private fun serializeAll(): JSONObject {
        val s = _settingsFlow.value
        val settingsObj = JSONObject().apply {
            put("masterEnabled", s.masterEnabled)
            put("enabledPackages", JSONArray(s.enabledPackages.toList()))
            put("globalCooldownSeconds", s.globalCooldownSeconds)
            put("quietHoursEnabled", s.quietHoursEnabled)
            put("quietStartMinutes", s.quietStartMinutes)
            put("quietEndMinutes", s.quietEndMinutes)
            put("bluetoothDrivingMode", s.bluetoothDrivingMode)
            put("ttsReadIncoming", s.ttsReadIncoming)
            put("keepAliveForeground", s.keepAliveForeground)
            put("logSkippedEvents", s.logSkippedEvents)
            put("gmailSmtpEnabled", s.gmailSmtpEnabled)
            put("gmailSkipAutomated", s.gmailSkipAutomated)
            put("wakePhrase", s.wakePhrase)
            put("wakeListeningEnabled", s.wakeListeningEnabled)
            put("ownDisplayNames", JSONArray(s.ownDisplayNames.toList()))
        }

        val rulesArr = JSONArray().apply {
            _rulesFlow.value.forEach { r ->
                put(JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("enabled", r.enabled)
                    put("priority", r.priority)
                    put("matchType", r.matchType.name)
                    put("pattern", r.pattern)
                    put("caseSensitive", r.caseSensitive)
                    put("replyTemplate", r.replyTemplate)
                    put("rotateVariants", r.rotateVariants)
                    put("targetPackages", JSONArray(r.targetPackages.toList()))
                    put("chatScope", r.chatScope.name)
                    put("contactScope", r.contactScope.name)
                    put("contactList", JSONArray(r.contactList.toList()))
                    put("delaySeconds", r.delaySeconds)
                    put("cooldownSeconds", r.cooldownSeconds)
                    put("welcomeResetHours", r.welcomeResetHours)
                })
            }
        }

        val logsArr = JSONArray().apply {
            _logsFlow.value.take(MAX_LOGS).forEach { l ->
                put(JSONObject().apply {
                    put("id", l.id)
                    put("timestampMs", l.timestampMs)
                    put("packageName", l.packageName)
                    put("appLabel", l.appLabel)
                    put("sender", l.sender)
                    put("chatName", l.chatName)
                    put("isGroup", l.isGroup)
                    put("incomingText", l.incomingText)
                    put("matchedRuleName", l.matchedRuleName ?: JSONObject.NULL)
                    put("replyText", l.replyText ?: JSONObject.NULL)
                    put("status", l.status.name)
                    put("latencyMs", l.latencyMs)
                    put("diagnosticNote", l.diagnosticNote ?: JSONObject.NULL)
                })
            }
        }

        val shortcutsArr = JSONArray().apply {
            _shortcutsFlow.value.forEach { sc ->
                put(JSONObject().apply {
                    put("id", sc.id)
                    put("phrase", sc.phrase)
                    put("actionType", sc.actionType.name)
                    put("targetPackage", sc.targetPackage)
                    put("targetLabel", sc.targetLabel)
                })
            }
        }

        val seenObj = JSONObject().apply {
            seenContacts.entries.take(500).forEach { (k, v) -> put(k, v) }
        }

        val p = _savedProfileFlow.value
        val profileObj = JSONObject().apply {
            put("fullName", p.fullName)
            put("email", p.email)
            put("phone", p.phone)
            put("city", p.city)
        }

        return JSONObject().apply {
            put("settings", settingsObj)
            put("rules", rulesArr)
            put("logs", logsArr)
            put("shortcuts", shortcutsArr)
            put("profile", profileObj)
            put("seenContacts", seenObj)
        }
    }

    private fun parseSettings(obj: JSONObject?): AppSettings {
        if (obj == null) return AppSettings()
        return AppSettings(
            masterEnabled = obj.optBoolean("masterEnabled", false),
            enabledPackages = obj.optJSONArray("enabledPackages").toStringSet()
                .ifEmpty { AppSettings().enabledPackages },
            globalCooldownSeconds = obj.optInt("globalCooldownSeconds", 15),
            quietHoursEnabled = obj.optBoolean("quietHoursEnabled", false),
            quietStartMinutes = obj.optInt("quietStartMinutes", 23 * 60),
            quietEndMinutes = obj.optInt("quietEndMinutes", 7 * 60),
            bluetoothDrivingMode = obj.optBoolean("bluetoothDrivingMode", false),
            ttsReadIncoming = obj.optBoolean("ttsReadIncoming", false),
            keepAliveForeground = obj.optBoolean("keepAliveForeground", true),
            logSkippedEvents = obj.optBoolean("logSkippedEvents", true),
            gmailSmtpEnabled = obj.optBoolean("gmailSmtpEnabled", true),
            gmailSkipAutomated = obj.optBoolean("gmailSkipAutomated", true),
            wakePhrase = obj.optString("wakePhrase", "hey pulse"),
            wakeListeningEnabled = obj.optBoolean("wakeListeningEnabled", false),
            ownDisplayNames = obj.optJSONArray("ownDisplayNames").toStringSet()
                .ifEmpty { setOf("you", "me") }
        )
    }

    private fun parseRules(arr: JSONArray?): List<AutoReplyRule> {
        if (arr == null) return defaultRules()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    AutoReplyRule(
                        id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                        name = o.optString("name", "Rule"),
                        enabled = o.optBoolean("enabled", true),
                        priority = o.optInt("priority", 10),
                        matchType = runCatching { MatchType.valueOf(o.optString("matchType")) }
                            .getOrDefault(MatchType.CONTAINS),
                        pattern = o.optString("pattern", ""),
                        caseSensitive = o.optBoolean("caseSensitive", false),
                        replyTemplate = o.optString("replyTemplate", ""),
                        rotateVariants = o.optBoolean("rotateVariants", true),
                        targetPackages = o.optJSONArray("targetPackages").toStringSet(),
                        chatScope = runCatching { ChatScope.valueOf(o.optString("chatScope")) }
                            .getOrDefault(ChatScope.DIRECT_ONLY),
                        contactScope = runCatching { ContactScope.valueOf(o.optString("contactScope")) }
                            .getOrDefault(ContactScope.EVERYONE),
                        contactList = o.optJSONArray("contactList").toStringSet(),
                        delaySeconds = o.optInt("delaySeconds", 0),
                        cooldownSeconds = o.optInt("cooldownSeconds", 60),
                        welcomeResetHours = o.optInt("welcomeResetHours", 24)
                    )
                )
            }
        }
    }

    private fun parseLogs(arr: JSONArray?): List<ReplyLogEntry> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    ReplyLogEntry(
                        id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                        timestampMs = o.optLong("timestampMs", System.currentTimeMillis()),
                        packageName = o.optString("packageName", ""),
                        appLabel = o.optString("appLabel", ""),
                        sender = o.optString("sender", ""),
                        chatName = o.optString("chatName", ""),
                        isGroup = o.optBoolean("isGroup", false),
                        incomingText = o.optString("incomingText", ""),
                        matchedRuleName = o.optString("matchedRuleName").takeIf { it.isNotEmpty() && it != "null" },
                        replyText = o.optString("replyText").takeIf { it.isNotEmpty() && it != "null" },
                        status = runCatching { ReplyStatus.valueOf(o.optString("status")) }
                            .getOrDefault(ReplyStatus.SENT),
                        latencyMs = o.optLong("latencyMs", 0L),
                        diagnosticNote = o.optString("diagnosticNote").takeIf { it.isNotEmpty() && it != "null" }
                    )
                )
            }
        }
    }

    private fun parseShortcuts(arr: JSONArray?): List<VoiceShortcut> {
        if (arr == null) return defaultVoiceShortcuts()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    VoiceShortcut(
                        id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                        phrase = o.optString("phrase", ""),
                        actionType = runCatching { VoiceActionType.valueOf(o.optString("actionType")) }
                            .getOrDefault(VoiceActionType.OPEN_APP),
                        targetPackage = o.optString("targetPackage", ""),
                        targetLabel = o.optString("targetLabel", "")
                    )
                )
            }
        }
    }

    private fun parseProfile(obj: JSONObject?): SavedFormProfile {
        if (obj == null) return SavedFormProfile()
        return SavedFormProfile(
            fullName = obj.optString("fullName", "Kishor"),
            email = obj.optString("email", ""),
            phone = obj.optString("phone", ""),
            city = obj.optString("city", "")
        )
    }

    private fun JSONArray?.toStringSet(): Set<String> {
        if (this == null) return emptySet()
        val set = LinkedHashSet<String>(length())
        for (i in 0 until length()) {
            val v = optString(i)
            if (v.isNotEmpty()) set.add(v)
        }
        return set
    }

    private fun defaultRules(): List<AutoReplyRule> = listOf(
        AutoReplyRule(
            name = "Quick Greeting",
            enabled = true,
            priority = 1,
            matchType = MatchType.CONTAINS,
            pattern = "hi, hello, hey, hy",
            replyTemplate = "Hey {name}! Got your message on {app} — I'll reply shortly. || Hi {name}, I'm currently away from my phone and will respond soon!",
            targetPackages = setOf(
                SupportedApp.WHATSAPP.packageName,
                SupportedApp.WHATSAPP_BUSINESS.packageName,
                SupportedApp.INSTAGRAM.packageName
            ),
            chatScope = ChatScope.DIRECT_ONLY,
            contactScope = ContactScope.EVERYONE,
            cooldownSeconds = 120
        ),
        AutoReplyRule(
            name = "Urgent / Call Trigger",
            enabled = true,
            priority = 2,
            matchType = MatchType.CONTAINS,
            pattern = "urgent, emergency, call me, asap",
            replyTemplate = "Hey {name}, flagged as urgent — please call me directly if you need me right now!",
            targetPackages = setOf(
                SupportedApp.WHATSAPP.packageName,
                SupportedApp.WHATSAPP_BUSINESS.packageName,
                SupportedApp.INSTAGRAM.packageName,
                SupportedApp.GMAIL.packageName
            ),
            chatScope = ChatScope.BOTH,
            contactScope = ContactScope.EVERYONE,
            cooldownSeconds = 60
        ),
        AutoReplyRule(
            name = "First-Time Welcome",
            enabled = false,
            priority = 50,
            matchType = MatchType.WELCOME,
            pattern = "",
            replyTemplate = "Welcome {name}! Thanks for reaching out. Drop your message and I'll get back to you soon.",
            targetPackages = setOf(
                SupportedApp.WHATSAPP.packageName,
                SupportedApp.WHATSAPP_BUSINESS.packageName,
                SupportedApp.INSTAGRAM.packageName
            ),
            chatScope = ChatScope.DIRECT_ONLY,
            contactScope = ContactScope.EXCEPT_SAVED,
            welcomeResetHours = 24
        ),
        AutoReplyRule(
            name = "Busy Fallback",
            enabled = false,
            priority = 99,
            matchType = MatchType.ALL_FALLBACK,
            pattern = "",
            replyTemplate = "Hi {name}, I'm busy right now (auto-reply at {time}). I'll check {app} soon!",
            targetPackages = setOf(
                SupportedApp.WHATSAPP.packageName,
                SupportedApp.INSTAGRAM.packageName,
                SupportedApp.GMAIL.packageName
            ),
            chatScope = ChatScope.DIRECT_ONLY,
            contactScope = ContactScope.EVERYONE,
            cooldownSeconds = 300
        )
    )

    private fun defaultVoiceShortcuts(): List<VoiceShortcut> = listOf(
        VoiceShortcut(
            phrase = "open whatsapp",
            actionType = VoiceActionType.OPEN_APP,
            targetPackage = SupportedApp.WHATSAPP.packageName,
            targetLabel = "WhatsApp"
        ),
        VoiceShortcut(
            phrase = "open instagram",
            actionType = VoiceActionType.OPEN_APP,
            targetPackage = SupportedApp.INSTAGRAM.packageName,
            targetLabel = "Instagram"
        ),
        VoiceShortcut(
            phrase = "open gmail",
            actionType = VoiceActionType.OPEN_APP,
            targetPackage = SupportedApp.GMAIL.packageName,
            targetLabel = "Gmail"
        )
    )
}
