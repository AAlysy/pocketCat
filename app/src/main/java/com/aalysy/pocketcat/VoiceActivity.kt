package com.aalysy.pocketcat

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Bouton 🎙️ : ouvre la dictée du téléphone, puis passe la phrase au chat.
 * C'est l'appli de dictée qui écoute : PocketCat n'a pas besoin de la permission micro.
 */
class VoiceActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Demande à ${Prefs(this).catName}…")
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ) }.onFailure {
            Toast.makeText(this, "Pas de dictée vocale sur ce téléphone : écris ta demande.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Deprecated("API Activity simple, sans dépendance AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (requestCode == REQ && resultCode == RESULT_OK && !said.isNullOrBlank() && CatService.isRunning) {
            startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_ASK).putExtra(CatService.EXTRA_TEXT, said))
        }
        finish()
    }

    private companion object { const val REQ = 11 }
}
