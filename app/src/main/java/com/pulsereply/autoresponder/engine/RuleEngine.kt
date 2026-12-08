package com.pulsereply.autoresponder.engine

import android.content.Context
import com.pulsereply.autoresponder.data.CompiledRule
import com.pulsereply.autoresponder.data.EngineSnapshot
import com.pulsereply.autoresponder.model.AppSettings
import com.pulsereply.autoresponder.model.AutoReplyRule
import com.pulsereply.autoresponder.model.ChatScope
import com.pulsereply.autoresponder.model.ContactScope
import com.pulsereply.autoresponder.model.MatchType
import com.pulsereply.autoresponder.model.SupportedApp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

sealed class EvaluationOutcome {
    data class Matched(
        val rule: AutoReplyRule,
        val replyText: String
    ) : EvaluationOutcome()

    data class FilteredOut(val reason: String) : EvaluationOutcome()
    data object NoMatch : EvaluationOutcome()
}

object RuleEngine {

    private val roundRobinCounter = AtomicInteger(0)

    fun evaluate(
        context: Context,
        snapshot: EngineSnapshot,
        packageName: String,
        sender: String,
        chatName: String,
        chatKey: String,
        isGroup: Boolean,
        incomingText: String,
        nowMs: Long,
        ignoreMasterSwitch: Boolean = false,
        ignoreCooldown: Boolean = false,
        markSeenOnWelcome: Boolean = true
    ): EvaluationOutcome {
        val settings = snapshot.settings
        if (!ignoreMasterSwitch && !settings.masterEnabled) {
            return EvaluationOutcome.FilteredOut("Auto-reply paused")
        }

        if (!settings.enabledPackages.contains(packageName)) {
            return EvaluationOutcome.FilteredOut("App disabled in settings")
        }

        if (!ignoreMasterSwitch && isWithinQuietHours(settings, nowMs)) {
            return EvaluationOutcome.FilteredOut("Quiet hours active")
        }

        val contactKey = "$packageName:$chatKey"
        val normalizedIncoming = incomingText.trim()
        val lowerIncoming = normalizedIncoming.lowercase()
        val normalizedSender = sender.trim().lowercase()
        val normalizedChat = chatName.trim().lowercase()

        // First pass: specific rules (CONTAINS, EXACT, STARTS_WITH, REGEX)
        // Second pass: WELCOME
        // Third pass: ALL_FALLBACK
        val specificRules = ArrayList<CompiledRule>(snapshot.compiledRules.size)
        val welcomeRules = ArrayList<CompiledRule>(2)
        val fallbackRules = ArrayList<CompiledRule>(2)

        for (cr in snapshot.compiledRules) {
            if (!cr.rule.enabled) continue
            if (!cr.rule.targetPackages.contains(packageName)) continue
            when (cr.rule.matchType) {
                MatchType.WELCOME -> welcomeRules.add(cr)
                MatchType.ALL_FALLBACK -> fallbackRules.add(cr)
                else -> specificRules.add(cr)
            }
        }

        val candidate = findFirstMatch(
            context, specificRules, settings, packageName, chatKey,
            normalizedSender, normalizedChat, isGroup,
            normalizedIncoming, lowerIncoming, nowMs, ignoreCooldown
        ) ?: findWelcomeMatch(
            context, welcomeRules, settings, packageName, chatKey, contactKey,
            normalizedSender, normalizedChat, isGroup,
            nowMs, ignoreCooldown, markSeenOnWelcome
        ) ?: findFirstMatch(
            context, fallbackRules, settings, packageName, chatKey,
            normalizedSender, normalizedChat, isGroup,
            normalizedIncoming, lowerIncoming, nowMs, ignoreCooldown
        )

        if (markSeenOnWelcome) {
            com.pulsereply.autoresponder.data.AppRepository.markContactSeen(contactKey, nowMs)
        }

        return if (candidate != null) {
            val reply = renderReply(candidate, packageName, sender, chatName, normalizedIncoming, nowMs)
            EvaluationOutcome.Matched(candidate.rule, reply)
        } else {
            EvaluationOutcome.NoMatch
        }
    }

    private fun findFirstMatch(
        context: Context,
        rules: List<CompiledRule>,
        settings: AppSettings,
        packageName: String,
        chatKey: String,
        normalizedSender: String,
        normalizedChat: String,
        isGroup: Boolean,
        incoming: String,
        lowerIncoming: String,
        nowMs: Long,
        ignoreCooldown: Boolean
    ): CompiledRule? {
        for (cr in rules) {
            val r = cr.rule
            if (!matchesChatAndContactScope(context, cr, normalizedSender, normalizedChat, isGroup)) {
                continue
            }
            if (!ignoreCooldown && EchoGuard.isInCooldown(
                    packageName, chatKey, r.id,
                    settings.globalCooldownSeconds, r.cooldownSeconds, nowMs
                )
            ) {
                continue
            }
            if (matchesPattern(cr, incoming, lowerIncoming)) {
                return cr
            }
        }
        return null
    }

    private fun findWelcomeMatch(
        context: Context,
        rules: List<CompiledRule>,
        settings: AppSettings,
        packageName: String,
        chatKey: String,
        contactKey: String,
        normalizedSender: String,
        normalizedChat: String,
        isGroup: Boolean,
        nowMs: Long,
        ignoreCooldown: Boolean,
        checkHistory: Boolean
    ): CompiledRule? {
        for (cr in rules) {
            val r = cr.rule
            if (!matchesChatAndContactScope(context, cr, normalizedSender, normalizedChat, isGroup)) {
                continue
            }
            if (!ignoreCooldown && EchoGuard.isInCooldown(
                    packageName, chatKey, r.id,
                    settings.globalCooldownSeconds, r.cooldownSeconds, nowMs
                )
            ) {
                continue
            }
            val shouldWelcome = if (checkHistory) {
                com.pulsereply.autoresponder.data.AppRepository.shouldTriggerWelcome(
                    contactKey, r.welcomeResetHours, nowMs
                )
            } else {
                true
            }
            if (shouldWelcome) return cr
        }
        return null
    }

    private fun matchesChatAndContactScope(
        context: Context,
        cr: CompiledRule,
        normalizedSender: String,
        normalizedChat: String,
        isGroup: Boolean
    ): Boolean {
        val rule = cr.rule
        when (rule.chatScope) {
            ChatScope.DIRECT_ONLY -> if (isGroup) return false
            ChatScope.GROUPS_ONLY -> if (!isGroup) return false
            ChatScope.BOTH -> Unit
        }

        return when (rule.contactScope) {
            ContactScope.EVERYONE -> true
            ContactScope.SAVED_CONTACTS -> ContactCache.isSavedContact(context, normalizedSender)
            ContactScope.EXCEPT_SAVED -> !ContactCache.isSavedContact(context, normalizedSender)
            ContactScope.WHITELIST -> cr.normalizedContacts.any {
                normalizedSender.contains(it) || normalizedChat.contains(it)
            }
            ContactScope.BLACKLIST -> cr.normalizedContacts.none {
                normalizedSender.contains(it) || normalizedChat.contains(it)
            }
        }
    }

    private fun matchesPattern(cr: CompiledRule, incoming: String, lowerIncoming: String): Boolean {
        val r = cr.rule
        val haystack = if (r.caseSensitive) incoming else lowerIncoming
        val needle = if (r.caseSensitive) r.pattern.trim() else r.pattern.trim().lowercase()

        return when (r.matchType) {
            MatchType.EXACT -> haystack == needle
            MatchType.STARTS_WITH -> needle.isNotEmpty() && haystack.startsWith(needle)
            MatchType.CONTAINS -> cr.keywordTokens.any { token -> haystack.contains(token) }
            MatchType.REGEX -> cr.compiledRegex?.matcher(incoming)?.find() == true
            MatchType.WELCOME, MatchType.ALL_FALLBACK -> true
        }
    }

    private fun renderReply(
        cr: CompiledRule,
        packageName: String,
        sender: String,
        chatName: String,
        incoming: String,
        nowMs: Long
    ): String {
        val variants = cr.replyVariants
        val template = if (variants.size == 1) {
            variants[0]
        } else if (cr.rule.rotateVariants) {
            val idx = Math.floorMod(roundRobinCounter.getAndIncrement(), variants.size)
            variants[idx]
        } else {
            variants.random()
        }

        val date = Date(nowMs)
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)
        val dateStr = SimpleDateFormat("dd MMM", Locale.getDefault()).format(date)
        val appName = SupportedApp.labelFor(packageName)

        return template
            .replace("{name}", sender)
            .replace("{chat}", chatName)
            .replace("{app}", appName)
            .replace("{time}", timeStr)
            .replace("{date}", dateStr)
            .replace("{message}", incoming)
    }

    fun isWithinQuietHours(settings: AppSettings, nowMs: Long): Boolean {
        if (!settings.quietHoursEnabled) return false
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val currentMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val start = settings.quietStartMinutes
        val end = settings.quietEndMinutes
        return if (start <= end) {
            currentMinutes in start until end
        } else {
            // Spans midnight (e.g., 23:00 -> 07:00)
            currentMinutes >= start || currentMinutes < end
        }
    }
}
