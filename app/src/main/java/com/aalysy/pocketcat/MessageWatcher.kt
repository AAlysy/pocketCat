package com.aalysy.pocketcat

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Message reçu, transmis au chat (même process, pas besoin d'IPC). */
data class IncomingMessage(val app: String, val sender: String, val text: String, val suspicious: List<String>)

object CatBus {
    @Volatile var onMessage: ((IncomingMessage) -> Unit)? = null
}

/**
 * Optionnel (accès aux notifications à activer par l'utilisateur).
 * Le chat bondit quand un message arrive et repère localement les SMS d'arnaque.
 * Rien ne part vers le LLM tant que l'utilisateur ne tape pas « Analyser ».
 */
class MessageWatcher : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val listener = CatBus.onMessage ?: return
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        // On ne garde que les messages (SMS, WhatsApp, Messenger…) et les e-mails
        if (n.category != null && n.category != Notification.CATEGORY_MESSAGE && n.category != Notification.CATEGORY_EMAIL) return
        if (n.category == null && sbn.packageName !in KNOWN_MESSAGING) return

        val extras = n.extras
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (text.isBlank()) return

        val appName = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)

        listener(IncomingMessage(appName, sender, text, ScamHeuristics.check(text)))
    }

    companion object {
        val KNOWN_MESSAGING = setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.whatsapp",
            "com.facebook.orca", "org.telegram.messenger", "com.instagram.android", "com.snapchat.android",
            "org.thoughtcrime.securesms",
        )
    }
}

/** Détection locale, gratuite et instantanée. Le LLM ne sert qu'à confirmer, sur demande. */
object ScamHeuristics {
    private val rules = listOf(
        Regex("colis|livraison|frais de port|r[ée]exp[ée]di", RegexOption.IGNORE_CASE) to "parle d'un colis",
        Regex("amende|antai|contravention|imp[oô]ts|ameli|caf\\b|cpf|vitale", RegexOption.IGNORE_CASE) to "imite une administration",
        Regex("compte (a [ée]t[ée] |est )?(bloqu|suspend|restreint)|activit[ée] inhabituelle", RegexOption.IGNORE_CASE) to "menace de bloquer un compte",
        Regex("urgent|imm[ée]diatement|dernier rappel|sous 24 ?h|avant minuit", RegexOption.IGNORE_CASE) to "met la pression",
        Regex("bit\\.ly|tinyurl|t\\.co/|cutt\\.ly|is\\.gd|rebrand\\.ly", RegexOption.IGNORE_CASE) to "contient un lien raccourci",
        Regex("https?://[^\\s]*\\.(xyz|top|click|info|shop|live|online|icu|cfd|sbs)\\b", RegexOption.IGNORE_CASE) to "lien vers un domaine douteux",
        Regex("code (de )?(v[ée]rification|confirmation|s[ée]curit[ée])|ne le partagez", RegexOption.IGNORE_CASE) to "parle d'un code de sécurité",
        Regex("crypto|bitcoin|investis|rendement garanti|gagn[ée] \\d+ ?(€|euros)", RegexOption.IGNORE_CASE) to "promet de l'argent facile",
        Regex("(maman|papa|mam|pap).{0,40}(nouveau num[ée]ro|t[ée]l[ée]phone cass[ée])", RegexOption.IGNORE_CASE) to "arnaque « nouveau numéro »",
    )

    fun check(text: String): List<String> = rules.filter { it.first.containsMatchIn(text) }.map { it.second }

    /** Un seul indice = pas assez ; un lien + un autre indice = suspect. */
    fun isSuspicious(reasons: List<String>) =
        reasons.size >= 2 || reasons.any { it.contains("lien") || it.contains("code") || it.contains("nouveau numéro") }
}
