package com.pulsereply.autoresponder.engine

import android.app.Notification
import android.app.RemoteInput
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

sealed class ReplyCapability {
    data class Framework(
        val action: Notification.Action,
        val remoteInputs: Array<RemoteInput>
    ) : ReplyCapability()

    data class Compat(
        val action: NotificationCompat.Action,
        val remoteInputs: Array<androidx.core.app.RemoteInput>
    ) : ReplyCapability()
}

data class ParsedMessage(
    val packageName: String,
    val sender: String,
    val chatName: String,
    val chatKey: String,
    val isGroup: Boolean,
    val text: String,
    val subText: String,
    val timestampMs: Long,
    val replyCapability: ReplyCapability?,
    val availableActionTitles: List<String>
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

        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return null
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null

        val extras = notification.extras ?: return null
        val isGroup = extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION, false)
        val conversationTitle = extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        val extraTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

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
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            text = bigText?.takeIf { it.isNotEmpty() } ?: plainText.orEmpty()
        }

        if (text.isEmpty() || sender.isEmpty()) return null
        if (ownNames.contains(sender.lowercase())) return null

        val lowerText = text.lowercase()
        if (noisePrefixes.any { lowerText.startsWith(it) }) return null

        val chatName = if (isGroup && !conversationTitle.isNullOrEmpty()) {
            conversationTitle
        } else {
            extraTitle.ifEmpty { sender }
        }

        val chatKey = (sbn.groupKey ?: "${sbn.packageName}:$chatName").lowercase()
        val (replyCap, actionTitles) = findReplyCapability(notification)

        return ParsedMessage(
            packageName = sbn.packageName,
            sender = sender,
            chatName = chatName,
            chatKey = chatKey,
            isGroup = isGroup,
            text = text,
            subText = subText,
            timestampMs = timestamp,
            replyCapability = replyCap,
            availableActionTitles = actionTitles
        )
    }

    private fun findReplyCapability(notification: Notification): Pair<ReplyCapability?, List<String>> {
        val titles = ArrayList<String>()

        val actions = notification.actions
        if (actions != null) {
            for (action in actions) {
                action.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { titles.add(it) }
                val remotes = action.remoteInputs
                if (remotes != null && remotes.isNotEmpty()) {
                    return ReplyCapability.Framework(action, remotes) to titles
                }
            }
        }

        val wearActions = NotificationCompat.WearableExtender(notification).actions
        for (wearAction in wearActions) {
            wearAction.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                titles.add("Wear:$it")
            }
            val remotes = wearAction.remoteInputs
            if (remotes != null && remotes.isNotEmpty() && wearAction.actionIntent != null) {
                return ReplyCapability.Compat(wearAction, remotes) to titles
            }
        }

        return null to titles
    }
}
