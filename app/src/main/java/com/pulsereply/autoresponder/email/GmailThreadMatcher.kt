package com.pulsereply.autoresponder.email

import java.util.concurrent.ConcurrentHashMap

sealed class GmailMatchResult {
    data class Matched(val candidate: ImapHeaderCandidate) : GmailMatchResult()
    data class Skipped(val reason: String) : GmailMatchResult()
}

object GmailThreadMatcher {

    private val automatedLocalParts = listOf(
        "noreply", "no-reply", "donotreply", "do-not-reply",
        "notifications", "notification", "mailer-daemon", "postmaster",
        "bounce", "automated", "newsletter", "alerts"
    )

    // Tracks replied Message-IDs so a notification refresh never sends duplicate emails
    private val repliedMessageIds = ConcurrentHashMap<String, Long>()

    fun findAccurateMatch(
        myEmail: String,
        notifTitle: String,
        notifText: String,
        notifSubText: String,
        postTimeMs: Long,
        candidates: List<ImapHeaderCandidate>,
        skipAutomated: Boolean
    ): GmailMatchResult {
        val cleanMyEmail = myEmail.trim().lowercase()
        if (notifSubText.contains("@") && !notifSubText.lowercase().contains(cleanMyEmail)) {
            return GmailMatchResult.Skipped("Different Gmail account ($notifSubText)")
        }

        // Gmail grouped titles sometimes look like "John Doe (2)"
        val cleanTitle = notifTitle.replace(Regex("\\s*\\(\\d+\\)\\s*$"), "").trim().lowercase()
        val normText = notifText.trim().lowercase()
        val firstLineSubject = normText.lineSequence().firstOrNull()?.trim().orEmpty()

        data class Scored(val candidate: ImapHeaderCandidate, val score: Int)

        val scored = ArrayList<Scored>()
        for (c in candidates) {
            val fromEmail = c.fromEmail.lowercase()
            if (fromEmail == cleanMyEmail) continue

            if (c.messageId.isNotEmpty() && repliedMessageIds.containsKey(c.messageId)) {
                continue
            }

            if (skipAutomated) {
                val local = fromEmail.substringBefore('@')
                if (automatedLocalParts.any { local == it || local.startsWith("$it+") || local.startsWith("$it.") || local.contains("noreply") }) {
                    continue
                }
            }

            val fromName = c.fromName.lowercase()
            val localPart = fromEmail.substringBefore('@')
            val subj = c.subject.trim().lowercase()

            val senderMatches = cleanTitle.isNotEmpty() && (
                fromName == cleanTitle ||
                    fromName.contains(cleanTitle) ||
                    cleanTitle.contains(fromName) ||
                    localPart == cleanTitle ||
                    normText.contains(fromEmail)
                )

            val subjectMatches = subj.isNotEmpty() && (
                normText.contains(subj) ||
                    firstLineSubject == subj ||
                    (firstLineSubject.length >= 6 && subj.contains(firstLineSubject))
                )

            // Require BOTH sender and subject signals so we never reply to the wrong person
            if (!senderMatches || !subjectMatches) continue

            var score = 100
            if (fromName == cleanTitle) score += 25
            if (firstLineSubject == subj) score += 25
            if (c.dateMs > 0L && postTimeMs > 0L) {
                val diffMin = kotlin.math.abs(postTimeMs - c.dateMs) / 60_000L
                if (diffMin <= 5L) score += 20
                else if (diffMin > 60L) score -= 30
            }
            if (score > 0) scored.add(Scored(c, score))
        }

        if (scored.isEmpty()) {
            return GmailMatchResult.Skipped("No unambiguous unread email matched sender + subject")
        }

        val maxScore = scored.maxOf { it.score }
        val topMatches = scored.filter { it.score == maxScore }
        val uniqueSenders = topMatches.map { it.candidate.fromEmail }.distinct()
        if (uniqueSenders.size > 1) {
            return GmailMatchResult.Skipped("Ambiguous: multiple senders matched ($uniqueSenders)")
        }

        return GmailMatchResult.Matched(topMatches.first().candidate)
    }

    fun markReplied(messageId: String) {
        if (messageId.isBlank()) return
        repliedMessageIds[messageId] = System.currentTimeMillis()
        if (repliedMessageIds.size > 500) {
            val cutoff = System.currentTimeMillis() - 7L * 86_400_000L
            repliedMessageIds.entries.removeIf { it.value < cutoff }
        }
    }
}
