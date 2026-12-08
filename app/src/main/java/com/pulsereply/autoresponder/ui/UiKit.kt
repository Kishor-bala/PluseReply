package com.pulsereply.autoresponder.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * Design-taste & motion tokens for PulseReply.
 * Uses pure tonal dark surfaces, restrained semantic accents, tabular metrics,
 * and hardware-accelerated spring micro-interactions.
 */
object UiKit {
    const val BG_CANVAS = 0xFF0B0F14.toInt()
    const val SURFACE_CARD = 0xFF131922.toInt()
    const val SURFACE_ELEVATED = 0xFF1B2330.toInt()
    const val OUTLINE_HAIRLINE = 0x2694A3B8

    const val ACCENT_ACTIVE = 0xFF10B981.toInt()
    const val ACCENT_ACTIVE_DIM = 0x2410B981
    const val ACCENT_WARN = 0xFFF59E0B.toInt()
    const val ACCENT_WARN_DIM = 0x24F59E0B
    const val ACCENT_INFO = 0xFF38BDF8.toInt()
    const val ACCENT_INFO_DIM = 0x2438BDF8
    const val ACCENT_ERR = 0xFFEF4444.toInt()

    const val TEXT_PRIMARY = 0xFFF1F5F9.toInt()
    const val TEXT_SECONDARY = 0xFF94A3B8.toInt()
    const val TEXT_MUTED = 0xFF64748B.toInt()

    fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    fun roundedSurface(
        fillColor: Int,
        radiusDp: Int,
        ctx: Context,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, radiusDp).toFloat()
        setColor(fillColor)
        if (strokeDp > 0) setStroke(dp(ctx, strokeDp), strokeColor)
    }

    fun card(ctx: Context, fillColor: Int = SURFACE_CARD, radiusDp: Int = 20): MaterialCardView =
        MaterialCardView(ctx).apply {
            setCardBackgroundColor(fillColor)
            radius = dp(ctx, radiusDp).toFloat()
            cardElevation = 0f
            strokeWidth = dp(ctx, 1)
            strokeColor = OUTLINE_HAIRLINE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(ctx, 12)
            }
        }

    fun column(ctx: Context, padH: Int = 0, padV: Int = 0): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (padH > 0 || padV > 0) {
                setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
            }
        }

    fun row(ctx: Context, gravity: Int = Gravity.CENTER_VERTICAL): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            this.gravity = gravity
        }

    fun heading(ctx: Context, title: String, sizeSp: Float = 22f): TextView =
        TextView(ctx).apply {
            text = title
            textSize = sizeSp
            setTextColor(TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = -0.02f
        }

    fun sectionLabel(ctx: Context, label: String): TextView =
        TextView(ctx).apply {
            text = label.uppercase()
            textSize = 11f
            setTextColor(TEXT_MUTED)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 4), dp(ctx, 8))
        }

    fun body(ctx: Context, content: String, color: Int = TEXT_SECONDARY, sizeSp: Float = 13.5f): TextView =
        TextView(ctx).apply {
            text = content
            textSize = sizeSp
            setTextColor(color)
        }

    fun metricValue(ctx: Context, value: String, sizeSp: Float = 24f): TextView =
        TextView(ctx).apply {
            text = value
            textSize = sizeSp
            setTextColor(TEXT_PRIMARY)
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
        }

    fun pillBadge(ctx: Context, label: String, bgColor: Int, fgColor: Int): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 11f
            setTextColor(fgColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = roundedSurface(bgColor, 99, ctx)
            setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4))
        }

    fun tonalButton(ctx: Context, label: String, accentBg: Int = ACCENT_ACTIVE, textFg: Int = 0xFF042217.toInt()): MaterialButton =
        MaterialButton(ctx).apply {
            text = label
            isAllCaps = false
            setTextColor(textFg)
            backgroundTintList = ColorStateList.valueOf(accentBg)
            cornerRadius = dp(ctx, 14)
            minHeight = dp(ctx, 48)
        }

    fun outlineButton(ctx: Context, label: String): MaterialButton =
        MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            isAllCaps = false
            setTextColor(TEXT_PRIMARY)
            strokeColor = ColorStateList.valueOf(0x4094A3B8)
            cornerRadius = dp(ctx, 14)
            minHeight = dp(ctx, 46)
        }

    fun switchControl(ctx: Context): MaterialSwitch =
        MaterialSwitch(ctx).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(TEXT_PRIMARY, TEXT_SECONDARY)
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(ACCENT_ACTIVE, SURFACE_ELEVATED)
            )
        }

    fun filterChip(ctx: Context, label: String, checked: Boolean = false): Chip =
        Chip(ctx).apply {
            text = label
            isCheckable = true
            isChecked = checked
            chipCornerRadius = dp(ctx, 12).toFloat()
            chipStrokeWidth = dp(ctx, 1).toFloat()
            chipStrokeColor = ColorStateList.valueOf(OUTLINE_HAIRLINE)
            chipBackgroundColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(ACCENT_ACTIVE_DIM, SURFACE_ELEVATED)
            )
            setTextColor(
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(ACCENT_ACTIVE, TEXT_SECONDARY)
                )
            )
        }

    fun springPop(view: View) {
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        val spring = SpringForce(1f).apply {
            stiffness = SpringForce.STIFFNESS_MEDIUM
            dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
        }
        SpringAnimation(view, DynamicAnimation.SCALE_X, 1f).setSpring(spring).start()
        SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f).setSpring(spring).start()
    }

    fun fadeSlideIn(view: View) {
        view.alpha = 0f
        view.translationY = dp(view.context, 10).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun spacer(ctx: Context, widthDp: Int = 0, heightDp: Int = 0): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                if (widthDp > 0) dp(ctx, widthDp) else 0,
                if (heightDp > 0) dp(ctx, heightDp) else 0
            )
        }

    fun flexSpacer(ctx: Context): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
}
