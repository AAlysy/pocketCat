package com.aalysy.pocketcat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast

/**
 * Fenêtre transparente ouverte en touchant le dragon : l'écran d'accueil reste visible dessous.
 * Android n'accorde le micro à un service que s'il est lancé depuis une fenêtre visible : c'est son seul rôle.
 * Elle demande le micro la première fois, lance l'écoute, puis se ferme.
 */
class TalkActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var asked = false
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        asked = savedInstanceState?.getBoolean("asked") ?: false
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("asked", asked)
    }

    override fun onResume() {
        super.onResume()
        if (done) return
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Autorise d'abord l'affichage par-dessus les applis", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        val quiet = intent.getBooleanExtra(EXTRA_QUIET, false)          // réveiller le chat, sans se mettre à écouter
        if (!quiet && !Mic.allowed(this) && !asked) {
            asked = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return                                          // onResume revient après la réponse
        }
        done = true
        startForegroundService(Intent(this, CatService::class.java).apply { if (!quiet) action = CatService.ACTION_TALK })
        // rester visible le temps que le service obtienne le micro
        main.postDelayed({ finish() }, 700)
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object { const val EXTRA_QUIET = "quiet" }
}
