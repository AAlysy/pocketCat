package com.aalysy.pocketcat

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import android.widget.TextView

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun Context.rounded(fill: Int, radiusDp: Number, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

/** Petit bouton « pilule ». */
fun Context.chip(label: String, fill: Int = Color.parseColor("#F3E8FF"), fg: Int = Color.parseColor("#6B21A8"), onClick: (View) -> Unit): TextView =
    TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(fg)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = rounded(fill, 18)
        isClickable = true
        setOnClickListener(onClick)
    }

/** ScrollView avec hauteur maximale (pour la bulle de réponse). */
class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
    }
}

object Verdicts {
    data class Style(val label: String, val color: Int, val emoji: String)

    fun style(verdict: String): Style = when (verdict) {
        "VRAI" -> Style("Vrai", Color.parseColor("#16A34A"), "✅")
        "FAUX" -> Style("Faux", Color.parseColor("#DC2626"), "❌")
        "TROMPEUR" -> Style("Trompeur", Color.parseColor("#EA580C"), "⚠️")
        "ARNAQUE" -> Style("Arnaque", Color.parseColor("#B91C1C"), "🚨")
        "PUB" -> Style("Pub déguisée", Color.parseColor("#7C3AED"), "💸")
        "SATIRE" -> Style("Satire / humour", Color.parseColor("#0891B2"), "😂")
        "IA" -> Style("Généré par IA", Color.parseColor("#DB2777"), "🤖")
        "INCERTAIN" -> Style("Incertain", Color.parseColor("#6B7280"), "🤔")
        "SUSPECT" -> Style("Suspect", Color.parseColor("#DC2626"), "🚨")
        "TROUVE" -> Style("Trouvé", Color.parseColor("#7C3AED"), "🕵️")
        "RIEN" -> Style("Rien trouvé", Color.parseColor("#6B7280"), "🕵️")
        "ERREUR" -> Style("Oups", Color.parseColor("#6B7280"), "😿")
        else -> Style("Info", Color.parseColor("#2563EB"), "💡")
    }
}
