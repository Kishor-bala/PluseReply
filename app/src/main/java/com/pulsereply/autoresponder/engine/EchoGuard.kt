package com.pulsereply.autoresponder.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Prevents infinite self-reply loops (echoes when notifications re-post after sending)
 * and enforces per-chat / per-rule cooldown windows in O(1) time.
 */
object EchoGuard {

    private const val ECHO_WINDOW_MS = 12_000L

    private val recentSentFingerprints = ConcurrentHashMap<String, Long>()
    private val lastReplyByChat = ConcurrentHashMap<String, Long>()
    private val lastReplyByRuleChat = ConcurrentHashMap<String, Long>()

    fun recordSent(packageName: String, chatKey: String, replyText: String, ruleId: String, nowMs: Long) {
        val fingerprint = "$packageName|$chatKey|${replyText.trim().lowercase().hashCode()}"
        recentSentFingerprints[fingerprint] = nowMs
        lastReplyByChat["$packageName|$chatKey"] = nowMs
        lastReplyByRuleChat["$ruleId|$packageName|$chatKey"] = nowMs
        pruneIfNeeded(nowMs)
    }

    fun isSelfEcho(packageName: String, chatKey: String, incomingText: String, nowMs: Long): Boolean {
        val fingerprint = "$packageName|$chatKey|${incomingText.trim().lowercase().hashCode()}"
        val sentAt = recentSentFingerprints[fingerprint] ?: return false
        return (nowMs - sentAt) <= ECHO_WINDOW_MS
    }

    fun isInCooldown(
        packageName: String,
        chatKey: String,
        ruleId: String,
        globalCooldownSec: Int,
        ruleCooldownSec: Int,
        nowMs: Long
    ): Boolean {
        if (globalCooldownSec > 0) {
            val lastGlobal = lastReplyByChat["$packageName|$chatKey"] ?: 0L
            if (nowMs - lastGlobal < globalCooldownSec * 1000L) return true
        }
        if (ruleCooldownSec > 0) {
            val lastRule = lastReplyByRuleChat["$ruleId|$packageName|$chatKey"] ?: 0L
            if (nowMs - lastRule < ruleCooldownSec * 1000L) return true
        }
        return false
    }

    private fun pruneIfNeeded(nowMs: Long) {
        if (recentSentFingerprints.size > 250) {
            recentSentFingerprints.entries.removeIf { nowMs - it.value > ECHO_WINDOW_MS }
        }
        if (lastReplyByChat.size > 500) {
            lastReplyByChat.entries.removeIf { nowMs - it.value > 3_600_000L }
        }
        if (lastReplyByRuleChat.size > 500) {
            lastReplyByRuleChat.entries.removeIf { nowMs - it.value > 3_600_000L }
        }
    }
}
