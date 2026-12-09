package com.pulsereply.autoresponder.automation

import android.content.Context
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.data.SecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object NaturalLanguagePlanner {

    private val sensitiveWords = listOf(
        "send", "submit", "delete", "remove", "pay", "payment",
        "checkout", "purchase", "buy", "transfer", "confirm order"
    )

    suspend fun buildPlan(
        context: Context,
        instruction: String,
        screenSnapshot: ScreenHierarchySnapshot?
    ): List<AutomationCommand> {
        val clean = instruction.trim()
        if (clean.isEmpty()) return emptyList()

        // Try Gemini LLM planner if user configured an API key and we have internet
        val geminiKey = SecureVault.getGeminiApiKey(context)
        if (!geminiKey.isNullOrBlank()) {
            val aiPlan = runCatching {
                requestGeminiActionPlan(geminiKey, clean, screenSnapshot)
            }.getOrNull()
            if (!aiPlan.isNullOrEmpty()) return aiPlan
        }

        // Fast, offline, deterministic natural-language parser
        return parseDeterministically(clean, screenSnapshot)
    }

    fun parseDeterministically(
        instruction: String,
        screenSnapshot: ScreenHierarchySnapshot?
    ): List<AutomationCommand> {
        val lower = instruction.trim().lowercase()
        val steps = ArrayList<AutomationCommand>()

        // 1. Settings & Hardware panel intents
        when {
            lower.contains("wifi") || lower.contains("wi-fi") -> {
                val settingCmd = when {
                    lower.contains("turn on") || lower.contains("enable") -> "wifi_on"
                    lower.contains("turn off") || lower.contains("disable") -> "wifi_off"
                    else -> "wifi"
                }
                steps.add(AutomationCommand(AutomationActionType.OPEN_SETTINGS, text = settingCmd))
                return steps
            }
            lower.contains("hotspot") -> {
                val cmd = when {
                    lower.contains("turn on") || lower.contains("enable") -> "hotspot_on"
                    lower.contains("turn off") || lower.contains("disable") -> "hotspot_off"
                    else -> "hotspot"
                }
                steps.add(AutomationCommand(AutomationActionType.OPEN_SETTINGS, text = cmd))
                return steps
            }
            lower.contains("bluetooth") -> {
                steps.add(AutomationCommand(AutomationActionType.OPEN_SETTINGS, text = "bluetooth"))
                return steps
            }
            lower.contains("mobile network") || lower.contains("mobile data") -> {
                steps.add(AutomationCommand(AutomationActionType.OPEN_SETTINGS, text = "mobile_network"))
                return steps
            }
            lower.contains("brightness") -> {
                val num = Regex("(\\d{1,3})").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 60
                steps.add(AutomationCommand(AutomationActionType.OPEN_SETTINGS, text = "brightness:$num"))
                return steps
            }
        }

        // 2. Multi-step: "Open Gmail and compose an email"
        if (lower.contains("gmail") && lower.contains("compose")) {
            steps.add(AutomationCommand(AutomationActionType.LAUNCH_APP, target = ActionTarget(text = "Gmail")))
            steps.add(AutomationCommand(AutomationActionType.WAIT_FOR_ELEMENT, target = ActionTarget(text = "Compose", type = "button"), timeoutMs = 6000L))
            steps.add(AutomationCommand(AutomationActionType.CLICK, target = ActionTarget(text = "Compose", type = "button")))
            return steps
        }

        // 3. "Search for <query>"
        if (lower.startsWith("search for ") || lower.startsWith("search ")) {
            val query = instruction.substringAfter("for ", instruction.substringAfter(" ")).trim()
            if (query.isNotEmpty()) {
                val hasVisibleSearch = screenSnapshot?.nodes?.any {
                    it.isEditable && (it.hintText.contains("search", true) || it.viewId.contains("search", true))
                } == true
                if (!hasVisibleSearch) {
                    steps.add(AutomationCommand(AutomationActionType.LAUNCH_APP, target = ActionTarget(text = "Chrome")))
                    steps.add(AutomationCommand(AutomationActionType.WAIT_FOR_ELEMENT, target = ActionTarget(type = "text_field"), timeoutMs = 6000L))
                }
                steps.add(
                    AutomationCommand(
                        AutomationActionType.TYPE_TEXT,
                        target = ActionTarget(hint = "Search", type = "text_field", index = 0),
                        text = query
                    )
                )
                return steps
            }
        }

        // 4. "Fill this form with my saved information"
        if (lower.contains("fill") && (lower.contains("form") || lower.contains("saved") || lower.contains("info"))) {
            val profile = AppRepository.savedProfileFlow.value
            val editableNodes = screenSnapshot?.nodes?.filter { it.isEditable }.orEmpty()
            editableNodes.forEachIndexed { idx, node ->
                val meta = "${node.hintText} ${node.contentDescription} ${node.viewId} ${node.text}".lowercase()
                val valueToFill = when {
                    meta.contains("email") || meta.contains("mail") -> profile.email
                    meta.contains("phone") || meta.contains("mobile") || meta.contains("number") -> profile.phone
                    meta.contains("city") || meta.contains("location") -> profile.city
                    meta.contains("name") || idx == 0 -> profile.fullName
                    else -> ""
                }
                if (valueToFill.isNotBlank()) {
                    steps.add(
                        AutomationCommand(
                            AutomationActionType.TYPE_TEXT,
                            target = ActionTarget(type = "text_field", index = idx),
                            text = valueToFill
                        )
                    )
                }
            }
            if (steps.isNotEmpty()) return steps
        }

        // 5. "Open <app>" / "Launch <app>"
        val openPrefixes = listOf("open ", "launch ", "start ")
        for (p in openPrefixes) {
            if (lower.startsWith(p)) {
                val app = instruction.substring(p.length).trim().trimEnd('.')
                if (app.isNotEmpty()) {
                    steps.add(AutomationCommand(AutomationActionType.LAUNCH_APP, target = ActionTarget(text = app)))
                    return steps
                }
            }
        }

        // 6. Scroll / Swipe / Global nav
        when {
            lower.contains("scroll down") -> {
                steps.add(AutomationCommand(AutomationActionType.SCROLL, direction = "DOWN"))
                return steps
            }
            lower.contains("scroll up") -> {
                steps.add(AutomationCommand(AutomationActionType.SCROLL, direction = "UP"))
                return steps
            }
            lower.contains("swipe up") -> {
                steps.add(AutomationCommand(AutomationActionType.SWIPE, direction = "UP"))
                return steps
            }
            lower.contains("swipe down") -> {
                steps.add(AutomationCommand(AutomationActionType.SWIPE, direction = "DOWN"))
                return steps
            }
            lower.contains("swipe left") -> {
                steps.add(AutomationCommand(AutomationActionType.SWIPE, direction = "LEFT"))
                return steps
            }
            lower.contains("swipe right") -> {
                steps.add(AutomationCommand(AutomationActionType.SWIPE, direction = "RIGHT"))
                return steps
            }
            lower == "inspect screen" || lower.contains("inspect") -> {
                steps.add(AutomationCommand(AutomationActionType.INSPECT_SCREEN))
                return steps
            }
            lower == "back" || lower == "go back" -> {
                steps.add(AutomationCommand(AutomationActionType.GLOBAL_ACTION, text = "BACK"))
                return steps
            }
            lower == "home" || lower == "go home" -> {
                steps.add(AutomationCommand(AutomationActionType.GLOBAL_ACTION, text = "HOME"))
                return steps
            }
        }

        // 7. "Click the <label> button" / "Tap <label>"
        val clickMatch = Regex("^(?:click|tap|press)\\s+(?:the\\s+)?(.+?)(?:\\s+button)?\\.?$", RegexOption.IGNORE_CASE).find(instruction)
        if (clickMatch != null) {
            val label = clickMatch.groupValues[1].trim()
            val needsConfirm = sensitiveWords.any { label.lowercase().contains(it) }
            steps.add(
                AutomationCommand(
                    action = AutomationActionType.CLICK,
                    target = ActionTarget(text = label, type = "button"),
                    requiresConfirmation = needsConfirm,
                    reason = if (needsConfirm) "Clicking '$label' may submit, send, delete, or pay" else ""
                )
            )
            return steps
        }

        // 8. "Enter <val> in the first/second field" or "Type <val>"
        val enterMatch = Regex("^(?:enter|type|input)\\s+(.+?)(?:\\s+in\\s+(?:the\\s+)?(first|second|third|\\d+)(?:\\s+field)?)?\\.?$", RegexOption.IGNORE_CASE)
            .find(instruction)
        if (enterMatch != null) {
            val value = enterMatch.groupValues[1].trim()
            val posWord = enterMatch.groupValues[2].lowercase()
            val idx = when (posWord) {
                "first", "1" -> 0
                "second", "2" -> 1
                "third", "3" -> 2
                else -> posWord.toIntOrNull()?.minus(1)?.coerceAtLeast(0) ?: 0
            }
            steps.add(
                AutomationCommand(
                    action = AutomationActionType.TYPE_TEXT,
                    target = ActionTarget(type = "text_field", index = idx),
                    text = value
                )
            )
            return steps
        }

        if (lower.contains("clear text") || lower.contains("clear field")) {
            steps.add(AutomationCommand(AutomationActionType.CLEAR_TEXT, target = ActionTarget(type = "text_field", index = 0)))
        }

        return steps
    }

    fun parseJsonPlan(jsonString: String): List<AutomationCommand> {
        val trimmed = jsonString.trim()
        val array = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("steps") ?: JSONArray().put(obj)
        }

        val out = ArrayList<AutomationCommand>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val action = AutomationActionType.fromWire(item.optString("action")) ?: continue
            val tObj = item.optJSONObject("target")
            val target = ActionTarget(
                text = tObj?.optString("text")?.takeIf { it.isNotEmpty() },
                contentDescription = tObj?.optString("contentDescription")?.takeIf { it.isNotEmpty() },
                hint = tObj?.optString("hint")?.takeIf { it.isNotEmpty() },
                viewId = tObj?.optString("viewId")?.takeIf { it.isNotEmpty() },
                type = tObj?.optString("type")?.takeIf { it.isNotEmpty() },
                index = if (tObj != null && tObj.has("index")) tObj.optInt("index") else null,
                x = if (tObj != null && tObj.has("x")) tObj.optDouble("x").toFloat() else null,
                y = if (tObj != null && tObj.has("y")) tObj.optDouble("y").toFloat() else null
            )
            val textVal = item.optString("text").takeIf { it.isNotEmpty() }
            val labelLower = "${target.text.orEmpty()} ${textVal.orEmpty()}".lowercase()
            val confirm = item.optBoolean("requiresConfirmation", false) ||
                (action == AutomationActionType.CLICK && sensitiveWords.any { labelLower.contains(it) })

            out.add(
                AutomationCommand(
                    action = action,
                    target = target,
                    text = textVal,
                    append = item.optBoolean("append", false),
                    direction = item.optString("direction").takeIf { it.isNotEmpty() },
                    desiredChecked = if (item.has("desiredChecked")) item.optBoolean("desiredChecked") else null,
                    timeoutMs = item.optLong("timeoutMs", 5000L).coerceIn(500L, 15_000L),
                    requiresConfirmation = confirm,
                    reason = item.optString("reason")
                )
            )
        }
        return out
    }

    private suspend fun requestGeminiActionPlan(
        apiKey: String,
        instruction: String,
        screenSnapshot: ScreenHierarchySnapshot?
    ): List<AutomationCommand> = withContext(Dispatchers.IO) {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }

        val uiContext = screenSnapshot?.toJsonString(pretty = false)?.take(6000) ?: "{}"
        val prompt = """
            Convert the user instruction into a JSON array of Android UI automation steps.
            Allowed actions: click, tap, swipe, long_press, type_text, clear_text, scroll, launch_app, inspect_screen, wait_for_element, toggle_switch, open_settings, global_action.
            Never output code. Set requiresConfirmation=true for sending, submitting, deleting, or payments.
            Current Screen JSON: $uiContext
            User Instruction: $instruction
            Return ONLY a JSON array.
        """.trimIndent()

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt))
                    )
                )
            )
        }

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
            it.write(payload.toString())
            it.flush()
        }

        if (conn.responseCode !in 200..299) {
            return@withContext emptyList()
        }

        val responseBody = conn.inputStream.bufferedReader().use(BufferedReader::readText)
        val rawText = JSONObject(responseBody)
            .optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            .orEmpty()

        val cleanedJson = rawText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        parseJsonPlan(cleanedJson)
    }
}
