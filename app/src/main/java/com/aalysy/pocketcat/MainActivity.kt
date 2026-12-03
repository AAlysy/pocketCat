package com.aalysy.pocketcat

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/** Écran de réglages et de lancement. Construit en code : pas de dépendance AndroidX. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var overlayStatus: TextView
    private lateinit var notifStatus: TextView
    private lateinit var listenerStatus: TextView
    private lateinit var keyAnthropic: EditText
    private lateinit var keyMistral: EditText
    private lateinit var modelAnthropic: EditText
    private lateinit var modelMistral: EditText
    private lateinit var webSearch: CheckBox
    private lateinit var name: EditText
    private lateinit var alerts: CheckBox
    private lateinit var providerGroup: RadioGroup
    private lateinit var preview: ImageView
    private var skin = "grey"
    private val watcherComponent by lazy { ComponentName(packageName, "com.aalysy.pocketcat.MessageWatcher") }
    private val hasWatcher by lazy {
        runCatching { packageManager.getServiceInfo(watcherComponent, 0) }.isSuccess
    }
    private var size = 96

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        skin = prefs.skin
        size = prefs.size
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(40))
            setBackgroundColor(Color.parseColor("#FAF5FF"))
        }

        preview = ImageView(this).apply { adjustViewBounds = true }
        root.addView(preview, LinearLayout.LayoutParams(dp(120), dp(124)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        updatePreview()
        root.addView(text("PocketCat", 26f, bold = true, color = "#3B0764").apply { gravity = Gravity.CENTER })
        root.addView(text("Un chat sur ton écran à qui tu demandes « c'est quoi ? », « c'est vrai ? », « c'est une arnaque ? »",
            14f, color = "#6B7280").apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(12)) })

        // --- lancement
        root.addView(button("▶  Lancer le chat (avec lecture d'écran)", "#7C3AED") { launch(withScreen = true) })
        root.addView(button("Lancer sans lecture d'écran", "#A78BFA") { launch(withScreen = false) })
        root.addView(button("Ranger le chat", "#9CA3AF") {
            startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_STOP))
        })
        root.addView(text("L'écran n'est envoyé à l'IA que quand tu poses une question, jamais en continu. " +
            "Android affiche un indicateur de partage d'écran tant que le chat peut regarder.", 12f, color = "#6B7280")
            .apply { setPadding(0, dp(6), 0, 0) })

        // --- autorisations
        root.addView(section("1. Autorisations"))
        overlayStatus = text("", 14f)
        root.addView(overlayStatus)
        root.addView(button("Autoriser l'affichage par-dessus les apps", "#6D28D9") {
            openOverlaySettings()
        })
        if (isXiaomi) root.addView(text("Xiaomi / Redmi / POCO : dans la page qui s'ouvre, active aussi " +
            "« Afficher les fenêtres pop-up en arrière-plan ». Puis Paramètres > Applis > PocketCat > Économiseur de batterie " +
            "> « Aucune restriction », sinon le système range le chat.", 13f, color = "#B45309").apply { setPadding(0, dp(4), 0, dp(4)) })
        notifStatus = text("", 14f)
        root.addView(notifStatus)
        if (Build.VERSION.SDK_INT >= 33) root.addView(button("Autoriser les notifications", "#6D28D9") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        })

        // --- IA
        root.addView(section("2. Cerveau (IA)"))
        providerGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rClaude = RadioButton(this).apply { id = View.generateViewId(); text = "Claude (recommandé)" }
        val rMistral = RadioButton(this).apply { id = View.generateViewId(); text = "Mistral" }
        providerGroup.addView(rClaude); providerGroup.addView(rMistral)
        providerGroup.check(if (prefs.provider == Prefs.PROVIDER_MISTRAL) rMistral.id else rClaude.id)
        providerGroup.tag = rMistral.id
        root.addView(providerGroup)

        root.addView(label("Clé API Anthropic (console.anthropic.com)"))
        keyAnthropic = field(prefs.anthropicKey, secret = true)
        root.addView(keyAnthropic)
        root.addView(label("Modèle Claude"))
        modelAnthropic = field(prefs.anthropicModel)
        root.addView(modelAnthropic)
        webSearch = CheckBox(this).apply {
            text = "Recherche web pour vérifier les infos (recommandé)"
            isChecked = prefs.webSearch
        }
        root.addView(webSearch)

        root.addView(label("Clé API Mistral (console.mistral.ai)"))
        keyMistral = field(prefs.mistralKey, secret = true)
        root.addView(keyMistral)
        root.addView(label("Modèle Mistral (avec vision)"))
        modelMistral = field(prefs.mistralModel)
        root.addView(modelMistral)
        root.addView(text("Avec Mistral, pas de recherche web : le chat dira « incertain » pour les actus récentes.",
            12f, color = "#6B7280"))

        // --- chat
        root.addView(section("3. Ton chat"))
        root.addView(label("Nom"))
        name = field(prefs.catName)
        root.addView(name)
        root.addView(label("Pelage"))
        val skins = LinearLayout(this)
        Prefs.SKINS.forEach { s ->
            skins.addView(chip(labelFor(s)) {
                skin = s; updatePreview()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        root.addView(skins)
        root.addView(label("Taille"))
        root.addView(SeekBar(this).apply {
            max = 160 - 64
            progress = size - 64
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { size = 64 + p }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        })

        // --- messages (édition « complète » seulement)
        alerts = CheckBox(this).apply { text = "Réagir aux messages reçus"; isChecked = prefs.messageAlerts }
        listenerStatus = text("", 14f)
        if (hasWatcher) {
        root.addView(section("4. Alertes messages (optionnel)"))
        root.addView(text("Le chat saute quand tu reçois un SMS ou un message, et te prévient si ça ressemble à une arnaque. " +
            "L'analyse de base se fait sur le téléphone ; rien n'est envoyé à l'IA sans ton accord.", 13f, color = "#4B5563"))
        root.addView(alerts)
        root.addView(listenerStatus)
        root.addView(button("Autoriser l'accès aux notifications", "#6D28D9") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        }

        root.addView(button("Enregistrer", "#16A34A") {
            save()
            if (CatService.isRunning) startService(Intent(this, CatService::class.java).setAction(CatService.ACTION_RELOAD))
            Toast.makeText(this, "Enregistré ✔", Toast.LENGTH_SHORT).show()
        })

        return ScrollView(this).apply { addView(root) }
    }

    private fun labelFor(s: String) = when (s) {
        "grey" -> "Gris"; "black" -> "Noir"; "orange" -> "Roux"; "white" -> "Blanc"; "red" -> "Rouge"; else -> s
    }

    private fun updatePreview() {
        runCatching { assets.open("sprites/$skin/happy.png").use { preview.setImageBitmap(BitmapFactory.decodeStream(it)) } }
    }

    private fun refreshStatus() {
        val overlay = Settings.canDrawOverlays(this)
        overlayStatus.text = if (overlay) "✅ Affichage par-dessus les apps autorisé" else "❌ Affichage par-dessus les apps : à autoriser"
        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        notifStatus.text = if (notif) "✅ Notifications autorisées" else "⚠️ Notifications : recommandé (sinon l'indicateur du chat est masqué)"
        val nm = getSystemService(NotificationManager::class.java)
        val listener = hasWatcher && nm.isNotificationListenerAccessGranted(watcherComponent)
        listenerStatus.text = if (listener) "✅ Accès aux notifications accordé" else "➖ Accès aux notifications non accordé"
    }

    private fun save() {
        if (!::name.isInitialized) return
        prefs.provider = if (providerGroup.checkedRadioButtonId == providerGroup.tag as Int) Prefs.PROVIDER_MISTRAL else Prefs.PROVIDER_ANTHROPIC
        prefs.anthropicKey = keyAnthropic.text.toString()
        prefs.anthropicModel = modelAnthropic.text.toString()
        prefs.mistralKey = keyMistral.text.toString()
        prefs.mistralModel = modelMistral.text.toString()
        prefs.webSearch = webSearch.isChecked
        prefs.catName = name.text.toString()
        prefs.skin = skin
        prefs.size = size
        prefs.messageAlerts = alerts.isChecked
    }

    // ------------------------------------------------------------------ lancement

    private fun launch(withScreen: Boolean) {
        save()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Autorise d'abord l'affichage par-dessus les apps", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        if (!prefs.hasKey()) Toast.makeText(this, "Pense à mettre une clé API pour que le chat puisse répondre", Toast.LENGTH_LONG).show()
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

    // ------------------------------------------------------------------ helpers UI

    private fun text(s: String, size: Float, bold: Boolean = false, color: String = "#1F2937") = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.parseColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun section(s: String) = text(s, 18f, bold = true, color = "#3B0764").apply { setPadding(0, dp(22), 0, dp(6)) }
    private fun label(s: String) = text(s, 13f, color = "#4B5563").apply { setPadding(0, dp(8), 0, 0) }

    private fun field(value: String, secret: Boolean = false) = EditText(this).apply {
        setText(value)
        setSingleLine(true)
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun button(label: String, color: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = rounded(Color.parseColor(color), 14)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) }
    }

    private val isXiaomi get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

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

    companion object { private const val REQ_CAPTURE = 7 }
}
