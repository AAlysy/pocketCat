package com.aalysy.pocketcat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Frames du chat de KubeCat (279 x 287, regard vers la droite).
 * Chaque frame a un calque « collar » (masque blanc) recoloré selon l'humeur.
 */
class Sprites(private val context: Context, val skin: String) {

    class Frame(val body: Bitmap, val collar: Bitmap?)

    private val cache = HashMap<String, Frame>()

    fun get(name: String): Frame = cache.getOrPut(name) {
        val dir = "sprites/$skin"
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val body = context.assets.open("$dir/$name.png").use { BitmapFactory.decodeStream(it, null, opts)!! }
        val collar = runCatching {
            context.assets.open("$dir/${name}_collar.png").use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
        Frame(body, collar)
    }

    /** Précharge tout pour éviter les saccades au premier affichage. */
    fun preload() = ALL.forEach { get(it) }

    companion object {
        const val W = 279
        const val H = 287
        val WALK = (0..5).map { "walk_$it" }
        val RUN = (0..5).map { "run_$it" }
        val ALL = WALK + RUN + listOf(
            "sit", "blink", "sleep", "stretch", "worried", "panic", "confused",
            "happy", "grabbed", "landing", "inspect", "present"
        )
    }
}
