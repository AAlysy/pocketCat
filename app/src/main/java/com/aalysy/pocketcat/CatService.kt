package com.aalysy.pocketcat

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Le chat : fenêtres overlay, physique (gravité, lancer, vacillement), jeu,
 * lecture d'écran + questions au LLM, réactions aux messages reçus.
 */
class CatService : Service(), SensorEventListener, Choreographer.FrameCallback {

    private enum class Mode { SIT, WALK, FALL, DRAG, SLEEP, THINK, GAME }

    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private lateinit var sprites: Sprites
    private lateinit var cat: CatView
    private lateinit var catParams: WindowManager.LayoutParams
    private lateinit var brain: Brain
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var grabber: ScreenGrabber? = null
    private var sensorManager: SensorManager? = null

    // écran
    private var screenW = 0
    private var screenH = 0
    private var floorY = 0f
    private var topY = 0f

    // état du chat
    private var mode = Mode.FALL
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var walkDir = 1
    private var modeUntil = 0L
    private var nextIdleAction = 0L
    private var lastInteraction = 0L
    private var nextBlink = 0L
    private var overrideFrame: String? = null
    private var overrideUntil = 0L
    private var mood = CatView.MOOD_CALM
    private var moodUntil = 0L
    private var lastFrameNs = 0L
    private var running = false
    private var destroyed = false
    private var blinkUntil = 0L
    private var panelClosedAt = 0L

    // vacillement (ressort amorti piloté par l'accéléromètre)
    private var theta = 0f
    private var omega = 0f
    private val up = floatArrayOf(0f, 9.81f, 0f)   // « haut » filtré (gravité) dans le repère du téléphone
    private var linX = 0f
    private var shakeEnergy = 0f

    // tactile
    private var downRawX = 0f
    private var downRawY = 0f
    private var grabDx = 0f
    private var grabDy = 0f
    private var downTime = 0L
    private var dragging = false
    private var petted = false
    private var velocity: VelocityTracker? = null
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    // jeu « attrape-moi »
    private var gameEnds = 0L
    private var gameScore = 0
    private var gameTargetX = 0f
    private var gameSpeed = 0f

    // fenêtres secondaires
    private var panel: View? = null
    private var bubble: View? = null
    private var quip: TextView? = null
    private var quipParams: WindowManager.LayoutParams? = null
    private val hideQuip = Runnable { removeQuip() }

    private val themed by lazy { ContextThemeWrapper(this, android.R.style.Theme_Material_Light_NoActionBar) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) pauseLoop() else resumeLoop()
        }
    }

    // =================================================================== cycle de vie

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = Prefs(this)
        wm = getSystemService(WindowManager::class.java)
        brain = Brain(prefs)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RELOAD -> { if (::cat.isInitialized) reloadLook(); return START_NOT_STICKY }
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)

        // Android 14+ : startForeground(type mediaProjection) AVANT getMediaProjection
        val withScreen = data != null && resultCode != 0
        val type = when {
            withScreen -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> 0
        }
        if (type != 0) startForeground(NOTIF_ID, buildNotification(), type) else startForeground(NOTIF_ID, buildNotification())

        if (!::cat.isInitialized) setupCat()

        if (withScreen) {
            grabber?.stop()
            grabber = runCatching {
                val (w, h) = realScreenSize()
                ScreenGrabber(this, resultCode, data!!, w, h, resources.displayMetrics.densityDpi) {
                    main.post {
                        grabber = null
                        say("Je ne vois plus ton écran 🙈 Relance-moi depuis l'app pour que je puisse regarder.", 5000)
                    }
                }
            }.onFailure { say("Impossible de partager l'écran : ${it.message}", 5000) }.getOrNull()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        destroyed = true
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        sensorManager?.unregisterListener(this)
        runCatching { unregisterReceiver(screenReceiver) }
        CatBus.onMessage = null
        grabber?.stop()
        grabber = null
        removePanel(); removeBubble(); removeQuip()
        if (::cat.isInitialized) runCatching { wm.removeView(cat) }
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::cat.isInitialized) return
        measureScreen()
        x = x.coerceIn(0f, (screenW - cat.viewWidth).toFloat())
        if (mode == Mode.SIT || mode == Mode.WALK || mode == Mode.SLEEP) y = floorY else mode = Mode.FALL
    }

    // =================================================================== mise en place

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCat() {
        sprites = Sprites(this, prefs.skin).also { it.preload() }
        cat = CatView(this, sprites, dp(prefs.size))
        measureScreen()
        x = screenW - cat.viewWidth - dp(8).toFloat()
        y = screenH * 0.3f
        mode = Mode.FALL
        lastInteraction = now()

        catParams = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x.toInt(); this.y = y.toInt() }
        cat.setOnTouchListener { _, e -> onCatTouch(e); true }
        wm.addView(cat, catParams)

        sensorManager = getSystemService(SensorManager::class.java)
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        registerReceiver(screenReceiver, filter)
        CatBus.onMessage = { msg -> main.post { onMessage(msg) } }
        resumeLoop()
        main.postDelayed({ say("Coucou ! Touche-moi pour me demander quelque chose 🐾", 4000) }, 900)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun reloadLook() {
        sprites = Sprites(this, prefs.skin).also { it.preload() }
        runCatching { wm.removeView(cat) }
        cat = CatView(this, sprites, dp(prefs.size))
        cat.setOnTouchListener { _, e -> onCatTouch(e); true }
        measureScreen()
        wm.addView(cat, catParams)
        mode = Mode.FALL
    }

    private fun overlayParams(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
    )

    private fun realScreenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }
            .let { it.widthPixels to it.heightPixels }

    private fun measureScreen() {
        val (w, h) = realScreenSize()
        screenW = w; screenH = h
        var bottomInset = dp(48)
        var topInset = dp(24)
        if (Build.VERSION.SDK_INT >= 30) {
            val ins = wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            bottomInset = ins.bottom; topInset = ins.top
        }
        floorY = (screenH - bottomInset - cat.viewHeight).toFloat()
        topY = topInset.toFloat()
    }

    // =================================================================== boucle d'animation

    private fun resumeLoop() {
        if (running) return
        running = true
        lastFrameNs = 0L
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun pauseLoop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        sensorManager?.unregisterListener(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrameNs == 0L) 0.016f else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = frameTimeNanos
        step(dt, now())
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun step(dt: Float, t: Long) {
        // --- vacillement : le chat reste « debout » par rapport à la vraie gravité, avec du ressort
        val roll = Math.toDegrees(atan2(up[0].toDouble(), up[1].toDouble())).toFloat()
        val upright = ((hypot(up[0], up[1]) - 2f) / 4f).coerceIn(0f, 1f)   // téléphone à plat : pas de cible
        val target = (roll * 0.7f * upright).coerceIn(-40f, 40f)
        val alpha = -55f * (theta - target) - 7f * omega - linX * 14f
        omega += alpha * dt
        theta += omega * dt
        theta = theta.coerceIn(-70f, 70f)
        shakeEnergy = (shakeEnergy - dt * 25f).coerceAtLeast(0f)

        // --- déplacement
        when (mode) {
            Mode.FALL -> {
                vy += GRAVITY * dt
                x += vx * dt; y += vy * dt
                val maxX = (screenW - cat.viewWidth).toFloat()
                if (x < 0f) { x = 0f; vx = -vx * 0.55f }
                if (x > maxX) { x = maxX; vx = -vx * 0.55f }
                if (y < topY) { y = topY; vy = -vy * 0.4f }
                if (y >= floorY) {
                    y = floorY
                    if (vy > 1400f) {          // rebond
                        cat.squash = 0.7f
                        vy = -vy * 0.32f; vx *= 0.7f
                    } else {
                        vy = 0f; vx = 0f
                        cat.squash = 0.82f
                        setOverride("landing", 350)
                        mode = Mode.SIT
                        scheduleIdle(t)
                    }
                }
                if (abs(vx) > 30f) cat.facingRight = vx > 0
            }
            Mode.WALK -> {
                x += walkDir * WALK_SPEED * dt
                bounceOnSides()
                if (t > modeUntil) { mode = Mode.SIT; scheduleIdle(t) }
            }
            Mode.GAME -> {
                val dx = gameTargetX - x
                if (abs(dx) < 12f) pickGameTarget() else {
                    walkDir = if (dx > 0) 1 else -1
                    x += walkDir * min(abs(dx), gameSpeed * dt)
                }
                if (t > gameEnds) endGame()
            }
            Mode.SIT -> {
                // téléphone bien penché : le chat glisse vers le bas de la pente
                if (abs(up[0]) > 4.5f) {
                    walkDir = if (up[0] < 0) 1 else -1
                    x += walkDir * WALK_SPEED * 1.3f * dt
                    bounceOnSides()
                    lastInteraction = t
                } else if (t > nextIdleAction && panel == null && bubble == null) {
                    if (t - lastInteraction > SLEEP_AFTER_MS) { mode = Mode.SLEEP }
                    else if (Random.nextFloat() < 0.6f) {
                        mode = Mode.WALK
                        walkDir = if (Random.nextBoolean()) 1 else -1
                        modeUntil = t + Random.nextLong(1500, 4500)
                    } else setOverride(if (Random.nextBoolean()) "stretch" else "happy", 900)
                    scheduleIdle(t)
                }
            }
            Mode.SLEEP, Mode.THINK, Mode.DRAG -> Unit
        }
        if (mode == Mode.WALK || mode == Mode.GAME || (mode == Mode.SIT && abs(up[0]) > 4.5f)) cat.facingRight = walkDir > 0

        // --- secousse : le chat a le tournis
        if (shakeEnergy > 60f && mode != Mode.DRAG) {
            shakeEnergy = 0f
            if (mode == Mode.SLEEP) mode = Mode.SIT
            setOverride("panic", 1400); setMood(CatView.MOOD_PANIC, 1400)
            say(listOf("Arrête, j'ai le tournis ! 😵", "Houlà, doucement !! 🙀", "Tremblement de terre ?!").random(), 1800)
            lastInteraction = t
        }

        cat.squash += (1f - cat.squash) * min(1f, dt * 9f)
        cat.tiltDeg = if (mode == Mode.DRAG) theta * 0.5f + (vx / 60f).coerceIn(-25f, 25f) else theta
        cat.frame = currentFrame(t)
        cat.collarColor = if (t < moodUntil) mood else if (mode == Mode.THINK) CatView.MOOD_THINKING else CatView.MOOD_CALM
        cat.invalidate()

        val nx = x.toInt(); val ny = y.toInt()
        if (nx != catParams.x || ny != catParams.y) {
            catParams.x = nx; catParams.y = ny
            runCatching { wm.updateViewLayout(cat, catParams) }
            moveQuip()
        }
    }

    private fun currentFrame(t: Long): String {
        val o = overrideFrame
        if (o != null) {
            if (t < overrideUntil) return o
            overrideFrame = null
        }
        return when (mode) {
            Mode.WALK -> Sprites.WALK[((t / 110) % 6).toInt()]
            Mode.GAME -> Sprites.RUN[((t / 70) % 6).toInt()]
            Mode.FALL, Mode.DRAG -> "grabbed"
            Mode.SLEEP -> "sleep"
            Mode.THINK -> "inspect"
            Mode.SIT -> {
                if (abs(up[0]) > 4.5f) return Sprites.WALK[((t / 90) % 6).toInt()]
                if (t > nextBlink) { blinkUntil = t + 160; nextBlink = t + Random.nextLong(2500, 6000) }
                if (t < blinkUntil) "blink" else "sit"
            }
        }
    }

    private fun bounceOnSides() {
        val maxX = (screenW - cat.viewWidth).toFloat()
        if (x < 0f) { x = 0f; walkDir = 1 }
        if (x > maxX) { x = maxX; walkDir = -1 }
    }

    private fun scheduleIdle(t: Long) { nextIdleAction = t + Random.nextLong(6000, 14000) }
    private fun setOverride(frame: String, ms: Long) { overrideFrame = frame; overrideUntil = now() + ms }
    private fun setMood(color: Int, ms: Long) { mood = color; moodUntil = now() + ms }
    private fun now() = System.currentTimeMillis()

    private fun haptic(strong: Boolean) {
        val c = if (strong && Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        cat.performHapticFeedback(c)
    }

    // =================================================================== capteurs

    override fun onSensorChanged(e: SensorEvent) {
        val a = 0.9f
        for (i in 0..2) up[i] = a * up[i] + (1 - a) * e.values[i]
        val lx = e.values[0] - up[0]
        val ly = e.values[1] - up[1]
        val lz = e.values[2] - up[2]
        linX = lx
        val mag = sqrt(lx * lx + ly * ly + lz * lz)
        if (mag > 14f) shakeEnergy += mag * 0.5f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // =================================================================== tactile

    private fun onCatTouch(e: MotionEvent) {
        val t = now()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX; downRawY = e.rawY
                grabDx = e.rawX - x; grabDy = e.rawY - y
                downTime = t; dragging = false; petted = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().also { track(it, e) }
                lastInteraction = t
                main.postDelayed(petCheck, 650)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.let { track(it, e) }
                if (!dragging && hypot(e.rawX - downRawX, e.rawY - downRawY) > touchSlop) {
                    dragging = true
                    main.removeCallbacks(petCheck)
                    if (mode == Mode.GAME) endGame()
                    mode = Mode.DRAG
                    removePanel()
                }
                if (dragging) {
                    val nx = e.rawX - grabDx
                    vx = (nx - x) / 0.016f
                    x = nx; y = e.rawY - grabDy
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(petCheck)
                velocity?.let { track(it, e) }
                if (dragging) {
                    velocity?.computeCurrentVelocity(1000)
                    vx = (velocity?.xVelocity ?: 0f).coerceIn(-4000f, 4000f)
                    vy = (velocity?.yVelocity ?: 0f).coerceIn(-4500f, 4500f)
                    mode = Mode.FALL
                    if (hypot(vx, vy) > 2500f) say(listOf("Wiiiii ! 🚀", "Je voooole !", "Hé ho !! 😾").random(), 1200)
                } else if (!petted) onCatTap()
                velocity?.recycle(); velocity = null
                dragging = false
            }
        }
    }

    /** La fenêtre suit le doigt : on mesure la vitesse en coordonnées écran, pas locales. */
    private fun track(vt: VelocityTracker, e: MotionEvent) {
        val ev = MotionEvent.obtain(e)
        ev.setLocation(e.rawX, e.rawY)
        vt.addMovement(ev)
        ev.recycle()
    }

    /** Appui long sans bouger = caresse. */
    private val petCheck = Runnable {
        if (dragging) return@Runnable
        petted = true
        if (mode == Mode.SLEEP) mode = Mode.SIT
        setOverride("happy", 1800); setMood(CatView.MOOD_HAPPY, 1800)
        cat.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        say(listOf("Purrrr… 💜", "Encore ! 😻", "Ronron ron…").random(), 1800)
    }

    private fun onCatTap() {
        cat.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        when (mode) {
            Mode.GAME -> {
                gameScore++
                gameSpeed *= 1.15f
                setOverride("happy", 250)
                pickGameTarget()
                say("$gameScore !", 600)
            }
            Mode.SLEEP -> { mode = Mode.SIT; setOverride("stretch", 900); say("Mmh… quoi ? 😴", 1500) }
            Mode.THINK -> say("Attends, je regarde… 🔍", 1500)
            else -> if (panel != null) removePanel() else if (now() - panelClosedAt > 350) showPanel()
        }
    }

    // =================================================================== jeu

    private fun startGame() {
        removePanel(); removeBubble()
        gameScore = 0
        gameSpeed = dp(320).toFloat()
        gameEnds = now() + 15_000
        y = floorY; vx = 0f; vy = 0f
        mode = Mode.GAME
        pickGameTarget()
        say("Attrape-moi si tu peux ! 15 secondes ⏱️", 1800)
    }

    private fun pickGameTarget() {
        var tx: Float
        do { tx = Random.nextFloat() * (screenW - cat.viewWidth) } while (abs(tx - x) < screenW * 0.25f && screenW > 0)
        gameTargetX = tx
    }

    private fun endGame() {
        if (mode != Mode.GAME) return
        mode = Mode.SIT
        scheduleIdle(now())
        val best = prefs.bestScore
        val msg = if (gameScore > best) { prefs.bestScore = gameScore; "Nouveau record : $gameScore ! 🏆" }
        else "Tu m'as attrapé $gameScore fois (record : $best) 😼"
        setOverride("happy", 1500); setMood(CatView.MOOD_HAPPY, 1500)
        say(msg, 3000)
    }

    // =================================================================== panneau de questions

    private fun showPanel() {
        if (destroyed) return
        removePanel(); removeBubble()
        val c = themed
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(16), c.dp(14), c.dp(16), c.dp(14))
            background = c.rounded(Color.WHITE, 22, Color.parseColor("#E9D5FF"))
            elevation = c.dp(8).toFloat()
            isFocusableInTouchMode = true
        }

        val header = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(c).apply {
            text = "🐱 ${prefs.catName}"
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#3B0764"))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(c).apply {
            text = "✕"; textSize = 18f; setTextColor(Color.GRAY); setPadding(c.dp(10), 0, 0, 0)
            setOnClickListener { removePanel() }
        })
        root.addView(header)

        val screenBox = CheckBox(c).apply {
            text = if (grabber?.active == true) "📷 Regarder mon écran" else "📷 Écran non partagé (relance depuis l'app)"
            isChecked = grabber?.active == true
            isEnabled = grabber?.active == true
            textSize = 13f
            setTextColor(Color.DKGRAY)
        }

        fun ask(q: String) { removePanel(); askBrain(q, screenBox.isChecked) }

        val quick = LinearLayout(c).apply { setPadding(0, c.dp(10), 0, c.dp(6)) }
        listOf(
            "🔍 C'est quoi ?" to "C'est quoi ce que je regarde ? Explique-moi simplement.",
            "✅ C'est vrai ?" to "Est-ce que ce que je vois à l'écran est vrai ? Vérifie.",
            "🚨 Arnaque ?" to "Est-ce que c'est une arnaque ou une pub déguisée ?",
        ).forEachIndexed { i, (label, q) ->
            quick.addView(c.chip(label) { ask(q) }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i > 0) marginStart = c.dp(6)
            })
        }
        root.addView(quick)

        val inputRow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(c).apply {
            hint = "Demande-moi ce que tu veux…"
            textSize = 15f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            background = c.rounded(Color.parseColor("#F5F5F5"), 16)
            setPadding(c.dp(12), c.dp(10), c.dp(12), c.dp(10))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setSingleLine(true)
        }
        val send = { val q = input.text.toString().trim(); if (q.isNotEmpty()) ask(q) }
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
        inputRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        inputRow.addView(c.chip("➤", Color.parseColor("#7C3AED"), Color.WHITE) { send() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        root.addView(inputRow)
        root.addView(screenBox)

        val play = LinearLayout(c).apply { setPadding(0, c.dp(4), 0, 0) }
        play.addView(c.chip("🎾 Jouer", Color.parseColor("#DCFCE7"), Color.parseColor("#166534")) { startGame() },
            LinearLayout.LayoutParams(0, -2, 1f))
        play.addView(c.chip("🦘 Saute", Color.parseColor("#E0F2FE"), Color.parseColor("#075985")) {
            removePanel(); mode = Mode.FALL; vy = -2600f; vx = (Random.nextFloat() - 0.5f) * 1200f
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = c.dp(6) })
        play.addView(c.chip("💤 Dodo", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) {
            removePanel(); mode = Mode.SLEEP; y = floorY
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = c.dp(6) })
        play.addView(c.chip("⚙️", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) {
            removePanel()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(6) })
        root.addView(play)

        // Fenêtre focusable (pour le clavier) ; un toucher à l'extérieur la ferme
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        ).apply {
            // En haut de l'écran : le clavier ne le recouvre jamais
            gravity = Gravity.TOP
            y = (topY + dp(8)).toInt()
        }
        // Le bouton Retour arrive à la vue qui a le focus (souvent l'EditText) : on l'intercepte au niveau racine
        val wrapper = object : LinearLayout(c) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) removePanel()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply { setPadding(c.dp(10), 0, c.dp(10), 0); addView(root, LinearLayout.LayoutParams(-1, -2)) }
        wrapper.setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) removePanel(); false }
        wm.addView(wrapper, params)
        panel = wrapper
        if (mode == Mode.SLEEP) mode = Mode.SIT
        setOverride("present", 900)
        lastInteraction = now()
    }

    private fun removePanel() {
        panel?.let { v ->
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            runCatching { wm.removeView(v) }
            panelClosedAt = now()
        }
        panel = null
    }

    // =================================================================== cerveau

    private fun askBrain(question: String, useScreen: Boolean) {
        removeBubble(); removeQuip()
        if (mode == Mode.GAME) endGame()
        if (mode != Mode.FALL && mode != Mode.DRAG) { mode = Mode.THINK; y = floorY }
        lastInteraction = now()
        val g = grabber
        if (useScreen && g != null && g.active) {
            // On masque le chat le temps de la capture, sinon il se voit lui-même
            cat.visibility = View.INVISIBLE
            main.postDelayed({
                worker.execute {
                    val grab = runCatching { g.grab() }.getOrElse { ScreenGrabber.Grab(null, it.message ?: "erreur") }
                    main.post { cat.visibility = View.VISIBLE }
                    if (grab.jpegBase64 == null) {
                        // Ne jamais répondre sur une capture absente ou périmée
                        main.post {
                            if (mode == Mode.THINK) { mode = Mode.SIT; scheduleIdle(now()) }
                            showAnswer(Answer(
                                "ERREUR", "Je ne vois pas ton écran",
                                "${grab.error}. Range-moi puis relance-moi depuis l'app pour réactiver le partage d'écran. " +
                                    "Si tu enregistres l'écran en même temps, arrête l'enregistrement : Android ne garde souvent qu'un seul partage.",
                                emptyList(), emptyList(), "perplexe"
                            ), question)
                        }
                        return@execute
                    }
                    main.post { say("Je regarde… 🔍", 30_000) }
                    runBrain(question, grab.jpegBase64)
                }
            }, 320)
        } else {
            say("Je réfléchis… 🤔", 30_000)
            worker.execute { runBrain(question, null) }
        }
    }

    /** Sur le thread worker. */
    private fun runBrain(question: String, img: String?) {
        val result = runCatching { brain.ask(question, img) }
        main.post {
            removeQuip()
            if (mode == Mode.THINK) { mode = Mode.SIT; scheduleIdle(now()) }
            result.onSuccess { showAnswer(it, question) }
                .onFailure {
                    showAnswer(Answer("ERREUR", "Pas de réponse", it.message ?: "Erreur réseau", emptyList(), emptyList(), "perplexe"), question)
                }
        }
    }

    private fun showAnswer(a: Answer, question: String) {
        removeBubble()
        val (frame, color) = when (a.mood) {
            "panique" -> "panic" to CatView.MOOD_PANIC
            "inquiet" -> "worried" to CatView.MOOD_WORRIED
            "perplexe" -> "confused" to CatView.MOOD_THINKING
            else -> "present" to CatView.MOOD_HAPPY
        }
        setOverride(frame, 4000); setMood(color, 6000)
        if (a.mood == "panique") haptic(strong = true)

        val c = themed
        val st = Verdicts.style(a.verdict)
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(16), c.dp(14), c.dp(16), c.dp(12))
            background = c.rounded(Color.WHITE, 20, st.color)
            elevation = c.dp(8).toFloat()
        }
        val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(c).apply {
            text = "${st.emoji} ${st.label}"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            setPadding(c.dp(10), c.dp(4), c.dp(10), c.dp(4))
            background = c.rounded(st.color, 12)
        })
        head.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(TextView(c).apply {
            text = "✕"; textSize = 18f; setTextColor(Color.GRAY); setPadding(c.dp(12), 0, 0, 0)
            setOnClickListener { removeBubble() }
        })
        box.addView(head)

        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        if (a.title.isNotBlank()) body.addView(TextView(c).apply {
            text = a.title; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.BLACK)
            setPadding(0, c.dp(8), 0, 0)
        })
        body.addView(TextView(c).apply {
            text = a.text; textSize = 15f; setTextColor(Color.parseColor("#1F2937"))
            setLineSpacing(0f, 1.15f); setPadding(0, c.dp(6), 0, 0)
            setTextIsSelectable(false)
        })
        a.clues.forEach { clue ->
            body.addView(TextView(c).apply {
                text = "• $clue"; textSize = 13.5f; setTextColor(Color.parseColor("#4B5563")); setPadding(0, c.dp(4), 0, 0)
            })
        }
        if (a.sources.isNotEmpty()) {
            body.addView(TextView(c).apply {
                text = "Sources"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.GRAY); setPadding(0, c.dp(10), 0, c.dp(2))
            })
            a.sources.forEach { (title, url) ->
                body.addView(TextView(c).apply {
                    text = "🔗 ${title.ifBlank { Uri.parse(url).host ?: url }}"
                    textSize = 13.5f; setTextColor(Color.parseColor("#2563EB")); setPadding(0, c.dp(3), 0, c.dp(3))
                    setOnClickListener { openUrl(url) }
                })
            }
        }
        box.addView(MaxHeightScrollView(c, (screenH * 0.45f).toInt()).apply { addView(body) })

        val actions = LinearLayout(c).apply { setPadding(0, c.dp(10), 0, 0) }
        actions.addView(c.chip("📋 Copier") {
            val clip = buildString {
                append("${st.label} — ${a.title}\n${a.text}")
                a.sources.forEach { append("\n${it.second}") }
            }
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PocketCat", clip))
            say("Copié 📋", 1000)
        })
        actions.addView(c.chip("💬 Autre question") { removeBubble(); showPanel() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        if (a.verdict == "ERREUR") actions.addView(c.chip("↻ Réessayer") { removeBubble(); askBrain(question, grabber?.active == true) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        box.addView(actions)

        showBubble(box)
    }

    private fun showBubble(content: View) {
        if (destroyed) return
        removeBubble()
        val wrapper = LinearLayout(themed).apply { setPadding(dp(10), 0, dp(10), 0); addView(content, LinearLayout.LayoutParams(-1, -2)) }
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        ).apply { gravity = Gravity.TOP; y = (topY + dp(12)).toInt() }
        wm.addView(wrapper, params)
        bubble = wrapper
    }

    private fun removeBubble() {
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            removeBubble()
        }.onFailure { say("Je n'arrive pas à ouvrir le lien 😿", 1500) }
    }

    // =================================================================== messages reçus

    private fun onMessage(m: IncomingMessage) {
        if (!prefs.messageAlerts) return
        if (mode == Mode.SLEEP) mode = Mode.SIT
        val suspicious = ScamHeuristics.isSuspicious(m.suspicious)
        if (mode == Mode.SIT || mode == Mode.WALK) { mode = Mode.FALL; vy = -1500f }
        setOverride(if (suspicious) "panic" else "present", 2500)
        lastInteraction = now()
        if (!suspicious) {
            setMood(CatView.MOOD_HAPPY, 2500)
            say("📩 ${m.app}${if (m.sender.isNotBlank()) " — ${m.sender}" else ""}", 3500)
            return
        }
        setMood(CatView.MOOD_PANIC, 8000)
        haptic(strong = true)
        val c = themed
        val st = Verdicts.style("SUSPECT")
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(16), c.dp(14), c.dp(16), c.dp(12))
            background = c.rounded(Color.WHITE, 20, st.color)
            elevation = c.dp(8).toFloat()
        }
        box.addView(TextView(c).apply {
            text = "${st.emoji} Message louche sur ${m.app}"
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(st.color)
        })
        box.addView(TextView(c).apply {
            text = "« ${m.text.take(180)}${if (m.text.length > 180) "…" else ""} »"
            textSize = 13.5f; setTextColor(Color.DKGRAY); setPadding(0, c.dp(6), 0, c.dp(4))
        })
        box.addView(TextView(c).apply {
            text = "Il " + m.suspicious.joinToString(", ") + ". Ne clique sur aucun lien avant d'être sûr."
            textSize = 14f; setTextColor(Color.parseColor("#1F2937"))
        })
        val actions = LinearLayout(c).apply { setPadding(0, c.dp(10), 0, 0) }
        actions.addView(c.chip("🔍 Analyser avec l'IA") {
            removeBubble()
            askBrain(
                "Je viens de recevoir ce message sur ${m.app} de la part de « ${m.sender} » :\n\"\"\"${m.text}\"\"\"\n" +
                    "Est-ce une arnaque ? Que dois-je faire ?", false
            )
        })
        actions.addView(c.chip("OK", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) { removeBubble() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        box.addView(actions)
        showBubble(box)
    }

    // =================================================================== petites bulles

    private fun say(text: String, ms: Long) {
        if (destroyed) return
        main.removeCallbacks(hideQuip)
        val q = quip ?: TextView(themed).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#1F2937"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.WHITE, 16, Color.parseColor("#E9D5FF"))
            elevation = dp(4).toFloat()
            maxWidth = dp(240)
            setOnClickListener { removeQuip() }
        }.also { tv ->
            val p = overlayParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            ).apply { gravity = Gravity.TOP or Gravity.START }
            quipParams = p
            quip = tv
            tv.text = text
            positionQuip(tv, p)
            runCatching { wm.addView(tv, p) }
        }
        q.text = text
        moveQuip()
        main.postDelayed(hideQuip, ms)
    }

    private fun positionQuip(tv: TextView, p: WindowManager.LayoutParams) {
        tv.measure(View.MeasureSpec.makeMeasureSpec(dp(240), View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val w = tv.measuredWidth.coerceAtLeast(dp(60))
        p.x = (x + cat.viewWidth / 2f - w / 2f).toInt().coerceIn(dp(4), (screenW - w - dp(4)).coerceAtLeast(dp(4)))
        p.y = (y - tv.measuredHeight - dp(2)).toInt().coerceAtLeast(topY.toInt())
    }

    private fun moveQuip() {
        val tv = quip ?: return
        val p = quipParams ?: return
        positionQuip(tv, p)
        runCatching { wm.updateViewLayout(tv, p) }
    }

    private fun removeQuip() {
        main.removeCallbacks(hideQuip)
        quip?.let { runCatching { wm.removeView(it) } }
        quip = null; quipParams = null
    }

    // =================================================================== notification

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Chat actif", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Affichée tant que le chat est sur l'écran"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CatService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_cat)
            .setContentTitle("${prefs.catName} est sur ton écran")
            .setContentText("Touche le chat pour lui poser une question")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Ranger le chat", stop).build())
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.aalysy.pocketcat.STOP"
        const val ACTION_RELOAD = "com.aalysy.pocketcat.RELOAD"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "pocketcat"
        private const val NOTIF_ID = 42
        private const val GRAVITY = 5200f          // px/s²
        private const val WALK_SPEED = 160f        // px/s
        private const val SLEEP_AFTER_MS = 90_000L

        @Volatile var isRunning = false
    }
}
