package com.pulsereply.autoresponder.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.model.AutoReplyRule
import com.pulsereply.autoresponder.model.MatchType
import com.pulsereply.autoresponder.model.SupportedApp

class RulesPage(
    context: Context,
    private val onEditRule: (AutoReplyRule?) -> Unit
) : FrameLayout(context) {

    private enum class FilterKind(val label: String) {
        ALL("All"),
        WA("WhatsApp"),
        IG("Instagram"),
        GMAIL("Gmail"),
        SPECIAL("Welcome / Catch-All")
    }

    private var activeFilter = FilterKind.ALL
    private var allRules: List<AutoReplyRule> = emptyList()
    private val adapter = RuleCardAdapter(
        onToggle = { rule, checked -> AppRepository.toggleRuleEnabled(rule.id, checked) },
        onClick = { rule -> onEditRule(rule) }
    )

    private val emptyHint: TextView

    init {
        val container = UiKit.column(context)

        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 10), UiKit.dp(context, 16), UiKit.dp(context, 4))
        }
        val chipGroup = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = UiKit.dp(context, 8)
        }
        FilterKind.entries.forEach { kind ->
            val chip = UiKit.filterChip(context, kind.label, checked = kind == FilterKind.ALL).apply {
                setOnClickListener {
                    activeFilter = kind
                    applyFilter()
                }
            }
            chipGroup.addView(chip)
        }
        chipScroll.addView(chipGroup)
        container.addView(chipScroll)

        emptyHint = UiKit.body(context, "No rules match this filter yet. Tap + Add Rule.", UiKit.TEXT_MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(UiKit.dp(context, 24), UiKit.dp(context, 48), UiKit.dp(context, 24), UiKit.dp(context, 24))
            visibility = View.GONE
        }
        container.addView(emptyHint)

        val recycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@RulesPage.adapter
            clipToPadding = false
            setPadding(UiKit.dp(context, 16), UiKit.dp(context, 8), UiKit.dp(context, 16), UiKit.dp(context, 96))
            itemAnimator?.apply {
                addDuration = 160
                removeDuration = 140
                changeDuration = 140
            }
        }
        container.addView(
            recycler,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val fab = ExtendedFloatingActionButton(context).apply {
            text = "Add Rule"
            setIconResource(android.R.drawable.ic_input_add)
            setTextColor(0xFF042217.toInt())
            iconTint = android.content.res.ColorStateList.valueOf(0xFF042217.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(UiKit.ACCENT_ACTIVE)
            setOnClickListener {
                UiKit.springPop(this)
                onEditRule(null)
            }
        }
        addView(
            fab,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                marginEnd = UiKit.dp(context, 16)
                bottomMargin = UiKit.dp(context, 16)
            }
        )
    }

    fun render(rules: List<AutoReplyRule>) {
        allRules = rules
        applyFilter()
    }

    private fun applyFilter() {
        val filtered = when (activeFilter) {
            FilterKind.ALL -> allRules
            FilterKind.WA -> allRules.filter {
                it.targetPackages.contains(SupportedApp.WHATSAPP.packageName) ||
                    it.targetPackages.contains(SupportedApp.WHATSAPP_BUSINESS.packageName)
            }
            FilterKind.IG -> allRules.filter { it.targetPackages.contains(SupportedApp.INSTAGRAM.packageName) }
            FilterKind.GMAIL -> allRules.filter { it.targetPackages.contains(SupportedApp.GMAIL.packageName) }
            FilterKind.SPECIAL -> allRules.filter {
                it.matchType == MatchType.WELCOME || it.matchType == MatchType.ALL_FALLBACK
            }
        }
        emptyHint.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(filtered)
    }

    private class RuleCardAdapter(
        private val onToggle: (AutoReplyRule, Boolean) -> Unit,
        private val onClick: (AutoReplyRule) -> Unit
    ) : ListAdapter<AutoReplyRule, RuleCardAdapter.Holder>(DiffCallback) {

        object DiffCallback : DiffUtil.ItemCallback<AutoReplyRule>() {
            override fun areItemsTheSame(oldItem: AutoReplyRule, newItem: AutoReplyRule) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: AutoReplyRule, newItem: AutoReplyRule) = oldItem == newItem
        }

        class Holder(
            val card: com.google.android.material.card.MaterialCardView,
            val title: TextView,
            val matchPill: TextView,
            val triggerLine: TextView,
            val replyPreview: TextView,
            val metaLine: TextView,
            val toggle: com.google.android.material.materialswitch.MaterialSwitch
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = UiKit.card(ctx)
            val col = UiKit.column(ctx, padH = 16, padV = 14)

            val top = UiKit.row(ctx)
            val title = UiKit.heading(ctx, "", sizeSp = 16f).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val matchPill = UiKit.pillBadge(ctx, "", UiKit.ACCENT_INFO_DIM, UiKit.ACCENT_INFO)
            val toggle = UiKit.switchControl(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = UiKit.dp(ctx, 8) }
            }
            top.addView(title)
            top.addView(matchPill)
            top.addView(toggle)

            val triggerLine = UiKit.body(ctx, "", UiKit.ACCENT_ACTIVE, sizeSp = 12.5f).apply {
                setPadding(0, UiKit.dp(ctx, 8), 0, UiKit.dp(ctx, 4))
            }
            val replyPreview = UiKit.body(ctx, "", UiKit.TEXT_PRIMARY, sizeSp = 13.5f).apply {
                maxLines = 2
            }
            val metaLine = UiKit.body(ctx, "", UiKit.TEXT_MUTED, sizeSp = 11.5f).apply {
                setPadding(0, UiKit.dp(ctx, 8), 0, 0)
            }

            col.addView(top)
            col.addView(triggerLine)
            col.addView(replyPreview)
            col.addView(metaLine)
            card.addView(col)
            return Holder(card, title, matchPill, triggerLine, replyPreview, metaLine, toggle)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = getItem(position)
            holder.title.text = item.name
            holder.matchPill.text = item.matchType.label
            holder.triggerLine.text = when (item.matchType) {
                MatchType.WELCOME -> "Trigger: New / returning contact (${item.welcomeResetHours}h reset)"
                MatchType.ALL_FALLBACK -> "Trigger: Any unmatched message"
                else -> "Trigger: ${item.pattern.ifBlank { "(empty)" }}"
            }
            holder.replyPreview.text = "Reply: ${item.replyTemplate}"
            val apps = item.targetPackages.mapNotNull { SupportedApp.fromPackage(it)?.shortTag }.joinToString(" · ")
            holder.metaLine.text = "$apps  •  ${item.chatScope.label}  •  ${item.contactScope.label}"

            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = item.enabled
            holder.toggle.setOnCheckedChangeListener { _, checked -> onToggle(item, checked) }
            holder.card.alpha = if (item.enabled) 1f else 0.62f
            holder.card.setOnClickListener { onClick(item) }
        }
    }
}
