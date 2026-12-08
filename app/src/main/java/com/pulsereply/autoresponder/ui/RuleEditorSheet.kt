package com.pulsereply.autoresponder.ui

import android.content.Context
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.model.AutoReplyRule
import com.pulsereply.autoresponder.model.ChatScope
import com.pulsereply.autoresponder.model.ContactScope
import com.pulsereply.autoresponder.model.MatchType
import com.pulsereply.autoresponder.model.SupportedApp

object RuleEditorSheet {

    fun show(
        context: Context,
        existing: AutoReplyRule?,
        onDictateInto: ((onResult: (String) -> Unit) -> Unit)? = null
    ) {
        val dialog = BottomSheetDialog(context)
        val scroll = ScrollView(context).apply {
            setBackgroundColor(UiKit.BG_CANVAS)
            isVerticalScrollBarEnabled = false
        }
        val col = UiKit.column(context, padH = 20, padV = 18)
        scroll.addView(col)

        col.addView(UiKit.heading(context, if (existing == null) "Create Rule" else "Edit Rule", 20f))
        col.addView(UiKit.spacer(context, heightDp = 12))

        val nameInput = labeledInput(context, "Rule Name", existing?.name ?: "")
        col.addView(nameInput.first)

        // Match Type spinner
        col.addView(UiKit.sectionLabel(context, "Match Logic"))
        val matchSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                MatchType.entries.map { "${it.label} — ${it.description}" }
            )
            setSelection(MatchType.entries.indexOf(existing?.matchType ?: MatchType.CONTAINS))
        }
        col.addView(matchSpinner)
        col.addView(UiKit.spacer(context, heightDp = 8))

        val patternInput = labeledInput(
            context,
            "Trigger Keywords / Pattern (comma-separated for Contains)",
            existing?.pattern ?: ""
        )
        col.addView(patternInput.first)

        val caseSwitch = UiKit.switchControl(context).apply {
            text = "Case-sensitive match"
            setTextColor(UiKit.TEXT_SECONDARY)
            isChecked = existing?.caseSensitive ?: false
        }
        col.addView(caseSwitch)
        col.addView(UiKit.spacer(context, heightDp = 8))

        // Reply template + variable quick-insert pills + Voice Dictate
        val replyInput = labeledInput(
            context,
            "Auto-Reply Message (separate random/rotating variants with ||)",
            existing?.replyTemplate ?: "",
            multiLine = true
        )
        col.addView(replyInput.first)

        val varScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val varRow = UiKit.row(context)
        listOf("{name}", "{app}", "{time}", "{chat}", "{message}", " || ").forEach { token ->
            val pill = UiKit.pillBadge(context, token.trim(), UiKit.SURFACE_ELEVATED, UiKit.ACCENT_INFO).apply {
                setOnClickListener {
                    val et = replyInput.second
                    val pos = et.selectionStart.coerceAtLeast(0)
                    et.text?.insert(pos, token)
                }
            }
            varRow.addView(pill)
            varRow.addView(UiKit.spacer(context, widthDp = 6))
        }
        if (onDictateInto != null) {
            val micPill = UiKit.pillBadge(context, "Voice Dictate", UiKit.ACCENT_ACTIVE_DIM, UiKit.ACCENT_ACTIVE).apply {
                setOnClickListener {
                    onDictateInto { spoken ->
                        val et = replyInput.second
                        val current = et.text?.toString().orEmpty()
                        et.setText(if (current.isBlank()) spoken else "$current $spoken")
                    }
                }
            }
            varRow.addView(micPill)
        }
        varScroll.addView(varRow)
        col.addView(varScroll)
        col.addView(UiKit.spacer(context, heightDp = 10))

        // Target Apps
        col.addView(UiKit.sectionLabel(context, "Target Apps"))
        val appChips = ChipGroup(context).apply { chipSpacingHorizontal = UiKit.dp(context, 8) }
        val initialApps = existing?.targetPackages ?: setOf(
            SupportedApp.WHATSAPP.packageName,
            SupportedApp.WHATSAPP_BUSINESS.packageName,
            SupportedApp.INSTAGRAM.packageName,
            SupportedApp.GMAIL.packageName
        )
        SupportedApp.entries.forEach { app ->
            val chip = UiKit.filterChip(context, app.displayName, checked = initialApps.contains(app.packageName)).apply {
                tag = app.packageName
            }
            appChips.addView(chip)
        }
        col.addView(appChips)

        // Chat & Contact Scopes
        col.addView(UiKit.sectionLabel(context, "Who Receives This Reply"))
        val chatSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                ChatScope.entries.map { it.label }
            )
            setSelection(ChatScope.entries.indexOf(existing?.chatScope ?: ChatScope.DIRECT_ONLY))
        }
        col.addView(chatSpinner)
        col.addView(UiKit.spacer(context, heightDp = 6))

        val contactSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                ContactScope.entries.map { it.label }
            )
            setSelection(ContactScope.entries.indexOf(existing?.contactScope ?: ContactScope.EVERYONE))
        }
        col.addView(contactSpinner)
        col.addView(UiKit.spacer(context, heightDp = 8))

        val contactsInput = labeledInput(
            context,
            "Specific Contact / Group Names (comma-separated, for Whitelist/Blacklist)",
            existing?.contactList?.joinToString(", ") ?: ""
        )
        col.addView(contactsInput.first)

        // Timing & Priority Row
        col.addView(UiKit.sectionLabel(context, "Timing & Priority"))
        val timingRow = UiKit.row(context)
        val delayInput = labeledInput(context, "Delay (s)", (existing?.delaySeconds ?: 0).toString(), numeric = true).apply {
            first.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cooldownInput = labeledInput(context, "Cooldown (s)", (existing?.cooldownSeconds ?: 60).toString(), numeric = true).apply {
            first.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
        }
        val priorityInput = labeledInput(context, "Priority", (existing?.priority ?: 10).toString(), numeric = true).apply {
            first.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiKit.dp(context, 8)
            }
        }
        timingRow.addView(delayInput.first)
        timingRow.addView(cooldownInput.first)
        timingRow.addView(priorityInput.first)
        col.addView(timingRow)
        col.addView(UiKit.spacer(context, heightDp = 16))

        // Action Buttons
        val btnRow = UiKit.row(context)
        if (existing != null) {
            val delBtn = UiKit.outlineButton(context, "Delete").apply {
                setTextColor(UiKit.ACCENT_ERR)
                setOnClickListener {
                    AppRepository.deleteRule(existing.id)
                    dialog.dismiss()
                }
            }
            btnRow.addView(delBtn)
            btnRow.addView(UiKit.spacer(context, widthDp = 10))
        }
        val saveBtn = UiKit.tonalButton(context, "Save Rule").apply {
            layoutParams = LinearLayout.LayoutParams(0, UiKit.dp(context, 48), 1f)
            setOnClickListener {
                val chosenApps = HashSet<String>()
                for (i in 0 until appChips.childCount) {
                    val c = appChips.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
                    if (c.isChecked) (c.tag as? String)?.let { chosenApps.add(it) }
                }
                val rule = AutoReplyRule(
                    id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                    name = nameInput.second.text?.toString()?.trim()?.ifEmpty { "Custom Rule" } ?: "Custom Rule",
                    enabled = existing?.enabled ?: true,
                    priority = priorityInput.second.text?.toString()?.toIntOrNull() ?: 10,
                    matchType = MatchType.entries[matchSpinner.selectedItemPosition],
                    pattern = patternInput.second.text?.toString()?.trim().orEmpty(),
                    caseSensitive = caseSwitch.isChecked,
                    replyTemplate = replyInput.second.text?.toString()?.trim().orEmpty(),
                    targetPackages = chosenApps.ifEmpty { setOf(SupportedApp.WHATSAPP.packageName) },
                    chatScope = ChatScope.entries[chatSpinner.selectedItemPosition],
                    contactScope = ContactScope.entries[contactSpinner.selectedItemPosition],
                    contactList = contactsInput.second.text?.toString()
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.toSet() ?: emptySet(),
                    delaySeconds = delayInput.second.text?.toString()?.toIntOrNull()?.coerceIn(0, 30) ?: 0,
                    cooldownSeconds = cooldownInput.second.text?.toString()?.toIntOrNull()?.coerceIn(0, 86400) ?: 60
                )
                AppRepository.upsertRule(rule)
                dialog.dismiss()
            }
        }
        btnRow.addView(saveBtn)
        col.addView(btnRow)
        col.addView(UiKit.spacer(context, heightDp = 12))

        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun labeledInput(
        context: Context,
        hint: String,
        initial: String,
        multiLine: Boolean = false,
        numeric: Boolean = false
    ): Pair<TextInputLayout, EditText> {
        val til = TextInputLayout(context).apply {
            this.hint = hint
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiKit.dp(context, 10)
            }
        }
        val et = TextInputEditText(til.context).apply {
            setText(initial)
            setTextColor(UiKit.TEXT_PRIMARY)
            if (multiLine) {
                minLines = 2
                maxLines = 5
            } else if (numeric) {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
        }
        til.addView(et)
        return til to et
    }
}
