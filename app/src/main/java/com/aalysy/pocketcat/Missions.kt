package com.aalysy.pocketcat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.sin

/**
 * Une mission = une demande où le chat part chercher quelque chose, dans une tenue dédiée.
 * Pour une nouvelle tenue : ajouter la planche dans tools/cut_costume.py, puis une entrée ici.
 */
enum class Costume(val prefix: String) {
    DETECTIVE("detective");

    fun frame(row: String, i: Int) = "${prefix}_${row}_$i"
}

object Missions {
    private val WAKE = Regex("^\\s*(hey|he|ey|ok|dis)[ ,]+(pixel|\\p{L}+)?[ ,!.:]*", RegexOption.IGNORE_CASE)
    private val SEARCH = Regex(
        "^(s'il te plait |stp )?(peux[- ]tu |tu peux |va(s)? |allez )?(me |m'|nous )?" +
            "(trouve|cherche|recherche|deniche|compare)[sr]?\\b"
    )
    private val CHEAPEST = Regex("\\b(meilleure?s?|moins chere?s?) (prix|billets?|vols?|offres?|hotels?)\\b|\\bbillets? d'avion\\b")

    /** « Hey Pixel, trouve-moi… » → « trouve-moi… » (seulement si le nom suit, pour ne rien couper d'autre). */
    fun stripWake(q: String, catName: String): String {
        val m = WAKE.find(q) ?: return q.trim()
        val said = plain(m.value)
        return if (said.contains(plain(catName)) || said.contains("pixel")) q.substring(m.range.last + 1).trim() else q.trim()
    }

    /** « Cherche si c'est vrai » reste une vérification classique, pas une mission. */
    private val CHECK = Regex("\\b(vrai|vraie|faux|fausse|arnaque|fake)\\b")

    /** Décidé sur le téléphone, sans appel IA : la demande est-elle une recherche à faire ? */
    fun costumeFor(q: String): Costume? {
        val p = plain(q)
        if (CHECK.containsMatchIn(p)) return null
        return if (SEARCH.containsMatchIn(p) || CHEAPEST.containsMatchIn(p)) Costume.DETECTIVE else null
    }

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}"), "").replace('’', '\'').trim()
}

/** La magie : nuage de fumée, puis monocle qui flotte pendant que le chat est parti. */
@SuppressLint("ViewConstructor")
class MagicView(context: Context, private val k: Float) : View(context) {
    private val smoke = load("smoke")
    private val monocle = load("monocle")
    val side = (smoke.maxOf { it.width } * k).toInt()

    /** 0..3 = image du nuage, -1 = pas de fumée */
    var smokeFrame = -1
    var searching = false
    var clock = 0L

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CatView.MOOD_CALM }
    private val dst = RectF()

    private fun load(name: String): List<Bitmap> = (0..3).map { i ->
        context.assets.open("sprites/magic/${name}_$i.png").use { BitmapFactory.decodeStream(it)!! }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(side, side)

    override fun onDraw(canvas: Canvas) {
        val c = side / 2f
        if (searching) {
            val t = clock / 1000.0
            val m = monocle[SWING[((clock / 330) % SWING.size).toInt()]]
            val cx = c + sin(t * 2.2).toFloat() * 45f * k
            val cy = c - 30f * k + sin(t * 4).toFloat() * 12f * k
            draw(canvas, m, cx, cy)
            for (j in 0..2) {
                val r = (4f + 3f * max(0.0, sin(t * 5 - j * 0.9)).toFloat()) * k
                canvas.drawCircle(c + (j - 1) * 24f * k, c + 118f * k, r, dots)
            }
        }
        if (smokeFrame in 0..3) draw(canvas, smoke[smokeFrame], c, c)
    }

    private fun draw(canvas: Canvas, b: Bitmap, cx: Float, cy: Float) {
        val w = b.width * k / 2
        val h = b.height * k / 2
        dst.set(cx - w, cy - h, cx + w, cy + h)
        canvas.drawBitmap(b, null, dst, paint)
    }

    private companion object {
        val SWING = intArrayOf(0, 1, 0, 3, 0, 2)
    }
}
