package com.aalysy.pocketcat

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Boutons des réglages rapides (le volet du haut) : un toucher éteint ou rallume, depuis n'importe quelle appli. */
abstract class SwitchTile : TileService() {
    protected abstract val on: Boolean

    override fun onStartListening() = show(on)

    protected fun show(active: Boolean) {
        val t = qsTile ?: return
        t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = if (active) "Allumé" else "Éteint"
        t.updateTile()
    }

    protected fun open(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val go = Runnable {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(
                this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            else @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
        if (isLocked) unlockAndRun(go) else go.run()
    }
}

class CatTile : SwitchTile() {
    override val on get() = CatService.catOut
    override fun onTileAdded() { Prefs(this).catTile = true }
    override fun onTileRemoved() { Prefs(this).catTile = false }
    override fun onClick() {
        if (on) { Power.catOff(this); show(false) } else open(Power.wakeCat(this))
    }
}

class DragonTile : SwitchTile() {
    override val on get() = Prefs(this).dragonOn && runCatching { DragonWallpaper.isSet(this) }.getOrDefault(false)
    override fun onTileAdded() { Prefs(this).dragonTile = true }
    override fun onTileRemoved() { Prefs(this).dragonTile = false }
    override fun onClick() {
        if (on) { Power.dragon(this, false); show(false); return }
        Power.dragon(this, true)
        if (runCatching { DragonWallpaper.isSet(this) }.getOrDefault(false)) show(true)
        else open(DragonWallpaper.chooser(this))
    }
}
