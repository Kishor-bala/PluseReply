package com.pulsereply.autoresponder.ui

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pulsereply.autoresponder.data.AppRepository
import com.pulsereply.autoresponder.engine.EvaluationOutcome
import com.pulsereply.autoresponder.engine.RuleEngine
import com.pulsereply.autoresponder.model.ReplyLogEntry
import com.pulsereply.autoresponder.model.ReplyStatus
import com.pulsereply.autoresponder.model.SupportedApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogsPage(context: Context) : LinearLayout(context) {

    private val adapter = LogAdapter()
    private val emptyView: TextView
    private val simResult: TextView

    init {
        orientation = VERTICAL
        setPadding(UiKit.dp(context, 16), UiKit.dp(context, 12), UiKit.dp(context, 16), 0)

        // Built-in Live Simulator Card (Test Rules without waiting for real messages)
        val simCard = UiKit.card(context, UiKit.SURFACE_ELEVATED, radiusDp = 20)
        val simCol = UiKit.column(context, padH = 16, padV = 14)
        simCol.addView(UiKit.heading(context, "Rule Test Sandbox", 16f))
        simCol.addView(UiKit.spacer(context, heightDp = 8))

        val topInputs = UiKit.row(context)
        val appSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                SupportedApp.entries.map { it.displayName }
            )
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val groupSwitch = UiKit.switchControl(context).apply {
            text = "Group"
            setTextColor(UiKit.TEXT_SECONDARY)
        }
        topInputs.addView(appSpinner)
        topInputs.addView(groupSwitch)
        simCol.addView(topInputs)

        val senderEt = EditText(context).apply {
            hint = "Sender name (e.g., Alex)"
            setText("Alex")
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
        }
        val msgEt = EditText(context).apply {
            hint = "Incoming message (e.g., hello)"
            setText("hello")
            setTextColor(UiKit.TEXT_PRIMARY)
            setHintTextColor(UiKit.TEXT_MUTED)
        }
        simCol.addView(senderEt)
        simCol.addView(msgEt)

        simResult = UiKit.body(context, "Tap Run Test to verify matching & reply speed.", UiKit.TEXT_MUTED, 12.5f).apply {
            setPadding(0, UiKit.dp(context, 6), 0, UiKit.dp(context, 8))
        }
        simCol.addView(simResult)

        val btnRow = UiKit.row(context)
        val runBtn = UiKit.tonalButton(context, "Run Test").apply {
            layoutParams = LayoutParams(0, UiKit.dp(context, 44), 1f)
            setOnClickListener {
                UiKit.springPop(this)
                val app = SupportedApp.entries[appSpinner.selectedItemPosition]
                val sender = senderEt.text?.toString()?.trim().orEmpty().ifEmpty { "Test User" }
                val text = msgEt.text?.toString()?.trim().orEmpty()
                val isGroup = groupSwitch.isChecked
                val t0 = SystemClock.elapsedRealtimeNanos()
                val outcome = RuleEngine.evaluate(
                    context = context,
                    snapshot = AppRepository.snapshot,
                    packageName = app.packageName,
                    sender = sender,
                    chatName = if (isGroup) "Test Group" else sender,
                    chatKey = "${app.packageName}:$sender".lowercase(),
                    isGroup = isGroup,
                    incomingText = text,
                    nowMs = System.currentTimeMillis(),
                    ignoreMasterSwitch = true,
                    ignoreCooldown = true,
                    markSeenOnWelcome = false
                )
                val elapsedMs = ((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0)
                when (outcome) {
                    is EvaluationOutcome.Matched -> {
                        simResult.setTextColor(UiKit.ACCENT_ACTIVE)
                        simResult.text = "Matched [${outcome.rule.name}] in %.2f ms -> \"%s\"".format(elapsedMs, outcome.replyText)
                        AppRepository.addLog(
                            ReplyLogEntry(
                                packageName = app.packageName,
                                appLabel = app.displayName,
                                sender = sender,
                                chatName = if (isGroup) "Test Group" else sender,
                                isGroup = isGroup,
                                incomingText = text,
                                matchedRuleName = outcome.rule.name,
                                replyText = outcome.replyText,
                                status = ReplyStatus.SIMULATED,
                                latencyMs = elapsedMs.toLong()
                            )
                        )
                    }
                    is EvaluationOutcome.FilteredOut -> {
                        simResult.setTextColor(UiKit.ACCENT_WARN)
                        simResult.text = "Filtered (${outcome.reason}) in %.2f ms".format(elapsedMs)
                    }
                    EvaluationOutcome.NoMatch -> {
                        simResult.setTextColor(UiKit.TEXT_SECONDARY)
                        simResult.text = "No matching rule (%.2f ms)".format(elapsedMs)
                    }
                }
            }
        }
        val clearBtn = UiKit.outlineButton(context, "Clear Logs").apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, UiKit.dp(context, 44)).apply {
                marginStart = UiKit.dp(context, 10)
            }
            setOnClickListener { AppRepository.clearLogs() }
        }
        btnRow.addView(runBtn)
        btnRow.addView(clearBtn)
        simCol.addView(btnRow)
        simCard.addView(simCol)
        addView(simCard)

        addView(UiKit.sectionLabel(context, "Recent Activity"))

        emptyView = UiKit.body(context, "No replies logged yet.", UiKit.TEXT_MUTED).apply {
            setPadding(UiKit.dp(context, 8), UiKit.dp(context, 24), 0, 0)
            visibility = View.GONE
        }
        addView(emptyView)

        val recycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@LogsPage.adapter
            clipToPadding = false
            setPadding(0, 0, 0, UiKit.dp(context, 80))
        }
        addView(recycler, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun render(logs: List<ReplyLogEntry>) {
        emptyView.visibility = if (logs.isEmpty()) View.VISIBLE else View.GONE
        adapter.submitList(logs)
    }

    private class LogAdapter : ListAdapter<ReplyLogEntry, LogAdapter.Holder>(Diff) {

        object Diff : DiffUtil.ItemCallback<ReplyLogEntry>() {
            override fun areItemsTheSame(a: ReplyLogEntry, b: ReplyLogEntry) = a.id == b.id
            override fun areContentsTheSame(a: ReplyLogEntry, b: ReplyLogEntry) = a == b
        }

        class Holder(
            val card: com.google.android.material.card.MaterialCardView,
            val header: TextView,
            val statusBadge: TextView,
            val incoming: TextView,
            val reply: TextView,
            val footer: TextView
        ) : RecyclerView.ViewHolder(card)

        private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = UiKit.card(ctx)
            val col = UiKit.column(ctx, padH = 14, padV = 12)
            val top = UiKit.row(ctx)
            val header = UiKit.body(ctx, "", UiKit.TEXT_PRIMARY, 14f).apply {
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badge = UiKit.pillBadge(ctx, "", UiKit.ACCENT_ACTIVE_DIM, UiKit.ACCENT_ACTIVE)
            top.addView(header)
            top.addView(badge)

            val incoming = UiKit.body(ctx, "", UiKit.TEXT_SECONDARY, 12.5f).apply {
                setPadding(0, UiKit.dp(ctx, 6), 0, UiKit.dp(ctx, 2))
            }
            val reply = UiKit.body(ctx, "", UiKit.ACCENT_ACTIVE, 13f)
            val footer = UiKit.body(ctx, "", UiKit.TEXT_MUTED, 11f).apply {
                setPadding(0, UiKit.dp(ctx, 6), 0, 0)
            }
            col.addView(top)
            col.addView(incoming)
            col.addView(reply)
            col.addView(footer)
            card.addView(col)
            return Holder(card, header, badge, incoming, reply, footer)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = getItem(position)
            val ctx = holder.card.context
            holder.header.text = "${item.appLabel} · ${item.sender}"
            holder.statusBadge.text = item.status.label
            val (bg, fg) = when (item.status) {
                ReplyStatus.SENT -> UiKit.ACCENT_ACTIVE_DIM to UiKit.ACCENT_ACTIVE
                ReplyStatus.SIMULATED -> UiKit.ACCENT_INFO_DIM to UiKit.ACCENT_INFO
                ReplyStatus.NO_REMOTE_INPUT,
                ReplyStatus.SKIPPED_COOLDOWN,
                ReplyStatus.SKIPPED_AMBIGUOUS -> UiKit.ACCENT_WARN_DIM to UiKit.ACCENT_WARN
                else -> UiKit.SURFACE_ELEVATED to UiKit.TEXT_SECONDARY
            }
            holder.statusBadge.background = UiKit.roundedSurface(bg, 99, ctx)
            holder.statusBadge.setTextColor(fg)
            holder.incoming.text = "In: ${item.incomingText}"
            holder.reply.text = item.replyText?.let { "Out: $it" } ?: "Out: (none)"
            val ruleLabel = item.matchedRuleName ?: "No rule"
            val noteSuffix = item.diagnosticNote?.let { " · $it" }.orEmpty()
            holder.footer.text = "$ruleLabel · ${timeFmt.format(Date(item.timestampMs))} · ${item.latencyMs}ms$noteSuffix"
        }
    }
}
