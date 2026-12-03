package com.aalysy.pocketcat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Frames du chat. Échelle commune : le chat assis fait ~227 px de haut dans une image 279 x 287.
 * Les frames d'origine (KubeCat) font 279 x 287 ; les nouvelles (Gemini, découpées par
 * tools/cut_sheets.py) sont recadrées au plus juste, avec 9 px de marge côté support.
 * Chaque frame a un calque « collar » (masque blanc) recoloré selon l'humeur.
 */
class Sprites(private val context: Context, val skin: String) {

    enum class Anchor {
        FLOOR, WALL, CEILING;

        companion object {
            fun fromSurface(s: Any): Anchor = valueOf(s.toString())
        }
    }

    class Frame(val body: Bitmap, val collar: Bitmap?)

    private val cache = HashMap<String, Frame>()
    var maxW = W
        private set
    var maxH = H
        private set

    fun get(name: String): Frame = cache.getOrPut(name) { load("sprites/$skin", name) }

    private fun load(dir: String, name: String): Frame {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val body = context.assets.open("$dir/$name.png").use { BitmapFactory.decodeStream(it, null, opts)!! }
        val collar = runCatching {
            context.assets.open("$dir/${name}_collar.png").use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
        maxW = maxOf(maxW, body.width)
        maxH = maxOf(maxH, body.height)
        return Frame(body, collar)
    }

    /** Précharge tout pour éviter les saccades, et connaître la plus grande frame. */
    fun preload() = ALL.forEach { get(it) }

    companion object {
        const val W = 279
        const val H = 287
        val WALK = (0..5).map { "walk_$it" }
        val RUN = (0..5).map { "run_$it" }
        val CLIMB = (0..3).map { "climb_$it" }
        val ALL = WALK + RUN + CLIMB + listOf(
            // KubeCat
            "sit", "blink", "sleep", "stretch", "worried", "panic", "confused",
            "happy", "grabbed", "landing", "inspect", "present",
            // murs et plafond
            "cling_0", "cling_1", "cling_panic_0", "cling_panic_1",
            "hang_0", "hang_1", "hang_2", "hang_panic", "hang_one_0", "hang_one_1",
            // sauts et secousses
            "jump_crouch", "jump_up", "jump_air", "jump_fall", "puff", "puff_dizzy", "dizzy_stars", "flat_claws",
            // chasse à la souris
            "hunt_0", "hunt_1", "pounce", "pounce_land", "caught", "missed", "sulk", "dash",
        )

        fun anchorOf(name: String): Anchor = when {
            name.startsWith("cling") || name.startsWith("climb") -> Anchor.WALL
            name.startsWith("hang") -> Anchor.CEILING
            else -> Anchor.FLOOR
        }
    }
}

/** Frames de la souris (sans collier ni pelage). */
class MouseSprites(context: Context) {
    private val frames: Map<String, Bitmap> = NAMES.associateWith { n ->
        context.assets.open("sprites/mouse/$n.png").use { BitmapFactory.decodeStream(it)!! }
    }

    fun get(name: String): Bitmap = frames[name] ?: frames.getValue("look")
    val maxW = frames.values.maxOf { it.width }
    val maxH = frames.values.maxOf { it.height }

    companion object {
        val RUN = (0..3).map { "run_$it" }
        val NAMES = RUN + listOf("look", "tease", "scared", "dizzy")
    }
}
