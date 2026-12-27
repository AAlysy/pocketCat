package com.aalysy.pocketcat

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/** Éteindre et rallumer le chat et le dragon : mêmes gestes depuis l'app, le panneau, la notification et les tuiles. */
object Power {
    fun catOff(c: Context) { c.stopService(Intent(c, CatService::class.java)) }

    /** Ouvre la fenêtre transparente : Android n'accorde le micro qu'à un service lancé depuis une fenêtre visible. */
    fun wakeCat(c: Context): Intent = Intent(c, TalkActivity::class.java)
        .putExtra(TalkActivity.EXTRA_QUIET, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Le décor reste (et suit l'heure), le dragon s'en va. Le fond d'écran se met à jour tout seul (Prefs). */
    fun dragon(c: Context, on: Boolean) {
        Prefs(c).dragonOn = on
        World.onPower?.invoke()
    }

    /** Rend le fond d'écran d'origine du téléphone. L'écran de verrouillage n'est touché que si le dragon y est aussi. */
    fun removeWallpaper(context: Context) {
        val c = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        thread {
            val wm = WallpaperManager.getInstance(c)
            runCatching {
                val ours = ComponentName(c, DragonWallpaper::class.java)
                val lockToo = wm.getWallpaperId(WallpaperManager.FLAG_LOCK) < 0 ||
                    (Build.VERSION.SDK_INT >= 34 && wm.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.component == ours)
                wm.clear(if (lockToo) WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK else WallpaperManager.FLAG_SYSTEM)
            }
            // certaines marques ignorent la demande : on ouvre alors le choix du fond d'écran
            main.postDelayed({
                World.onPower?.invoke()
                if (DragonWallpaper.isSet(c)) runCatching {
                    c.startActivity(Intent(Intent.ACTION_SET_WALLPAPER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }, 1800)
        }
    }
}
