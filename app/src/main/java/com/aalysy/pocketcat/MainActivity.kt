package com.aalysy.pocketcat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Écran d'accueil : le chat, son état, une grande action, les vérifications rapides,
 * une checklist qui ne montre que ce qui reste à faire, et les réglages repliés.
 * Construit en code : pas de dépendance AndroidX.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())

    // héros
    private lateinit var heroCatBody: ImageView
    private lateinit var heroCatCollar: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSubtitle: TextView
    private lateinit var heroDot: View
    private lateinit var mainButton: TextView
    private lateinit var secondaryButton: TextView

    // checklist
    private lateinit var checklistCard: LinearLayout
    private lateinit var checklistItems: LinearLayout
    private lateinit var checklistTitle: TextView

    // réglages
    private lateinit var keyAnthropic: EditText
    private lateinit var keyMistral: EditText
    private lateinit var modelAnthropic: EditText
    private lateinit var modelMistral: EditText
    private lateinit var webSearch: CheckBox
    private lateinit var name: EditText
    private lateinit var alerts: CheckBox
    private lateinit var claudeBox: LinearLayout
    private lateinit var mistralBox: LinearLayout
    private val providerChips = mutableMapOf<String, TextView>()
    private val skinViews = mutableMapOf<String, FrameLayout>()
    private var provider = Prefs.PROVIDER_ANTHROPIC
    private var skin = "grey"
    private var size = 96

    private val watcherComponent by lazy { ComponentName(packageName, "com.aalysy.pocketcat.MessageWatcher") }
    private val hasWatcher by lazy { runCatching { packageManager.getServiceInfo(watcherComponent, 0) }.isSuccess }
    private val isXiaomi get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        skin = prefs.skin
        size = prefs.size
        provider = prefs.provider
        setContentView(buildUi())
        lightSystemBars()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    // ================================================================== UI

    private fun buildUi(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        column.addView(hero())
        column.addView(quickActions())
        column.addView(voiceCard())
        column.addView(wallpaperCard())
        tilesCard = tilesCard()
        column.addView(tilesCard)
        contactsCard = contactsCard()
        column.addView(contactsCard)
        column.addView(checklist())
        column.addView(brainSettings())
        column.addView(catSettings())
        if (hasWatcher) column.addView(alertSettings())
        column.addView(text(
            "🔒 Ton écran et tes messages ne sont envoyés à l'IA que quand tu poses une question. " +
                "Les vérifications rapides se font sur ton téléphone. Les liens ne sont jamais ouverts.",
            12f, color = MUTED
        ).apply { setPadding(dp(6), dp(18), dp(6), 0); gravity = Gravity.CENTER })

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#EDE4FF"), Color.parseColor("#FAF7FF"), Color.parseColor("#FFFFFF"))
            )
            addView(column)
        }
        // Android 15+ dessine sous les barres système : on respecte leurs marges
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                i.top to i.bottom
            } else {
                @Suppress("DEPRECATION") (insets.systemWindowInsetTop to insets.systemWindowInsetBottom)
            }
            v.setPadding(0, top, 0, bottom)
            insets
        }
        return scroll
    }

    /** Le chat, son état et LA grande action. */
    private fun hero(): View {
        val card = card().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(20), dp(18), dp(20), dp(20)) }
        val catBox = FrameLayout(this)
        heroCatBody = ImageView(this).apply { adjustViewBounds = true }
        heroCatCollar = ImageView(this).apply { adjustViewBounds = true }
        catBox.addView(heroCatBody, FrameLayout.LayoutParams(dp(132), dp(136)))
        catBox.addView(heroCatCollar, FrameLayout.LayoutParams(dp(132), dp(136)))
        card.addView(catBox, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val statusRow = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
        heroDot = View(this)
        statusRow.addView(heroDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        heroTitle = text("", 22f, bold = true, color = INK)
        statusRow.addView(heroTitle)
        card.addView(statusRow)
        heroSubtitle = text("", 14f, color = MUTED).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(4), dp(8), dp(14)) }
        card.addView(heroSubtitle)

        mainButton = bigButton("") { onMainButton() }
        card.addView(mainButton, LinearLayout.LayoutParams(-1, dp(54)))
        secondaryButton = flatButton("") { onSecondaryButton() }
        card.addView(secondaryButton, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        return card
    }

    private lateinit var voiceText: TextView
    private lateinit var voiceButton: TextView

    /** « Hey Pixel » : le micro n'est demandé que si on l'active ici. */
    private fun voiceCard(): View {
        val row = card().apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        row.addView(text("🎙️", 24f))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        col.addView(text("« Hey Pixel »", 16f, bold = true, color = INK))
        voiceText = text("", 12.5f, color = MUTED)
        col.addView(voiceText)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        voiceButton = chip("", ACCENT, Color.WHITE) { toggleVoice() }
        row.addView(voiceButton, LinearLayout.LayoutParams(-2, -2))
        return wrap(row)
    }

    private lateinit var dragonSliders: LinearLayout

    /** Vers la droite : plus bas, ou plus grand. Visible en revenant à l'écran d'accueil. */
    private fun slider(name: String, min: Int, max: Int, value: Int, onChange: (Int) -> Unit) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
            addView(text(name, 13f, color = MUTED), LinearLayout.LayoutParams(dp(64), -2))
            addView(SeekBar(this@MainActivity).apply {
                this.max = max - min
                progress = value - min
                contentDescription = "$name du dragon"
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onChange(min + p) }
                    override fun onStartTrackingTouch(sb: SeekBar) = Unit
                    override fun onStopTrackingTouch(sb: SeekBar) = Unit
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }

    private lateinit var wallpaperText: TextView
    private lateinit var wallpaperButton: TextView

    private fun wallpaperCard(): View {
        val row = card().apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.dragon_thumb)
            background = rounded(Color.BLACK, 16); clipToOutline = true
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        col.addView(text("Le dragon du volcan", 16f, bold = true, color = INK))
        wallpaperText = text("", 12.5f, color = MUTED)
        col.addView(wallpaperText)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        wallpaperButton = chip("Installer", ACCENT, Color.WHITE) {
            if (dragonSet()) { Power.dragon(this, !prefs.dragonOn); renderVoice() }
            else runCatching { startActivity(DragonWallpaper.chooser(this)) }.onFailure {
                Toast.makeText(this, "Ouvre Réglages → Fond d'écran → Fonds animés → Le dragon du volcan", Toast.LENGTH_LONG).show()
            }
        }
        row.addView(wallpaperButton, LinearLayout.LayoutParams(-2, -2))

        dragonSliders = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dragonSliders.addView(slider("Hauteur", -80, 60, prefs.dragonHeight) { prefs.dragonHeight = it })
        dragonSliders.addView(slider("Taille", 65, 125, prefs.dragonSize) { prefs.dragonSize = it })
        dragonSliders.addView(flatButton("Retirer ce fond d'écran") { confirmRemove() },
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.background = null; row.elevation = 0f; row.setPadding(0, 0, 0, 0)
        val outer = card()
        box.addView(row); box.addView(dragonSliders)
        outer.addView(box)
        return wrap(outer)
    }

    private fun dragonSet() = runCatching { DragonWallpaper.isSet(this) }.getOrDefault(false)

    private fun confirmRemove() {
        AlertDialog.Builder(this)
            .setTitle("Retirer le dragon du volcan ?")
            .setMessage("Ton téléphone reprend son fond d'écran d'origine. Android ne me laisse pas retrouver la photo que tu avais avant : tu pourras la remettre dans les réglages.")
            .setPositiveButton("Retirer") { _, _ -> Power.removeWallpaper(this); main.postDelayed({ renderVoice() }, 2000) }
            .setNegativeButton("Garder", null)
            .show()
    }

    private lateinit var tilesCard: View

    /** Affichée tant que les deux boutons ne sont pas dans les réglages rapides. */
    private fun tilesCard(): View {
        val row = card().apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        row.addView(text("⏻", 24f, color = INK))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        col.addView(text("Éteindre en un geste", 16f, bold = true, color = INK))
        col.addView(text("Deux boutons, Chat et Dragon, dans le volet du haut de ton téléphone.", 12.5f, color = MUTED))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(chip("Ajouter", ACCENT, Color.WHITE) { addTiles() }, LinearLayout.LayoutParams(-2, -2))
        return wrap(row)
    }

    private fun addTiles() {
        val help = { Toast.makeText(this, "Ouvre le volet du haut → Modifier → fais glisser « Chat » et « Dragon »", Toast.LENGTH_LONG).show() }
        if (Build.VERSION.SDK_INT < 33) { help(); return }
        val bar = getSystemService(StatusBarManager::class.java)
        fun ask(tile: Class<*>, label: Int, icon: Int, then: (Int) -> Unit) {
            runCatching {
                bar.requestAddTileService(ComponentName(this, tile), getString(label), Icon.createWithResource(this, icon), mainExecutor) { then(it) }
            }.onFailure { help() }
        }
        fun failed(r: Int) = r >= 1000                         // codes d'erreur : la marque ne propose pas la demande
        ask(CatTile::class.java, R.string.tile_cat, R.drawable.ic_stat_cat) { a ->
            if (failed(a)) help()
            else ask(DragonTile::class.java, R.string.tile_dragon, R.drawable.ic_stat_dragon) { b -> if (failed(b)) help() else renderVoice() }
        }
    }

    private lateinit var contactsCard: View

    /** Affichée seulement tant que les contacts ne sont pas autorisés. */
    private fun contactsCard(): View {
        val row = card().apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        row.addView(text("💬", 24f))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        col.addView(text("Messages WhatsApp", 16f, bold = true, color = INK))
        col.addView(text("« Envoie un message à Awa ». Tes contacts restent sur le téléphone.", 12.5f, color = MUTED))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(chip("Autoriser", ACCENT, Color.WHITE) {
            if (contactsAsked && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
                Toast.makeText(this, "Autorisations → Contacts → Autoriser", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } else { contactsAsked = true; requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS) }
        }, LinearLayout.LayoutParams(-2, -2))
        return wrap(row)
    }

    private var contactsAsked = false

    private fun toggleVoice() {
        if (voiceOn()) { prefs.wakeWord = false; applyVoice(); return }
        prefs.wakeWord = true
        if (Mic.allowed(this)) { applyVoice(); return }
        if (micAsked && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // refusé définitivement : Android n'affiche plus la demande
            Toast.makeText(this, "Autorisations → Microphone → Autoriser", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } else { micAsked = true; requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC) }
    }

    private var micAsked = false
    private fun voiceOn() = prefs.wakeWord && Mic.allowed(this)

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQ_MIC) applyVoice()
        if (code == REQ_CONTACTS) renderVoice()
    }

    private fun applyVoice() {
        renderVoice()
        if (CatService.isRunning) startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_VOICE))
    }

    private fun renderVoice() {
        val dragon = dragonSet()
        val awake = prefs.dragonOn
        wallpaperText.text = if (dragon && !awake) "Dragon éteint : il ne reste que le paysage, qui suit l'heure."
        else if (dragon) "Il vit sur ton écran d'accueil. Touche-le pour lui parler, double-tape pour écrire."
        else "Un fond d'écran vivant qui t'écoute et part en mission."
        wallpaperButton.text = if (!dragon) "Installer" else if (awake) "Éteindre" else "Rallumer"
        wallpaperButton.background = rounded(if (dragon && awake) Color.parseColor("#64748B") else ACCENT, 18)
        tilesCard.visibility = if (prefs.catTile && prefs.dragonTile) View.GONE else View.VISIBLE
        dragonSliders.visibility = if (dragon) View.VISIBLE else View.GONE
        contactsCard.visibility = if (WhatsApp.contactsAllowed(this)) View.GONE else View.VISIBLE
        val on = voiceOn()
        voiceText.text = if (on) "Dis « Hey Pixel », attends son « Oui ? », puis parle. Écoute sur le téléphone, écran allumé seulement."
        else "Appelle-le à la voix, sans toucher l'écran."
        voiceButton.text = if (on) "Désactiver" else "Activer"
        voiceButton.background = rounded(if (on) Color.parseColor("#64748B") else ACCENT, 18)
    }

    private fun quickActions(): View {
        val row = LinearLayout(this).apply { setPadding(0, dp(12), 0, 0) }
        row.addView(actionTile("🔍", "Vérifier un message", "Sans toucher au lien") { showCheckDialog() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        row.addView(actionTile("📤", "Depuis une appli", "Partager → PocketCat") { showShareHelp() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
        return row
    }

    private fun checklist(): View {
        checklistCard = card()
        checklistTitle = text("", 16f, bold = true, color = INK)
        checklistCard.addView(checklistTitle)
        checklistItems = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        checklistCard.addView(checklistItems)
        return wrap(checklistCard)
    }

    private fun brainSettings(): View {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val seg = LinearLayout(this).apply { background = rounded(Color.parseColor("#F3EEFF"), 14); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        listOf(Prefs.PROVIDER_ANTHROPIC to "Claude · recommandé", Prefs.PROVIDER_MISTRAL to "Mistral").forEach { (id, label) ->
            val c = text(label, 14f, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { provider = id; renderProvider() }
            }
            providerChips[id] = c
            seg.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(seg)

        claudeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        claudeBox.addView(label("Clé API Anthropic (console.anthropic.com)"))
        keyAnthropic = field(prefs.anthropicKey, secret = true, hint = "sk-ant-…")
        claudeBox.addView(keyAnthropic)
        claudeBox.addView(label("Modèle"))
        modelAnthropic = field(prefs.anthropicModel)
        claudeBox.addView(modelAnthropic)
        webSearch = CheckBox(this).apply { text = "Recherche web pour vérifier les infos"; isChecked = prefs.webSearch; setTextColor(INK) }
        claudeBox.addView(webSearch)
        body.addView(claudeBox)

        mistralBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mistralBox.addView(label("Clé API Mistral (console.mistral.ai)"))
        keyMistral = field(prefs.mistralKey, secret = true)
        mistralBox.addView(keyMistral)
        mistralBox.addView(label("Modèle (avec vision)"))
        modelMistral = field(prefs.mistralModel)
        mistralBox.addView(modelMistral)
        mistralBox.addView(text("Sans recherche web : le chat dira « incertain » pour les actus récentes.", 12f, color = MUTED))
        body.addView(mistralBox)
        renderProvider()
        return section("🧠", "Cerveau (IA)", body, expanded = !prefs.hasKey())
    }

    private fun catSettings(): View {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(label("Nom"))
        name = field(prefs.catName)
        body.addView(name)
        body.addView(label("Pelage"))
        val skins = LinearLayout(this).apply { setPadding(0, dp(4), 0, 0) }
        Prefs.SKINS.forEach { s ->
            val box = FrameLayout(this).apply {
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener { skin = s; renderSkins(); renderHeroCat() }
            }
            val img = ImageView(this).apply { adjustViewBounds = true }
            runCatching { assets.open("sprites/$s/sit.png").use { img.setImageBitmap(BitmapFactory.decodeStream(it)) } }
            box.addView(img, FrameLayout.LayoutParams(-1, dp(52)))
            skinViews[s] = box
            skins.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        }
        body.addView(skins)
        renderSkins()

        val sizeLabel = label("")
        fun showSize() { sizeLabel.text = "Taille : ${if (size < 85) "petit" else if (size < 120) "moyen" else "grand"}" }
        showSize()
        body.addView(sizeLabel)
        body.addView(SeekBar(this).apply {
            max = 160 - 64
            progress = size - 64
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { size = 64 + p; showSize() }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = applyLive()
            })
        })
        if (prefs.bestScore > 0 || prefs.bestDodges > 0) body.addView(text(
            "🏆 Records : attrape-moi ${prefs.bestScore} · souris ${prefs.bestDodges} esquives", 13f, color = MUTED
        ).apply { setPadding(0, dp(8), 0, 0) })
        return section("🐱", "Mon chat", body, expanded = false)
    }

    private fun alertSettings(): View {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(text(
            "Le chat saute quand un SMS ou un message arrive et te prévient si ça ressemble à une arnaque. " +
                "L'analyse se fait sur le téléphone ; rien n'est envoyé à l'IA sans ton accord.", 13f, color = MUTED
        ))
        alerts = CheckBox(this).apply { text = "Réagir aux messages reçus"; isChecked = prefs.messageAlerts; setTextColor(INK) }
        body.addView(alerts)
        return section("📩", "Alertes messages", body, expanded = false)
    }

    // ================================================================== état

    private fun refresh() {
        val running = CatService.catOut
        renderHeroCat()
        heroTitle.text = if (running) "${prefs.catName} veille sur toi" else "${prefs.catName} fait la sieste"
        heroDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (running) Color.parseColor("#22C55E") else Color.parseColor("#CBD5E1"))
        }
        heroSubtitle.text = if (running) "Touche le chat sur ton écran pour lui demander « c'est vrai ? », « c'est une arnaque ? »"
        else "Réveille-le : il se pose sur ton écran et vérifie ce que tu vois, les messages et les liens."
        mainButton.text = if (running) "Ranger ${prefs.catName}" else "▶  Réveiller ${prefs.catName}"
        mainButton.background = rounded(if (running) Color.parseColor("#64748B") else ACCENT, 18)
        secondaryButton.text = if (running) "Relancer avec la lecture d'écran" else "Sans lecture d'écran"
        renderVoice()
        renderChecklist()
    }

    private fun renderHeroCat() {
        val running = CatService.catOut
        val frame = if (running) "happy" else "sleep"
        runCatching { assets.open("sprites/$skin/$frame.png").use { heroCatBody.setImageBitmap(BitmapFactory.decodeStream(it)) } }
        runCatching {
            assets.open("sprites/$skin/${frame}_collar.png").use { heroCatCollar.setImageBitmap(BitmapFactory.decodeStream(it)) }
            heroCatCollar.setColorFilter(if (running) CatView.MOOD_HAPPY else CatView.MOOD_CALM, PorterDuff.Mode.SRC_IN)
        }
    }

    private class Todo(val title: String, val detail: String, val action: String, val tip: Boolean = false, val onClick: () -> Unit)

    private fun renderChecklist() {
        val overlay = Settings.canDrawOverlays(this)
        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val key = prefs.hasKey()
        val listener = hasWatcher && getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(watcherComponent)

        val todos = mutableListOf<Todo>()
        if (!overlay) todos += Todo(
            "Laisser ${prefs.catName} se poser sur l'écran", if (isXiaomi)
                "Active « Superposition » et « Fenêtres pop-up en arrière-plan »." else "Autorisation « Affichage par-dessus les autres applis ».",
            "Autoriser"
        ) { openOverlaySettings() }
        if (!key) todos += Todo("Donner un cerveau à ${prefs.catName}", "Colle une clé API Claude ou Mistral dans « Cerveau (IA) ».", "Où ?") {
            Toast.makeText(this, "Section « Cerveau (IA) » plus bas 👇", Toast.LENGTH_SHORT).show()
        }
        if (!notif) todos += Todo("Notifications", "Pour voir quand le chat est actif.", "Autoriser") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        if (hasWatcher && !listener) todos += Todo("Alertes SMS anti-arnaque", "Accès aux notifications.", "Autoriser") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (isXiaomi && overlay) todos += Todo(
            "Conseil Xiaomi", "Batterie > « Aucune restriction » pour PocketCat, sinon le système range le chat.", "Réglages", tip = true
        ) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }

        val blocking = todos.count { !it.tip }
        checklistCard.visibility = if (todos.isEmpty()) View.GONE else View.VISIBLE
        checklistTitle.text = if (blocking == 0) "✨ Tout est prêt"
        else "Encore $blocking étape${if (blocking > 1) "s" else ""} avant que ${prefs.catName} soit prêt"
        checklistItems.removeAllViews()
        todos.forEach { t ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
            val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            txt.addView(text(t.title, 15f, bold = true, color = INK))
            txt.addView(text(t.detail, 13f, color = MUTED))
            row.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(chip(t.action, Color.parseColor("#EDE4FF"), ACCENT_DARK) { t.onClick() },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            checklistItems.addView(row)
        }
    }

    private fun renderProvider() {
        providerChips.forEach { (id, v) ->
            val on = id == provider
            v.background = if (on) rounded(Color.WHITE, 11) else null
            v.elevation = if (on) dp(1).toFloat() else 0f
            v.setTextColor(if (on) ACCENT_DARK else MUTED)
        }
        claudeBox.visibility = if (provider == Prefs.PROVIDER_ANTHROPIC) View.VISIBLE else View.GONE
        mistralBox.visibility = if (provider == Prefs.PROVIDER_MISTRAL) View.VISIBLE else View.GONE
    }

    private fun renderSkins() {
        skinViews.forEach { (s, v) ->
            v.background = if (s == skin) rounded(Color.parseColor("#F3EEFF"), 14, ACCENT) else rounded(Color.TRANSPARENT, 14)
        }
    }

    // ================================================================== actions

    private fun onMainButton() {
        if (CatService.catOut) {
            startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_STOP))
            main.postDelayed({ refresh() }, 400)
        } else launch(withScreen = true)
    }

    private fun onSecondaryButton() = launch(withScreen = CatService.catOut)

    private fun showCheckDialog() {
        save()
        startActivity(Intent(this, ShareActivity::class.java))
    }

    private fun showShareHelp() {
        AlertDialog.Builder(this)
            .setTitle("Vérifier depuis n'importe quelle appli")
            .setMessage(
                "📸 Le plus sûr : ne touche pas au message. Ouvre-le, fais une capture d'écran (marche + volume bas), " +
                    "puis Partager → « Vérifier avec PocketCat ». ${prefs.catName} lit la capture sur ton téléphone.\n\n" +
                    "🐱 Si le chat est sur ton écran avec la lecture d'écran : touche-le → « Arnaque ? ».\n\n" +
                    "📩 Un mail ou un texte : sélectionne-le → ⋮ → « Vérifier avec PocketCat ».\n\n" +
                    "Les liens ne sont jamais ouverts : seule leur adresse est analysée."
            )
            .setPositiveButton("Compris", null)
            .show()
    }

    // ================================================================== sauvegarde et lancement

    private fun save() {
        if (!::name.isInitialized) return
        prefs.provider = provider
        prefs.anthropicKey = keyAnthropic.text.toString()
        prefs.anthropicModel = modelAnthropic.text.toString()
        prefs.mistralKey = keyMistral.text.toString()
        prefs.mistralModel = modelMistral.text.toString()
        prefs.webSearch = webSearch.isChecked
        prefs.catName = name.text.toString()
        prefs.skin = skin
        prefs.size = size
        if (::alerts.isInitialized) prefs.messageAlerts = alerts.isChecked
    }

    /** Applique pelage / taille au chat déjà lancé. */
    private fun applyLive() {
        save()
        if (CatService.isRunning) startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_RELOAD))
    }

    private fun launch(withScreen: Boolean) {
        save()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Autorise d'abord l'affichage par-dessus les applis", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        if (!prefs.hasKey()) Toast.makeText(this, "Pense à donner une clé IA au chat pour qu'il puisse répondre", Toast.LENGTH_LONG).show()
        if (CatService.isRunning) startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_RELOAD))
        if (!withScreen) { startCat(0, null); return }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val consent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())   // écran entier, pas une seule app
        else mpm.createScreenCaptureIntent()
        @Suppress("DEPRECATION")
        startActivityForResult(consent, REQ_CAPTURE)
    }

    @Deprecated("API Activity de base, suffisante ici")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) startCat(resultCode, data)
        else {
            Toast.makeText(this, "Sans partage d'écran, le chat ne pourra pas voir ce que tu regardes", Toast.LENGTH_LONG).show()
            startCat(0, null)
        }
    }

    private fun startCat(resultCode: Int, data: Intent?) {
        val i = Intent(this, CatService::class.java)
        if (data != null) i.putExtra(CatService.EXTRA_RESULT_CODE, resultCode).putExtra(CatService.EXTRA_DATA, data)
        startForegroundService(i)
        moveTaskToBack(true)   // on laisse la place au chat
    }

    /** Sur Xiaomi, l'écran standard ouvre la liste de toutes les applis : on vise directement la page de PocketCat. */
    private fun openOverlaySettings() {
        if (isXiaomi) {
            val miui = Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", packageName)
            if (runCatching { startActivity(miui) }.isSuccess) return
        }
        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    private fun lightSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(flags, flags)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    // ================================================================== briques UI

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = rounded(Color.WHITE, 24)
        elevation = dp(2).toFloat()
    }

    private fun wrap(v: View) = FrameLayout(this).apply {
        setPadding(0, dp(12), 0, 0)
        clipToPadding = false
        addView(v)
    }

    /** Carte repliable. */
    private fun section(icon: String, title: String, body: LinearLayout, expanded: Boolean): View {
        val c = card()
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(icon, 18f).apply { setPadding(0, 0, dp(10), 0) })
        head.addView(text(title, 16f, bold = true, color = INK), LinearLayout.LayoutParams(0, -2, 1f))
        val arrow = text(if (expanded) "▾" else "▸", 18f, color = MUTED)
        head.addView(arrow)
        body.visibility = if (expanded) View.VISIBLE else View.GONE
        body.setPadding(0, dp(10), 0, 0)
        head.setOnClickListener {
            val show = body.visibility != View.VISIBLE
            body.visibility = if (show) View.VISIBLE else View.GONE
            arrow.text = if (show) "▾" else "▸"
        }
        c.addView(head)
        c.addView(body)
        return wrap(c)
    }

    private fun actionTile(icon: String, title: String, sub: String, onClick: () -> Unit) = card().apply {
        setPadding(dp(14), dp(14), dp(14), dp(14))
        isClickable = true
        setOnClickListener { onClick() }
        addView(text(icon, 24f))
        addView(text(title, 15f, bold = true, color = INK).apply { setPadding(0, dp(6), 0, 0) })
        addView(text(sub, 12.5f, color = MUTED))
    }

    private fun bigButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = rounded(ACCENT, 18)
        elevation = dp(3).toFloat()
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun flatButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(ACCENT_DARK)
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = INK) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setLineSpacing(0f, 1.1f)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun label(s: String) = text(s, 13f, color = MUTED).apply { setPadding(dp(2), dp(12), 0, dp(4)) }

    private fun field(value: String, secret: Boolean = false, hint: String? = null) = EditText(this).apply {
        setText(value)
        setSingleLine(true)
        textSize = 15f
        setTextColor(INK)
        if (hint != null) this.hint = hint
        background = rounded(Color.parseColor("#F6F4FA"), 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    companion object {
        private const val REQ_CAPTURE = 7
        private const val REQ_MIC = 8
        private const val REQ_CONTACTS = 9
        private val ACCENT = Color.parseColor("#7C3AED")
        private val ACCENT_DARK = Color.parseColor("#5B21B6")
        private val INK = Color.parseColor("#1E1B2E")
        private val MUTED = Color.parseColor("#6B6880")
    }
}
