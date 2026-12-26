package com.aalysy.pocketcat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

/** Message à préparer : [to] = nom dit par l'utilisateur (vide si absent), [text] = message prêt à envoyer. */
data class Outgoing(val to: String, val text: String)

data class Contact(val name: String, val number: String, val pkg: String)

/**
 * « Envoie un message WhatsApp à Maman : j'arrive ».
 * Le chat rédige, retrouve le contact sur le téléphone et ouvre la conversation avec le texte déjà écrit.
 * C'est toujours l'utilisateur qui appuie sur Envoyer dans WhatsApp : WhatsApp n'offre aucun envoi
 * automatique officiel depuis un compte personnel, et les moteurs non officiels font bannir le numéro.
 */
object WhatsApp {
    const val APP = "com.whatsapp"
    const val BUSINESS = "com.whatsapp.w4b"

    private val START = "^(?:s'il te plait |stp )?(?:peux[- ]tu |tu peux |va |vas )?"
    private val APP_NAME = "what'?s? ?app"
    private val REQUEST = Regex(
        START + "(?:(?:envoie|envoies|envoyer|ecris|ecrire|prepare|redige)\\b.*(?:\\bmessage|\\bmsg\\b|$APP_NAME)|(?:dis|dire|ecris|ecrire) a (?!moi\\b))"
    )
    private val SMS = Regex("\\b(sms|texto)s?\\b")

    fun isRequest(q: String): Boolean {
        val p = Missions.plain(q)
        return REQUEST.containsMatchIn(p) && !SMS.containsMatchIn(p)
    }

    /** Sans IA (pas de clé, pas de réseau) : « … à NOM : TEXTE », « … à NOM pour lui dire que TEXTE ». */
    fun parseLocally(q: String): Outgoing {
        val m = Regex(
            "(?:^|\\s)[àa]\\s+(.+?)\\s*(?::|,|\\b(?:pour lui dire|et dis[- ]lui|dis[- ]lui|disant|que|qu')(?:\\s+(?:que\\s+|qu')?)?)\\s*(.+)$",
            RegexOption.IGNORE_CASE
        ).find(q) ?: return Outgoing(
            Regex("(?:^|\\s)[àa]\\s+(.+)$", RegexOption.IGNORE_CASE).find(q)?.groupValues?.get(1).orEmpty().cleanName(), ""
        )
        return Outgoing(m.groupValues[1].cleanName(), m.groupValues[2].trim().replaceFirstChar { it.uppercase() })
    }

    private fun String.cleanName() =
        replace(Regex("\\s*(sur|par|via)\\s+what'?s? ?app.*$", RegexOption.IGNORE_CASE), "").trim(' ', '.', '!', '?')

    fun contactsAllowed(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun installed(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    // ------------------------------------------------------------ contacts (jamais envoyés à l'IA)

    /** Meilleurs contacts pour ce nom. Plusieurs résultats = à l'utilisateur de choisir. Hors thread principal. */
    fun find(c: Context, name: String): List<Contact> {
        val wanted = Missions.plain(name)
        if (wanted.isEmpty() || !contactsAllowed(c)) return emptyList()
        // WhatsApp inscrit ses comptes dans les contacts, avec le numéro international exact
        val all = profiles(c, "vnd.android.cursor.item/vnd.com.whatsapp.profile", APP) +
            profiles(c, "vnd.android.cursor.item/vnd.com.whatsapp.w4b.profile", BUSINESS) + phones(c)
        val unique = all.filter { installed(c, it.pkg) }.distinctBy { it.number }
        val scored = unique.map { it to score(wanted, Missions.plain(it.name)) }.filter { it.second > 0 }
        val best = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == best }.map { it.first }.sortedBy { it.name.length }.take(5)
    }

    @SuppressLint("Range")
    private fun profiles(c: Context, mime: String, pkg: String): List<Contact> = runCatching {
        c.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.DATA1),
            "${ContactsContract.Data.MIMETYPE} = ?", arrayOf(mime), null
        )?.use { cur ->
            buildList {
                while (cur.moveToNext()) {
                    val n = cur.getString(0) ?: continue
                    val jid = cur.getString(1) ?: continue
                    if (jid.contains("@") && !jid.endsWith("@s.whatsapp.net")) continue     // groupes, identifiants masqués
                    val num = jid.substringBefore("@").filter { it.isDigit() }
                    if (num.length in 8..15) add(Contact(n, num, pkg))
                }
            }
        }
    }.getOrNull().orEmpty()

    private fun phones(c: Context): List<Contact> = runCatching {
        val country = c.getSystemService(TelephonyManager::class.java)?.simCountryIso?.uppercase().orEmpty().ifEmpty { "FR" }
        val pkg = if (installed(c, APP)) APP else BUSINESS
        val p = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        c.contentResolver.query(p, arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
        ), null, null, null)?.use { cur ->
            buildList {
                while (cur.moveToNext()) {
                    val n = cur.getString(0) ?: continue
                    // numéro local ambigu : on l'écarte plutôt que d'écrire à un inconnu
                    val e164 = cur.getString(2) ?: PhoneNumberUtils.formatNumberToE164(cur.getString(1) ?: continue, country) ?: continue
                    add(Contact(n, e164.filter { it.isDigit() }, pkg))
                }
            }
        }
    }.getOrNull().orEmpty()

    /** 4 = nom exact, 3 = tous les mots, 2 = début de mot, 1 = presque pareil (erreur de dictée). */
    private fun score(wanted: String, name: String): Int {
        val simple = name.replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex(" +"), " ").trim()
        if (simple.isEmpty()) return 0
        if (simple == wanted) return 4
        val w = wanted.split(" ").filter { it !in SMALL }
        val n = simple.split(" ")
        if (w.isEmpty()) return 0
        if (w.all { it in n }) return 3
        if (w.all { a -> a.length >= 3 && n.any { it.startsWith(a) } }) return 2
        if (w.all { a -> a.length >= 4 && n.any { near(a, it) <= if (a.length >= 7) 2 else 1 } }) return 1
        return 0
    }

    private val SMALL = setOf("mon", "ma", "mes", "le", "la")

    private fun near(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.length + 1)
            cur[0] = i + 1
            for (j in b.indices) cur[j + 1] = min(min(cur[j], prev[j + 1]) + 1, prev[j] + if (a[i] == b[j]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    // ------------------------------------------------------------ ouverture

    fun chat(contact: Contact, text: String): Intent = Intent(
        Intent.ACTION_VIEW, Uri.parse("https://wa.me/${contact.number}?text=${Uri.encode(text)}")
    ).setPackage(contact.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Contact inconnu : WhatsApp affiche sa propre liste, le texte est déjà prêt. */
    fun pick(c: Context, text: String): Intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
        .setPackage(if (installed(c, APP)) APP else BUSINESS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Relecture avant d'ouvrir WhatsApp : à qui, quel texte. */
class MessageCard(
    private val c: Context,
    private val catName: String,
    private val face: Sprites.Frame,
    private val collar: Int,
    private val message: Outgoing,
    private val contacts: List<Contact>,
    private val note: String?,
    private val onSend: (Contact) -> Unit,
    private val onPick: () -> Unit,
    private val onClose: () -> Unit,
) {
    fun build(): View = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(c.dp(16), c.dp(14), c.dp(16), c.dp(14))
        background = c.rounded(Color.WHITE, 26)
        elevation = c.dp(6).toFloat()

        addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(FaceView(c, face, collar, SOFT), LinearLayout.LayoutParams(c.dp(44), c.dp(44)))
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(c.dp(10), 0, 0, 0)
                addView(line("$catName · WhatsApp", 13f, MUTED))
                addView(line(
                    when {
                        contacts.size == 1 -> "À ${contacts[0].name}"
                        contacts.size > 1 -> "À quel « ${message.to} » ?"
                        else -> "Message prêt"
                    }, 17f, INK, bold = true
                ))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(c).apply {
                text = "✕"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(MUTED)
                background = c.rounded(Color.parseColor("#F3F2F7"), 18)
                contentDescription = "Annuler"
                setOnClickListener { onClose() }
            }, LinearLayout.LayoutParams(c.dp(36), c.dp(36)))
        })

        addView(MaxHeightScrollView(c, c.dp(200)).apply {
            addView(line(message.text, 16f, INK).apply {
                setPadding(c.dp(14), c.dp(11), c.dp(14), c.dp(11))
                setLineSpacing(0f, 1.15f)
                background = c.rounded(SOFT, 16)
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.dp(12) })
        if (note != null) addView(line(note, 13f, MUTED).apply { setPadding(c.dp(2), c.dp(8), 0, 0) })

        contacts.forEach { ct ->
            val label = if (contacts.size == 1) "Ouvrir dans WhatsApp" else "${ct.name}  ·  …${ct.number.takeLast(4)}"
            button(label + if (ct.pkg == WhatsApp.BUSINESS) " Business" else "", GREEN, Color.WHITE) { onSend(ct) }
        }
        if (contacts.size != 1) button(
            if (contacts.isEmpty()) "Choisir le contact dans WhatsApp" else "Quelqu'un d'autre",
            if (contacts.isEmpty()) GREEN else Color.parseColor("#F3F2F7"), if (contacts.isEmpty()) Color.WHITE else INK
        ) { onPick() }
        addView(line("Tu relis et tu appuies sur Envoyer dans WhatsApp.", 12f, MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, c.dp(9), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun LinearLayout.button(label: String, fill: Int, fg: Int, onClick: () -> Unit) =
        addView(c.chip(label, fill, fg) { onClick() }.apply {
            textSize = 15f; setPadding(c.dp(16), c.dp(13), c.dp(16), c.dp(13))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.dp(8) })

    private fun line(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private companion object {
        val INK = Color.parseColor("#1E1B2E")
        val MUTED = Color.parseColor("#6B6880")
        val SOFT = Color.parseColor("#E7F6EC")
        val GREEN = Color.parseColor("#15803D")       // vert assez foncé pour lire le texte blanc
    }
}
