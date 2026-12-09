package com.pulsereply.autoresponder.model

import java.util.UUID

enum class SupportedApp(val packageName: String, val displayName: String, val shortTag: String) {
    WHATSAPP("com.whatsapp", "WhatsApp", "WA"),
    WHATSAPP_BUSINESS("com.whatsapp.w4b", "WA Business", "WAB"),
    INSTAGRAM("com.instagram.android", "Instagram", "IG"),
    GMAIL("com.google.android.gm", "Gmail", "GM"),
    TELEGRAM("org.telegram.messenger", "Telegram", "TG");

    companion object {
        private val byPackage = entries.associateBy { it.packageName }

        fun fromPackage(pkg: String): SupportedApp? = byPackage[pkg]

        fun labelFor(pkg: String): String = byPackage[pkg]?.displayName ?: pkg.substringAfterLast('.')
    }
}

enum class MatchType(val label: String, val description: String) {
    CONTAINS("Contains", "Matches if message contains any keyword (comma-separated)"),
    EXACT("Exact", "Matches only when entire message equals trigger"),
    STARTS_WITH("Starts with", "Matches when message starts with prefix"),
    REGEX("Regex / Wildcard", "Matches custom regex or wildcard (*) pattern"),
    WELCOME("Welcome", "Replies once to new or returning contacts"),
    ALL_FALLBACK("Catch-All", "Replies if no higher-priority rule matched")
}

enum class ChatScope(val label: String) {
    DIRECT_ONLY("Direct chats only"),
    GROUPS_ONLY("Group chats only"),
    BOTH("Direct & groups")
}

enum class ContactScope(val label: String) {
    EVERYONE("Everyone"),
    SAVED_CONTACTS("Saved contacts only"),
    EXCEPT_SAVED("Unknown / non-contacts"),
    WHITELIST("Only specific names"),
    BLACKLIST("Exclude specific names")
}

data class AutoReplyRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val priority: Int = 10,
    val matchType: MatchType = MatchType.CONTAINS,
    val pattern: String = "",
    val caseSensitive: Boolean = false,
    val replyTemplate: String,
    val rotateVariants: Boolean = true,
    val targetPackages: Set<String> = setOf(
        SupportedApp.WHATSAPP.packageName,
        SupportedApp.WHATSAPP_BUSINESS.packageName,
        SupportedApp.INSTAGRAM.packageName,
        SupportedApp.GMAIL.packageName
    ),
    val chatScope: ChatScope = ChatScope.DIRECT_ONLY,
    val contactScope: ContactScope = ContactScope.EVERYONE,
    val contactList: Set<String> = emptySet(),
    val delaySeconds: Int = 0,
    val cooldownSeconds: Int = 60,
    val welcomeResetHours: Int = 24
)

data class AppSettings(
    val masterEnabled: Boolean = false,
    val enabledPackages: Set<String> = setOf(
        SupportedApp.WHATSAPP.packageName,
        SupportedApp.WHATSAPP_BUSINESS.packageName,
        SupportedApp.INSTAGRAM.packageName,
        SupportedApp.GMAIL.packageName
    ),
    val globalCooldownSeconds: Int = 15,
    val quietHoursEnabled: Boolean = false,
    val quietStartMinutes: Int = 23 * 60,
    val quietEndMinutes: Int = 7 * 60,
    val bluetoothDrivingMode: Boolean = false,
    val ttsReadIncoming: Boolean = false,
    val keepAliveForeground: Boolean = true,
    val logSkippedEvents: Boolean = true,
    val gmailSmtpEnabled: Boolean = true,
    val gmailSkipAutomated: Boolean = true,
    val wakePhrase: String = "hey pulse",
    val wakeListeningEnabled: Boolean = false,
    val ownDisplayNames: Set<String> = setOf("you", "me")
)

enum class ReplyStatus(val label: String) {
    SENT("Replied"),
    SIMULATED("Simulated"),
    SKIPPED_COOLDOWN("Cooldown"),
    SKIPPED_FILTER("Filtered"),
    SKIPPED_AMBIGUOUS("Bot / Ambiguous"),
    NO_MATCH("No Match"),
    NO_REMOTE_INPUT("No Inline Reply"),
    FAILED("Failed")
}

data class ReplyLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val chatName: String,
    val isGroup: Boolean,
    val incomingText: String,
    val matchedRuleName: String?,
    val replyText: String?,
    val status: ReplyStatus,
    val latencyMs: Long,
    val diagnosticNote: String? = null
)

enum class VoiceActionType(val label: String) {
    OPEN_APP("Open App"),
    TOGGLE_AUTO_REPLY("Toggle Responder"),
    SPEAK_STATUS("Read Status")
}

data class VoiceShortcut(
    val id: String = UUID.randomUUID().toString(),
    val phrase: String,
    val actionType: VoiceActionType = VoiceActionType.OPEN_APP,
    val targetPackage: String = "",
    val targetLabel: String = ""
)

data class LaunchableApp(
    val packageName: String,
    val label: String
)
