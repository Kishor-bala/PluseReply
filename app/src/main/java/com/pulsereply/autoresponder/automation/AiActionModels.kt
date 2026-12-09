package com.pulsereply.autoresponder.automation

import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class SwipeDirection { UP, DOWN, LEFT, RIGHT }
enum class ScrollDirection { FORWARD, BACKWARD }
enum class TextInputMode { REPLACE, APPEND }

enum class AutomationActionType(val wireName: String) {
    CLICK("click"),
    TAP("tap"),
    SWIPE("swipe"),
    LONG_PRESS("long_press"),
    TYPE_TEXT("type_text"),
    CLEAR_TEXT("clear_text"),
    SCROLL("scroll"),
    LAUNCH_APP("launch_app"),
    INSPECT_SCREEN("inspect_screen"),
    WAIT_FOR_ELEMENT("wait_for_element"),
    TOGGLE_SWITCH("toggle_switch"),
    OPEN_SETTINGS("open_settings"),
    GLOBAL_ACTION("global_action");

    companion object {
        private val byWire = entries.associateBy { it.wireName }
        fun fromWire(value: String): AutomationActionType? = byWire[value.trim().lowercase()]
    }
}

data class ActionTarget(
    val text: String? = null,
    val contentDescription: String? = null,
    val hint: String? = null,
    val viewId: String? = null,
    val type: String? = null, // button, text_field, switch, checkbox, dropdown
    val index: Int? = null,
    val x: Float? = null,
    val y: Float? = null
)

data class AutomationCommand(
    val action: AutomationActionType,
    val target: ActionTarget = ActionTarget(),
    val text: String? = null,
    val append: Boolean = false,
    val direction: String? = null,
    val desiredChecked: Boolean? = null,
    val timeoutMs: Long = 5000L,
    val requiresConfirmation: Boolean = false,
    val reason: String = ""
) {
    fun toSummary(): String = buildString {
        append(action.wireName)
        target.text?.let { append(" text=\"$it\"") }
        target.type?.let { append(" type=$it") }
        target.index?.let { append(" #$it") }
        if (target.x != null && target.y != null) append(" (${target.x.toInt()},${target.y.toInt()})")
        text?.let { append(" input=\"$it\"") }
        direction?.let { append(" dir=$it") }
    }
}

data class UiNodeSnapshot(
    val nodeIndex: Int,
    val depth: Int,
    val packageName: String,
    val className: String,
    val role: String,
    val viewId: String,
    val text: String,
    val contentDescription: String,
    val hintText: String,
    val bounds: Rect,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isFocused: Boolean,
    val isEnabled: Boolean,
    val isPassword: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("idx", nodeIndex)
        put("depth", depth)
        put("role", role)
        if (viewId.isNotEmpty()) put("id", viewId)
        if (text.isNotEmpty()) put("text", if (isPassword) "***" else text)
        if (contentDescription.isNotEmpty()) put("desc", contentDescription)
        if (hintText.isNotEmpty()) put("hint", hintText)
        put("bounds", "[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]")
        val flags = JSONArray().apply {
            if (isClickable) put("clickable")
            if (isEditable) put("editable")
            if (isScrollable) put("scrollable")
            if (isCheckable) put(if (isChecked) "checked" else "unchecked")
            if (isFocused) put("focused")
            if (!isEnabled) put("disabled")
        }
        if (flags.length() > 0) put("flags", flags)
    }
}

data class ScreenHierarchySnapshot(
    val capturedAtMs: Long,
    val activePackage: String,
    val screenAwake: Boolean,
    val deviceUnlocked: Boolean,
    val nodes: List<UiNodeSnapshot>
) {
    fun toJsonString(pretty: Boolean = true): String {
        val root = JSONObject().apply {
            put("capturedAtMs", capturedAtMs)
            put("activePackage", activePackage)
            put("screenAwake", screenAwake)
            put("deviceUnlocked", deviceUnlocked)
            put("nodeCount", nodes.size)
            val arr = JSONArray()
            nodes.forEach { arr.put(it.toJson()) }
            put("elements", arr)
        }
        return if (pretty) root.toString(2) else root.toString()
    }

    fun compactSummary(): String {
        val interactive = nodes.count { it.isClickable || it.isEditable || it.isScrollable || it.isCheckable }
        return "Pkg: ${activePackage.ifEmpty { "unknown" }} | Nodes: ${nodes.size} ($interactive interactive)"
    }
}

data class ActionOutcome(
    val success: Boolean,
    val message: String,
    val verifiedStateChange: Boolean = false,
    val osRestricted: Boolean = false,
    val snapshotAfter: ScreenHierarchySnapshot? = null
)

data class SavedFormProfile(
    val fullName: String = "Kishor",
    val email: String = "",
    val phone: String = "",
    val city: String = ""
)

data class ExecutionLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val commandSummary: String,
    val success: Boolean,
    val verified: Boolean,
    val detail: String
)
