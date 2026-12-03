package com.aalysy.pocketcat

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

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

        val a = ScamCheck.analyze(text)
        listener(IncomingMessage(appName, sender, text, a.reasons, a.score))
    }

    companion object {
        val KNOWN_MESSAGING = setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.whatsapp",
            "com.facebook.orca", "org.telegram.messenger", "com.instagram.android", "com.snapchat.android",
            "org.thoughtcrime.securesms",
        )
    }
}
