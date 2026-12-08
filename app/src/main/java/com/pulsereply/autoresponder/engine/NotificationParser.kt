package com.pulsereply.autoresponder.engine

import android.app.Notification
import android.app.RemoteInput
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

data class ReplyCapability(
    val action: Notification.Action,
    val remoteInputs: Array<RemoteInput>
)

data class ParsedMessage(
    val packageName: String,
    val sender: String,
    val chatName: String,
    val chatKey: String,
    val isGroup: Boolean,
    val text: String,
    val timestampMs: Long,
    val replyCapability: ReplyCapability?
)

object NotificationParser {

    private val noisePrefixes = listOf(
        "checking for new messages",
        "checking for messages",
        "backup in progress",
        "restoring media",
        "whatsapp web is currently active",
        "new messages",
        "messages from"
    )

    fun parse(sbn: StatusBarNotification, ownNames: Set<String>): ParsedMessage? {
        val notification = sbn.notification ?: return null
        val flags = notification.flags

        // Skip ongoing status notifications and grouped summary headers
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return null
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null

        val extras = notification.extras ?: return null
        val isGroup = extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION, false)
        val conversationTitle = extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        val extraTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()

        val messagingStyle = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()

        var sender = extraTitle
        var text = ""
        var timestamp = sbn.postTime

        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val latest = messagingStyle.messages.last()
            text = latest.text?.toString()?.trim().orEmpty()
            val personName = latest.person?.name?.toString()?.trim()
            if (!personName.isNullOrEmpty()) {
                sender = personName
            }
            if (latest.timestamp > 0L) {
                timestamp = latest.timestamp
            }
        }

        if (text.isEmpty()) {
            text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: ""
        }

        if (text.isEmpty() || sender.isEmpty()) return null

        // Skip own echoed sender names ("You", "Me")
        if (ownNames.contains(sender.lowercase())) return null

        val lowerText = text.lowercase()
        if (noisePrefixes.any { lowerText.startsWith(it) }) return null

        // WhatsApp sometimes embeds "Sender: message" in fallback title/text
        val chatName = if (isGroup && !conversationTitle.isNullOrEmpty()) {
            conversationTitle
        } else {
            extraTitle.ifEmpty { sender }
        }

        val chatKey = (sbn.groupKey ?: "${sbn.packageName}:$chatName").lowercase()
        val replyCap = findReplyCapability(notification)

        return ParsedMessage(
            packageName = sbn.packageName,
            sender = sender,
            chatName = chatName,
            chatKey = chatKey,
            isGroup = isGroup,
            text = text,
            timestampMs = timestamp,
            replyCapability = replyCap
        )
    }

    private fun findReplyCapability(notification: Notification): ReplyCapability? {
        val actions = notification.actions
        if (actions != null) {
            for (action in actions) {
                val remotes = action.remoteInputs
                if (remotes != null && remotes.isNotEmpty()) {
                    return ReplyCapability(action, remotes)
                }
            }
        }
        return null
    }
}
