package com.aalysy.pocketcat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * « Partager vers PocketCat » et « Vérifier avec PocketCat » (sélection de texte).
 * 1) verdict local immédiat (gratuit, rien ne sort du téléphone)
 * 2) puis analyse par l'IA si une clé est configurée (texte = peu coûteux ; image = capture partagée)
 */
class ShareActivity : Activity() {

    private lateinit var prefs: Prefs
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var content: LinearLayout
    private lateinit var catBody: ImageView
    private lateinit var catCollar: ImageView
    private var sharedText = ""
    private var sharedImage: String? = null
    private var sharedBitmap: Bitmap? = null
    private var copyText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(buildUi())

        readIntent(intent)
        val bmp = sharedBitmap
        when {
            bmp != null -> {
                setCat("inspect", CatView.MOOD_THINKING)
                val reading = addText("📖 Je lis la capture…", 14f, color = "#6B7280")
                worker.execute {
                    val ocr = runCatching { Ocr.read(bmp) }.getOrDefault("")
                    bmp.recycle(); sharedBitmap = null
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        content.removeView(reading)
                        sharedText = listOf(sharedText, ocr).filter { it.isNotBlank() }.joinToString("\n").take(4000)
                        analyze()
                    }
                }
            }
            sharedText.isBlank() && sharedImage == null -> showInput()
            else -> analyze()
        }
    }

    private fun analyze() {
        runLocal()
        if (prefs.hasKey()) runAi() else addHint(
            "Pour une vérification plus poussée (recherche web), ajoute une clé API dans PocketCat > Réglages."
        )
    }

    // ------------------------------------------------------------------ saisie (ouvert depuis le chat ou l'accueil)

    private var input: EditText? = null
    private var clipboardTried = false

    private fun showInput() {
        setCat("present", CatView.MOOD_CALM)
        addText("📸 Le plus sûr, sans toucher au message :", 15f, bold = true)
        addText("1. Ouvre le message suspect.\n2. Fais une capture d'écran (bouton marche + volume bas).\n" +
            "3. Partager → « Vérifier avec PocketCat ».\n\nOu, si le chat est lancé avec la lecture d'écran : touche-le → « Arnaque ? ».", 14f)
        addText("Pour un mail ou un texte sans lien, tu peux aussi le coller ici :", 13.5f, color = "#6B7280")
            .apply { setPadding(0, dp(12), 0, 0) }
        val field = EditText(this).apply {
            hint = "Ex. : « Votre colis est bloqué, payez 1,99 € ici : … »"
            minLines = 4
            gravity = Gravity.TOP
            textSize = 15f
            setTextColor(Color.parseColor("#1F2937"))
            background = rounded(Color.parseColor("#F5F5F5"), 14)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        input = field
        val go = chip("🔍 Vérifier", Color.parseColor("#7C3AED"), Color.WHITE) {
            val t = field.text.toString().trim()
            if (t.isEmpty()) { field.error = "Colle d'abord un message"; return@chip }
            sharedText = t.take(4000)
            input = null
            content.removeAllViews()
            analyze()
        }
        content.addView(go, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    /** Android 10+ : le presse-papier n'est lisible qu'une fois la fenêtre au premier plan. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val field = input ?: return
        if (!hasFocus || clipboardTried || field.text.isNotEmpty()) return
        clipboardTried = true
        runCatching {
            val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
            val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            if (!t.isNullOrBlank()) { field.setText(t.take(4000)); field.setSelection(field.text.length) }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ entrée

    private fun readIntent(i: Intent) {
        when (i.action) {
            Intent.ACTION_PROCESS_TEXT -> sharedText = i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
            Intent.ACTION_SEND -> {
                val subject = i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
                val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                sharedText = listOf(subject, text).filter { it.isNotBlank() }.joinToString("\n")
                if (i.type?.startsWith("image/") == true) {
                    val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
                    sharedBitmap = uri?.let { runCatching { loadBitmap(it) }.getOrNull() }
                    sharedImage = sharedBitmap?.let { toJpegBase64(it) }
                }
            }
        }
        sharedText = sharedText.take(4000)
    }

    private fun loadBitmap(uri: Uri, maxSide: Int = 2000): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }

    private fun toJpegBase64(bmp: Bitmap, maxSide: Int = 1280): String {
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val bytes = ByteArrayOutputStream().use { os -> out.compress(Bitmap.CompressFormat.JPEG, 80, os); os.toByteArray() }
        if (out !== bmp) out.recycle()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    // ------------------------------------------------------------------ analyses

    private fun runLocal() {
        val a = ScamCheck.analyze(sharedText)
        val (verdict, frame, color, title) = when (a.level) {
            ScamCheck.Level.DANGER -> Quad("ARNAQUE", "cling_panic_0", CatView.MOOD_PANIC, "Arnaque très probable !")
            ScamCheck.Level.SUSPECT -> Quad("SUSPECT", "worried", CatView.MOOD_WORRIED, "Ça sent l'arnaque")
            ScamCheck.Level.PRUDENCE -> Quad("INCERTAIN", "confused", CatView.MOOD_WORRIED, "Un détail me gêne")
            ScamCheck.Level.RAS -> Quad("INFO", "inspect", CatView.MOOD_CALM, "Rien de louche au premier coup d'œil")
        }
        setCat(frame, color)
        addSection("Vérification rapide (sur ton téléphone)")
        addVerdict(verdict, title)
        if (sharedText.isNotBlank()) addQuote(sharedText)
        if (a.reasons.isEmpty()) {
            if (sharedText.isNotBlank()) addText(
                "Je n'ai repéré aucun signe d'arnaque connu. Ça ne veut pas dire que c'est sûr à 100 % : en cas de doute, " +
                    "ne clique pas et passe par l'appli ou le site officiel.", 14f
            )
        } else {
            a.reasons.take(6).forEach { addBullet("Ce message $it.") }
            if (a.level >= ScamCheck.Level.SUSPECT) addAdvice()
        }
        copyText = "$title\n" + a.reasons.joinToString("\n") { "• $it" }
    }

    private fun runAi() {
        val progress = addText("🔍 ${prefs.catName} vérifie plus en détail…", 14f, color = "#6B7280")
        val local = ScamCheck.analyze(sharedText)
        val question = buildString {
            append("On m'a envoyé ceci (SMS, message, mail ou publication). Est-ce une arnaque, une fausse info ou une pub déguisée ? ")
            append("Dis-moi quoi faire concrètement.\n")
            if (local.reasons.isNotEmpty()) append("Indices repérés automatiquement : ${local.reasons.joinToString("; ")}.\n")
            if (sharedText.isNotBlank()) append("Contenu :\n\"\"\"\n$sharedText\n\"\"\"\n")
            if (sharedImage != null) append("La capture d'écran jointe montre le contenu.\n")
            append("Ne visite pas les liens suspects eux-mêmes : vérifie plutôt la réputation du domaine et les arnaques connues.")
        }
        val brain = Brain(prefs)
        worker.execute {
            val res = runCatching { brain.ask(question, sharedImage) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                content.removeView(progress)
                res.onSuccess { showAi(it) }.onFailure { addHint("Vérification IA impossible : ${it.message}") }
            }
        }
    }

    private fun showAi(a: Answer) {
        val (frame, color) = when (a.mood) {
            "panique" -> "cling_panic_0" to CatView.MOOD_PANIC
            "inquiet" -> "worried" to CatView.MOOD_WORRIED
            "perplexe" -> "confused" to CatView.MOOD_THINKING
            else -> "present" to CatView.MOOD_HAPPY
        }
        setCat(frame, color)
        addSection("Avis de ${prefs.catName} (IA + recherche web)")
        addVerdict(a.verdict, a.title)
        addText(a.text, 15f)
        a.clues.forEach { addBullet(it) }
        a.sources.forEach { (title, url) ->
            addText("🔗 ${title.ifBlank { Uri.parse(url).host ?: url }}", 14f, color = "#2563EB").setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
        copyText += "\n\n${Verdicts.style(a.verdict).label} — ${a.title}\n${a.text}"
    }

    // ------------------------------------------------------------------ UI

    private data class Quad(val verdict: String, val frame: String, val color: Int, val title: String)

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = rounded(Color.WHITE, 22)
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val catBox = FrameLayout(this)
        catBody = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        catCollar = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER }
        catBox.addView(catBody, FrameLayout.LayoutParams(dp(72), dp(72)))
        catBox.addView(catCollar, FrameLayout.LayoutParams(dp(72), dp(72)))
        head.addView(catBox)
        head.addView(TextView(this).apply {
            text = "${prefs.catName} vérifie pour toi"
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#3B0764"))
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply {
            text = "✕"; textSize = 20f; setTextColor(Color.GRAY); setPadding(dp(12), dp(4), dp(4), dp(4))
            setOnClickListener { finish() }
        })
        root.addView(head)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.62f).toInt()))

        val actions = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
        actions.addView(chip("📋 Copier le résultat") {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PocketCat", copyText))
            android.widget.Toast.makeText(this, "Copié", android.widget.Toast.LENGTH_SHORT).show()
        })
        actions.addView(chip("OK", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) { finish() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        root.addView(actions)
        return root
    }

    private fun setCat(frame: String, color: Int) {
        val dir = "sprites/${prefs.skin}"
        runCatching { assets.open("$dir/$frame.png").use { catBody.setImageBitmap(BitmapFactory.decodeStream(it)) } }
        runCatching {
            assets.open("$dir/${frame}_collar.png").use { catCollar.setImageBitmap(BitmapFactory.decodeStream(it)) }
            catCollar.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        }.onFailure { catCollar.setImageDrawable(null) }
    }

    private fun addSection(s: String) = addText(s, 12f, bold = true, color = "#6B7280").apply { setPadding(0, dp(14), 0, dp(4)) }

    private fun addVerdict(verdict: String, title: String) {
        val st = Verdicts.style(verdict)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(4)) }
        row.addView(TextView(this).apply {
            text = "${st.emoji} ${st.label}"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(10), dp(4)); background = rounded(st.color, 12)
        })
        if (title.isNotBlank()) row.addView(TextView(this).apply {
            text = title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.BLACK)
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(row)
    }

    private fun addQuote(s: String) = addText("« ${s.take(300)}${if (s.length > 300) "…" else ""} »", 13.5f, color = "#4B5563").apply {
        background = rounded(Color.parseColor("#F5F5F5"), 12)
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun addBullet(s: String) = addText("• $s", 14f, color = "#1F2937")

    private fun addHint(s: String) = addText(s, 13f, color = "#6B7280").apply { setPadding(0, dp(10), 0, 0) }

    private fun addAdvice() = addText(
        "👉 Ne clique sur aucun lien, ne donne aucun code ni coordonnées bancaires. Si ça concerne ta banque, " +
            "un colis ou une administration, ouvre toi-même l'appli ou le site officiel. Tu peux signaler un SMS d'arnaque " +
            "en le transférant gratuitement au 33700.",
        14f, color = "#B45309"
    ).apply { setPadding(0, dp(8), 0, 0) }

    private fun addText(s: String, size: Float, bold: Boolean = false, color: String = "#1F2937"): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(Color.parseColor(color)); setLineSpacing(0f, 1.12f)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(3), 0, dp(3))
            content.addView(this)
        }
}
