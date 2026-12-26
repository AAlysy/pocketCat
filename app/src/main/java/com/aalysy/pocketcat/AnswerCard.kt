package com.aalysy.pocketcat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * La réponse du chat : l'essentiel d'abord (résultat en grand, une ou deux phrases),
 * le reste derrière « Voir les détails », les sources en pastilles.
 */
class AnswerCard(
    private val c: Context,
    private val a: Answer,
    private val catName: String,
    private val face: Sprites.Frame,
    private val collar: Int,
    private val maxBodyPx: Int,
    private val actions: Actions,
) {
    interface Actions {
        fun close()
        fun open(url: String)
        fun again()
        fun copy()
        fun retry(): (() -> Unit)?
    }

    private val st = Verdicts.style(a.verdict)
    private val soft = blend(st.color, 0.10f)

    fun build(): View {
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, c.dp(14))
            background = c.rounded(Color.WHITE, 26)
            elevation = c.dp(6).toFloat()
        }
        box.addView(header())
        box.addView(MaxHeightScrollView(c, maxBodyPx).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(c.dp(18))
            addView(body())
        })
        if (a.sources.isNotEmpty()) box.addView(sources())
        box.addView(buttons())
        return box
    }

    private fun header() = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(c.dp(16), c.dp(14), c.dp(12), c.dp(4))
        addView(FaceView(c, face, collar, soft), LinearLayout.LayoutParams(c.dp(44), c.dp(44)))
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(10), 0, 0, 0)
            addView(line(catName, 13f, MUTED))
            addView(line(if (a.verdict == "ERREUR" || st.emoji.isEmpty()) st.label else "${st.emoji} ${st.label}", 15f, st.color, bold = true))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(c).apply {
            text = "✕"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(MUTED)
            background = c.rounded(Color.parseColor("#F3F2F7"), 18)
            contentDescription = "Fermer"
            setOnClickListener { actions.close() }
        }, LinearLayout.LayoutParams(c.dp(36), c.dp(36)))
    }

    private fun body() = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(18), c.dp(6), c.dp(18), c.dp(8))
        if (a.key.isNotBlank()) addView(line(a.key, 27f, st.color, bold = true).apply { setLineSpacing(0f, 1f) })
        if (a.title.isNotBlank()) addView(line(a.title, if (a.key.isBlank()) 19f else 16f, INK, bold = true))
        if (a.text.isNotBlank()) addView(line(a.text, 15.5f, BODY).apply { setPadding(0, c.dp(6), 0, 0); setLineSpacing(0f, 1.2f) })
        if (a.clues.isEmpty()) return@apply

        // Une alerte montre tout de suite quoi faire ; ailleurs les détails restent repliés.
        val urgent = a.mood == "panique" || a.mood == "inquiet"
        val list = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            a.clues.forEach { clue ->
                addView(line(clue, 14f, BODY).apply {
                    setPadding(c.dp(12), c.dp(9), c.dp(12), c.dp(9))
                    background = c.rounded(soft, 14)
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.dp(7) })
            }
            visibility = if (urgent) View.VISIBLE else View.GONE
        }
        if (!urgent) addView(line("Voir les détails  ▾", 14f, st.color, bold = true).apply {
            setPadding(0, c.dp(10), c.dp(12), c.dp(4))
            setOnClickListener {
                val show = list.visibility != View.VISIBLE
                list.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Masquer les détails  ▴" else "Voir les détails  ▾"
            }
        })
        addView(list)
    }

    private fun sources() = HorizontalScrollView(c).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(c.dp(18), c.dp(4), c.dp(18), c.dp(2))
        addView(LinearLayout(c).apply {
            a.sources.filterNot { isLive(it.second) }.forEach { (title, url) ->
                addView(line("🔗 ${site(url, title)}", 12.5f, MUTED, bold = true).apply {
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = c.dp(180)
                    setPadding(c.dp(11), c.dp(7), c.dp(11), c.dp(7))
                    background = c.rounded(Color.parseColor("#F3F2F7"), 15)
                    contentDescription = "Source : $title"
                    setOnClickListener { actions.open(url) }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = c.dp(6) })
            }
        })
    }

    private fun buttons() = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(18), c.dp(8), c.dp(18), 0)
        a.sources.firstOrNull { isLive(it.second) }?.let { (_, url) ->
            addView(c.chip("✈️ Voir les prix en direct", st.color, Color.WHITE) { actions.open(url) }.apply { tall() },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = c.dp(8) })
        }
        addView(LinearLayout(c).apply {
            val retry = actions.retry()
            addView(
                if (retry != null) c.chip("↻ Réessayer", ACCENT, Color.WHITE) { retry() }.apply { tall() }
                else c.chip("💬 Autre question") { actions.again() }.apply { tall() },
                LinearLayout.LayoutParams(0, -2, 1f)
            )
            addView(c.chip("Copier", Color.parseColor("#F3F2F7"), BODY) { actions.copy() }.apply { tall() },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        })
    }

    private fun TextView.tall() { setPadding(c.dp(16), c.dp(12), c.dp(16), c.dp(12)); textSize = 14.5f }

    private fun line(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun isLive(url: String) = url.startsWith("https://www.google.com/travel/flights")
    private fun site(url: String, title: String) = Uri.parse(url).host?.removePrefix("www.") ?: title
    private fun blend(color: Int, f: Float): Int {
        fun mix(v: Int) = (255 + (v - 255) * f).toInt()
        return Color.rgb(mix(Color.red(color)), mix(Color.green(color)), mix(Color.blue(color)))
    }

    private companion object {
        val INK = Color.parseColor("#1E1B2E")
        val BODY = Color.parseColor("#3F3B52")
        val MUTED = Color.parseColor("#6B6880")
        val ACCENT = Color.parseColor("#7C3AED")
    }
}

/** La tête du chat dans une pastille ronde, avec la tenue et l'humeur du moment. */
private class FaceView(c: Context, private val f: Sprites.Frame, collar: Int, private val bg: Int) : View(c) {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val cp = Paint(p).apply { colorFilter = PorterDuffColorFilter(collar, PorterDuff.Mode.SRC_IN) }
    private val src = f.body.let { b ->                       // carré centré sur la tête, en haut du sprite
        val s = (minOf(b.width, b.height) * 0.72f).toInt()
        Rect((b.width - s) / 2, 0, (b.width + s) / 2, s)
    }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height)
        }
        clipToOutline = true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(bg)
        val d = RectF(0f, height * 0.06f, width.toFloat(), height * 1.06f)
        canvas.drawBitmap(f.body, src, d, p)
        f.collar?.let { canvas.drawBitmap(it, src, d, cp) }
    }
}

/** La pointe de la bulle, vers le chat. */
class TailView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        path.reset()
        path.moveTo(0f, 0f); path.lineTo(w, 0f)
        path.quadTo(w * 0.62f, h * 0.35f, w / 2f, h)
        path.quadTo(w * 0.38f, h * 0.35f, 0f, 0f)
        canvas.drawPath(path, p)
    }
}
