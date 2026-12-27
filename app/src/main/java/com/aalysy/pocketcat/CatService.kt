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
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Le chat : fenêtres overlay, physique (gravité, lancer, vacillement), murs et plafond,
 * secousses, jeux, lecture d'écran + questions au LLM, réactions aux messages reçus.
 */
class CatService : Service(), SensorEventListener, Choreographer.FrameCallback {

    private enum class Mode {
        SIT, WALK, FALL, DRAG, SLEEP, THINK, GAME,   // au sol / en l'air
        CROUCH,                                       // se ramasse avant un saut
        CLIMB, CLING,                                 // sur un mur
        HANG, SHIMMY,                                 // au plafond
        HUNT,                                         // jeu de la souris
        MISSION,                                      // déguisé, parti chercher quelque chose
    }

    private enum class Surface { FLOOR, WALL, CEILING }
    private enum class Phase { ARRIVE, LEAVE, AWAY, BACK }
    private enum class Hunt { CHASE, CROUCH, POUNCE, LAND, RESULT }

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

    // état du chat (x, y = coin haut-gauche de sa fenêtre)
    private var mode = Mode.FALL
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var walkDir = 1
    private var walkThenClimb = false
    private var wallRight = true
    private var climbDir = -1             // -1 monte, +1 descend
    private var climbTargetY = 0f
    private var jumpVx = 0f
    private var jumpVy = 0f
    private var modeUntil = 0L
    private var nextIdleAction = 0L
    private var lastInteraction = 0L
    private var nextBlink = 0L
    private var blinkUntil = 0L
    private var overrideFrame: String? = null
    private var overrideUntil = 0L
    private var mood = CatView.MOOD_CALM
    private var moodUntil = 0L
    private var lastFrameNs = 0L
    private var running = false
    private var destroyed = false
    private var panelClosedAt = 0L

    // vacillement (ressort amorti piloté par l'accéléromètre)
    private var theta = 0f
    private var omega = 0f
    private val up = floatArrayOf(0f, 9.81f, 0f)   // « haut » filtré (gravité) dans le repère du téléphone
    private var linX = 0f

    // secousses : le chat sort les griffes
    private var shakeLevel = 0f
    private var shaking = false
    private var calmSince = 0L

    // tactile
    private var downRawX = 0f
    private var downRawY = 0f
    private var grabDx = 0f
    private var grabDy = 0f
    private var dragging = false
    private var petted = false
    private var velocity: VelocityTracker? = null
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    // jeu « attrape-moi »
    private var gameEnds = 0L
    private var gameScore = 0
    private var gameTargetX = 0f
    private var gameSpeed = 0f

    // jeu de la souris
    private var mouse: MouseView? = null
    private var mouseParams: WindowManager.LayoutParams? = null
    private var mouseSprites: MouseSprites? = null
    private var mx = 0f
    private var my = 0f
    private var mouseGrabDx = 0f
    private var mouseGrabDy = 0f
    private var mouseMovedAt = 0L
    private var mouseHiddenUntil = 0L
    private var mouseTeaseUntil = 0L
    private var hunt = Hunt.CHASE
    private var huntT0 = 0L
    private var huntCooldown = 0L
    private var huntFromX = 0f
    private var huntFromY = 0f
    private var huntToX = 0f
    private var huntToY = 0f
    private var huntCaught = false
    private var huntEnds = 0L
    private var dodges = 0
    private var catches = 0

    // mission : arrivée déguisée → tour de magie → monocle qui flotte → retour avec le résultat
    private var magic: MagicView? = null
    private var costume = Costume.DETECTIVE
    private var phase = Phase.ARRIVE
    private var phaseT0 = 0L
    private var missionId = 0
    private var missionResult: Answer? = null
    private var missionQuestion = ""
    private var missionShown = false

    // fenêtres secondaires
    private var panel: View? = null
    private var bubble: View? = null
    private var quip: TextView? = null
    private var quipParams: WindowManager.LayoutParams? = null
    private val hideQuip = Runnable { removeQuip() }

    // fond d'écran vivant : à l'accueil, le dragon prend la place du chat (sauf pendant les jeux)
    private var wasHome = false

    // « invité » : service lancé en touchant le dragon alors que le chat était rangé. Le chat ne s'installe pas,
    // et le service s'arrête quand le dragon a fini et que l'accueil n'est plus à l'écran.
    private var guest = false
        set(v) { field = v; catOut = isRunning && !v }
    private var guestSince = 0L
    private val home get() = World.visible && mode != Mode.GAME && mode != Mode.HUNT
    private val anchorX get() = if (home) World.headX else x + cat.viewWidth / 2f
    private val anchorTop get() = if (home) World.headY else y

    // voix
    private var micReady = false
    private val speech by lazy { SpeechInput(this) }
    private val wake by lazy {
        WakeWord(this, onWake = { main.post { onHeyPixel() } }, onError = { e ->
            main.post { if (!destroyed) say("Je n'entends plus « Hey Pixel » : $e 🙉", 5000) }
        })
    }

    private val themed by lazy { ContextThemeWrapper(this, android.R.style.Theme_Material_Light_NoActionBar) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                pauseLoop(); speech.cancel(); wake.stop()        // écran éteint : il n'écoute plus
            } else { resumeLoop(); syncWake() }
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
            ACTION_DRAGON -> { Power.dragon(this, !prefs.dragonOn); if (!::cat.isInitialized) stopSelf(); return START_NOT_STICKY }
            ACTION_RELOAD -> { if (::cat.isInitialized) reloadLook(); return START_NOT_STICKY }
        }
        if (intent?.action == ACTION_VOICE) {
            // réglage « Hey Pixel » changé dans l'app, chat déjà lancé
            if (::cat.isInitialized) onVoiceSetting() else stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TALK) {
            val first = !::cat.isInitialized
            // ne pas couper un partage d'écran en cours : dans ce cas le micro est déjà pris, ou pas du tout
            if (first || !micReady && grabber?.active != true) goForeground(withScreen = false) else goForeground(grabber?.active == true)
            if (first) { guest = true; guestSince = now(); setupCat(greet = false) }
            main.postDelayed({ if (!destroyed && !speech.listening && mode != Mode.MISSION) talkOrType() }, if (first) 350 else 0)
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)

        // Android 14+ : startForeground(type mediaProjection) AVANT getMediaProjection
        val withScreen = data != null && resultCode != 0
        guest = false
        goForeground(withScreen)

        if (!::cat.isInitialized) setupCat() else if (!home && mode != Mode.MISSION) cat.visibility = View.VISIBLE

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
        syncWake()
        return START_NOT_STICKY
    }

    /** Le type « microphone » ne s'obtient que si l'app est visible au démarrage : on le prend dès que le micro est autorisé. */
    private fun goForeground(withScreen: Boolean) {
        val base = when {
            withScreen -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            else -> 0
        }
        if (Build.VERSION.SDK_INT >= 30 && Mic.allowed(this)) {
            micReady = runCatching {
                startForeground(NOTIF_ID, buildNotification(), base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            }.isSuccess
            if (micReady) return
        } else micReady = Mic.allowed(this)              // Android 10 : pas de type dédié
        runCatching {
            if (base != 0) startForeground(NOTIF_ID, buildNotification(), base) else startForeground(NOTIF_ID, buildNotification())
        }.onFailure {
            // Android 14+ peut refuser de redonner le type « partage d'écran » en cours de route : on garde le chat en vie
            if (!withScreen || Build.VERSION.SDK_INT < 34) throw it
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
    }

    override fun onDestroy() {
        isRunning = false
        catOut = false
        destroyed = true
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        sensorManager?.unregisterListener(this)
        runCatching { unregisterReceiver(screenReceiver) }
        CatBus.onMessage = null
        wake.stop(); speech.cancel()
        World.onTap = null; World.onDoubleTap = null; World.onPower = null; World.hold = false; World.idle()
        grabber?.stop()
        grabber = null
        removePanel(); removeBubble(); removeQuip(); removeMouse(); removeMagic()
        if (::cat.isInitialized) runCatching { wm.removeView(cat) }
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::cat.isInitialized) return
        measureScreen()
        x = x.coerceIn(0f, maxX())
        if (mode == Mode.MISSION) { y = floorY; placeMagic(); return }
        when (surface()) {
            Surface.FLOOR -> if (mode == Mode.SIT || mode == Mode.WALK || mode == Mode.SLEEP) y = floorY else mode = Mode.FALL
            Surface.WALL -> { x = wallX(); y = y.coerceIn(0f, floorY) }
            Surface.CEILING -> y = 0f
        }
    }

    // =================================================================== mise en place

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCat(greet: Boolean = true) {
        sprites = Sprites(this, prefs.skin).also { it.preload() }
        cat = CatView(this, sprites, dp(prefs.size))
        measureScreen()
        x = maxX() - dp(8)
        y = screenH * 0.3f
        mode = Mode.FALL
        lastInteraction = now()

        catParams = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        ).apply { gravity = Gravity.TOP or Gravity.START; this.x = this@CatService.x.toInt(); this.y = this@CatService.y.toInt() }
        cat.setOnTouchListener { _, e -> onCatTouch(e); true }
        wm.addView(cat, catParams)

        sensorManager = getSystemService(SensorManager::class.java)
        val filter = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        registerReceiver(screenReceiver, filter)
        CatBus.onMessage = { msg -> main.post { onMessage(msg) } }
        // toucher = parler, double-tap = panneau (écrire, vérifier une arnaque, jouer)
        World.onTap = {
            when {
                panel != null -> { removePanel(); true }
                now() - panelClosedAt < 900 || speech.listening || mode == Mode.MISSION -> true
                micReady -> { listen(); true }
                else -> false
            }
        }
        World.onDoubleTap = { if (!speech.listening && mode != Mode.MISSION) showPanel() }
        World.onPower = { main.post { if (!destroyed) getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) } }
        resumeLoop()
        if (greet) main.postDelayed({ say("Coucou ! Touche-moi pour me demander quelque chose 🐾", 4000) }, 900)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun reloadLook() {
        abortMission()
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

    private fun maxX() = (screenW - cat.viewWidth).toFloat().coerceAtLeast(0f)
    private fun wallX() = if (wallRight) maxX() else 0f

    private fun surface(): Surface = when (mode) {
        Mode.CLIMB, Mode.CLING -> Surface.WALL
        Mode.HANG, Mode.SHIMMY -> Surface.CEILING
        else -> Surface.FLOOR
    }

    private fun onFloor() = mode == Mode.SIT || mode == Mode.WALK || mode == Mode.SLEEP || mode == Mode.THINK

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
        val atHome = home
        if (atHome != wasHome) {
            wasHome = atHome
            if (atHome) cat.visibility = View.INVISIBLE else if (mode != Mode.MISSION) cat.visibility = View.VISIBLE
            moveQuip()
        }
        if (guest) {
            val playing = mode == Mode.GAME || mode == Mode.HUNT
            if (!playing && mode != Mode.MISSION) cat.visibility = View.INVISIBLE
            if (atHome || playing || mode == Mode.MISSION || mode == Mode.THINK || World.busy || speech.listening ||
                bubble != null || panel != null || quip != null) guestSince = t
            else if (t - guestSince > 3000) { stopSelf(); return }
        }
        World.hold = bubble != null || panel != null || quip != null
        if (atHome && mode != Mode.MISSION) {                // le dragon joue la scène : le chat ne calcule rien
            if (quip != null) moveQuip()
            return
        }

        // --- vacillement : debout par rapport à la vraie gravité, avec du ressort
        val roll = Math.toDegrees(atan2(up[0].toDouble(), up[1].toDouble())).toFloat()
        val upright = ((hypot(up[0], up[1]) - 2f) / 4f).coerceIn(0f, 1f)   // téléphone à plat : pas de cible
        val target = (roll * 0.7f * upright).coerceIn(-40f, 40f)
        val alpha = -55f * (theta - target) - 7f * omega - linX * 14f
        omega += alpha * dt
        theta += omega * dt
        theta = theta.coerceIn(-70f, 70f)

        updateShake(dt, t)

        // --- déplacement
        when (mode) {
            Mode.FALL -> stepFall(dt, t)
            Mode.WALK -> {
                x += walkDir * WALK_SPEED * dt
                if (x <= 0f || x >= maxX()) {
                    x = x.coerceIn(0f, maxX())
                    if (walkThenClimb) {
                        walkThenClimb = false
                        startClimb(right = x >= maxX() / 2f, upward = true)
                    } else walkDir = -walkDir
                }
                if (mode == Mode.WALK && t > modeUntil && !walkThenClimb) { mode = Mode.SIT; scheduleIdle(t) }
            }
            Mode.CROUCH -> if (t > modeUntil) { mode = Mode.FALL; vx = jumpVx; vy = jumpVy }
            Mode.CLIMB -> {
                y += climbDir * CLIMB_SPEED * dt
                if (climbDir < 0 && y <= 0f) {                      // arrivé en haut : passe au plafond
                    y = 0f; startHang(shimmy = true)
                } else if (climbDir < 0 && y <= climbTargetY) {
                    mode = Mode.CLING; modeUntil = t + Random.nextLong(2500, 6000)
                } else if (climbDir > 0 && y >= floorY) {           // redescendu au sol
                    y = floorY; mode = Mode.SIT; scheduleIdle(t)
                }
            }
            Mode.CLING -> if (t > modeUntil && !shaking) {
                when (Random.nextInt(3)) {
                    0 -> { mode = Mode.CLIMB; climbDir = -1; climbTargetY = -1f }       // jusqu'au plafond
                    1 -> { mode = Mode.CLIMB; climbDir = 1 }
                    else -> leaveSurface(jump = true)
                }
            }
            Mode.HANG -> if (t > modeUntil && !shaking) {
                if (Random.nextFloat() < 0.6f) startHang(shimmy = true) else leaveSurface(jump = false)
            }
            Mode.SHIMMY -> {
                x += walkDir * SHIMMY_SPEED * dt
                if (x <= 0f || x >= maxX()) {
                    x = x.coerceIn(0f, maxX())
                    if (Random.nextBoolean()) {                     // redescend par le mur
                        startClimb(right = walkDir > 0, upward = false)
                        y = 0f
                    } else walkDir = -walkDir
                }
                if (mode == Mode.SHIMMY && t > modeUntil) startHang(shimmy = false)
            }
            Mode.GAME -> {
                val dx = gameTargetX - x
                if (abs(dx) < 12f) pickGameTarget() else {
                    walkDir = if (dx > 0) 1 else -1
                    x += walkDir * min(abs(dx), gameSpeed * dt)
                }
                if (t > gameEnds) endGame()
            }
            Mode.HUNT -> stepHunt(dt, t)
            Mode.MISSION -> stepMission(t)
            Mode.SIT -> {
                // téléphone bien penché : le chat glisse vers le bas de la pente
                if (abs(up[0]) > 4.5f && !shaking) {
                    walkDir = if (up[0] < 0) 1 else -1
                    x = (x + walkDir * WALK_SPEED * 1.3f * dt).coerceIn(0f, maxX())
                    lastInteraction = t
                } else if (t > nextIdleAction && panel == null && bubble == null && !shaking) {
                    idleAction(t)
                }
            }
            Mode.SLEEP, Mode.THINK, Mode.DRAG -> Unit
        }
        if (mode == Mode.WALK || mode == Mode.GAME || mode == Mode.SHIMMY || (mode == Mode.SIT && abs(up[0]) > 4.5f)) {
            cat.facingRight = walkDir > 0
        }

        cat.squash += (1f - cat.squash) * min(1f, dt * 9f)
        cat.tiltDeg = when {
            mode == Mode.MISSION -> theta * 0.3f      // il tient mieux debout quand il travaille
            mode == Mode.DRAG -> theta * 0.5f + (vx / 60f).coerceIn(-25f, 25f)
            surface() == Surface.CEILING -> theta * 0.8f + if (mode == Mode.SHIMMY) sin(t / 160.0).toFloat() * 6f else 0f
            else -> theta
        }
        cat.frame = currentFrame(t)
        cat.collarColor = if (t < moodUntil) mood else if (mode == Mode.THINK) CatView.MOOD_THINKING else CatView.MOOD_CALM
        cat.invalidate()

        val nx = x.toInt(); val ny = y.toInt()
        if (nx != catParams.x || ny != catParams.y) {
            catParams.x = nx; catParams.y = ny
            runCatching { wm.updateViewLayout(cat, catParams) }
            moveQuip()
        }
        stepMouseView(t)
    }

    private fun stepFall(dt: Float, t: Long) {
        vy += GRAVITY * dt
        x += vx * dt; y += vy * dt
        val maxX = maxX()
        // lancé contre un mur : il s'y agrippe (griffes dehors)
        if ((x <= 0f || x >= maxX) && abs(vx) > 900f && y < floorY - cat.viewHeight * 0.3f) {
            wallRight = x >= maxX
            x = wallX()
            mode = Mode.CLING; vx = 0f; vy = 0f
            modeUntil = t + Random.nextLong(2500, 5000)
            setOverride("cling_panic_0", 500)
            say(listOf("Agrippé ! 😼", "Griffes dehors !", "Je tiens bon !").random(), 1200)
            return
        }
        if (x < 0f) { x = 0f; vx = -vx * 0.55f }
        if (x > maxX) { x = maxX; vx = -vx * 0.55f }
        // lancé vers le haut : il s'accroche au plafond
        if (y <= 0f) {
            if (vy < -1200f) { y = 0f; vx = 0f; vy = 0f; startHang(shimmy = false); return }
            y = 0f; vy = -vy * 0.4f
        }
        if (y >= floorY) {
            y = floorY
            if (vy > 1400f) {                          // rebond
                cat.squash = 0.7f
                if (vy > 3200f) setOverride("dizzy_stars", 1500)
                vy = -vy * 0.32f; vx *= 0.7f
            } else {
                vy = 0f; vx = 0f
                cat.squash = 0.82f
                if (overrideFrame != "dizzy_stars") setOverride("landing", 350)
                mode = Mode.SIT
                scheduleIdle(t)
            }
        }
        if (abs(vx) > 30f) cat.facingRight = vx > 0
    }

    /** Ce que fait le chat quand il s'ennuie au sol. */
    private fun idleAction(t: Long) {
        if (t - lastInteraction > SLEEP_AFTER_MS) { mode = Mode.SLEEP; scheduleIdle(t); return }
        val r = Random.nextFloat()
        when {
            r < 0.35f -> {
                mode = Mode.WALK
                walkDir = if (Random.nextBoolean()) 1 else -1
                modeUntil = t + Random.nextLong(1500, 4500)
            }
            r < 0.55f -> startJump(vxRange = 900f, power = Random.nextFloat())
            r < 0.80f -> {                               // va grimper au mur le plus proche
                walkThenClimb = true
                walkDir = if (x + cat.viewWidth / 2f > screenW / 2f) 1 else -1
                mode = Mode.WALK
                modeUntil = t + 20_000
            }
            else -> setOverride(listOf("stretch", "happy", "sit").random(), 900)
        }
        scheduleIdle(t)
    }

    private fun startJump(vxRange: Float, power: Float) {
        mode = Mode.CROUCH
        modeUntil = now() + 320
        jumpVx = (Random.nextFloat() - 0.5f) * 2f * vxRange
        jumpVy = -(2200f + 1400f * power)
        cat.facingRight = jumpVx >= 0
    }

    private fun startClimb(right: Boolean, upward: Boolean) {
        wallRight = right
        x = wallX()
        cat.facingRight = right
        mode = Mode.CLIMB
        climbDir = if (upward) -1 else 1
        climbTargetY = if (upward) Random.nextFloat() * floorY * 0.6f else 0f
        if (upward && Random.nextFloat() < 0.4f) climbTargetY = -1f   // jusqu'au plafond
    }

    private fun startHang(shimmy: Boolean) {
        y = 0f
        mode = if (shimmy) Mode.SHIMMY else Mode.HANG
        if (shimmy) walkDir = if (x > maxX() / 2f) -1 else 1
        modeUntil = now() + if (shimmy) Random.nextLong(2000, 5000) else Random.nextLong(2500, 6000)
    }

    /** Quitte le mur ou le plafond. */
    private fun leaveSurface(jump: Boolean) {
        val wasWall = surface() == Surface.WALL
        mode = Mode.FALL
        if (wasWall) {
            vx = (if (wallRight) -1 else 1) * (if (jump) 700f else 250f)
            vy = if (jump) -900f else 0f
            cat.facingRight = !wallRight
        } else { vx = 0f; vy = 0f }
    }

    private fun currentFrame(t: Long): String {
        if (mode == Mode.MISSION) return missionFrame(t)
        val surf = surface()
        // les frames ponctuelles (réactions) sont dessinées au sol : seulement quand il est au sol
        val o = overrideFrame
        if (o != null) {
            if (t < overrideUntil && (surf == Surface.FLOOR || Sprites.anchorOf(o) == Sprites.Anchor.fromSurface(surf))) return o
            if (t >= overrideUntil) overrideFrame = null
        }
        if (shaking) return when (surf) {
            Surface.WALL -> if ((t / 110) % 2 == 0L) "cling_panic_0" else "cling_panic_1"
            Surface.CEILING -> "hang_panic"
            Surface.FLOOR -> if (mode == Mode.FALL || mode == Mode.DRAG) "puff" else "flat_claws"
        }
        return when (mode) {
            Mode.WALK -> Sprites.WALK[((t / 110) % 6).toInt()]
            Mode.GAME -> Sprites.RUN[((t / 70) % 6).toInt()]
            Mode.FALL -> when {
                vy < -500f -> "jump_up"
                vy > 900f -> "jump_fall"
                else -> "jump_air"
            }
            Mode.DRAG -> "grabbed"
            Mode.CROUCH -> "jump_crouch"
            Mode.SLEEP -> "sleep"
            Mode.THINK -> "inspect"
            Mode.CLIMB -> Sprites.CLIMB[((t / 140) % 4).toInt()]
            Mode.CLING -> if ((t / 900) % 2 == 0L) "cling_0" else "cling_1"
            Mode.HANG -> listOf("hang_0", "hang_1", "hang_0", "hang_2")[((t / 700) % 4).toInt()]
            Mode.SHIMMY -> if ((t / 260) % 2 == 0L) "hang_one_0" else "hang_one_1"
            Mode.HUNT -> huntFrame(t)
            Mode.MISSION -> missionFrame(t)
            Mode.SIT -> {
                if (abs(up[0]) > 4.5f) return Sprites.WALK[((t / 90) % 6).toInt()]
                if (t > nextBlink) { blinkUntil = t + 160; nextBlink = t + Random.nextLong(2500, 6000) }
                if (t < blinkUntil) "blink" else "sit"
            }
        }
    }

    private fun scheduleIdle(t: Long) { nextIdleAction = t + Random.nextLong(5000, 12000) }
    private fun setOverride(frame: String, ms: Long) { overrideFrame = frame; overrideUntil = now() + ms }
    private fun setMood(color: Int, ms: Long) { mood = color; moodUntil = now() + ms }
    private fun now() = System.currentTimeMillis()

    private fun haptic(strong: Boolean) {
        val c = if (strong && Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        cat.performHapticFeedback(c)
    }

    // =================================================================== capteurs et secousses

    override fun onSensorChanged(e: SensorEvent) {
        val a = 0.9f
        for (i in 0..2) up[i] = a * up[i] + (1 - a) * e.values[i]
        val lx = e.values[0] - up[0]
        val ly = e.values[1] - up[1]
        val lz = e.values[2] - up[2]
        linX = lx
        val mag = sqrt(lx * lx + ly * ly + lz * lz)
        if (mag > 11f) shakeLevel = (shakeLevel + mag * 0.6f).coerceAtMost(200f)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Secousse : griffes dehors, il s'accroche à ce qu'il peut. Puis il a le tournis. */
    private fun updateShake(dt: Float, t: Long) {
        shakeLevel = (shakeLevel - dt * 45f).coerceAtLeast(0f)
        if (mode == Mode.DRAG || mode == Mode.HUNT || mode == Mode.MISSION) { shaking = false; return }
        if (!shaking && shakeLevel > 30f) {
            shaking = true
            calmSince = 0L
            lastInteraction = t
            overrideFrame = null
            when (mode) {
                Mode.FALL, Mode.CROUCH -> {                   // en l'air : il plante ses griffes dans le mur le plus proche
                    wallRight = x + cat.viewWidth / 2f > screenW / 2f
                    x = wallX(); vx = 0f; vy = 0f
                    y = y.coerceIn(0f, floorY)
                    mode = Mode.CLING
                }
                Mode.CLIMB -> mode = Mode.CLING
                Mode.SHIMMY -> mode = Mode.HANG
                Mode.SLEEP, Mode.WALK, Mode.GAME, Mode.THINK -> { if (mode == Mode.GAME) endGame(); mode = Mode.SIT; y = floorY }
                else -> Unit
            }
            setMood(CatView.MOOD_PANIC, 60_000)
            haptic(strong = true)
            say(listOf("Au secours !! 🙀", "Griffes dehors !!", "Tremblement de terre ?!", "Arrête de secouer !! 😾").random(), 1800)
        } else if (shaking) {
            if (shakeLevel < 10f) {
                if (calmSince == 0L) calmSince = t
                if (t - calmSince > 700) {
                    shaking = false
                    setMood(CatView.MOOD_WORRIED, 2500)
                    when (surface()) {
                        Surface.FLOOR -> { setOverride("dizzy_stars", 1800); say("J'ai la tête qui tourne… 😵‍💫", 1800) }
                        else -> { modeUntil = t + Random.nextLong(1500, 3500); say("Ouf… je ne lâche pas ! 😼", 1500) }
                    }
                }
            } else calmSince = 0L
        }
    }

    // =================================================================== tactile

    private fun onCatTouch(e: MotionEvent) {
        val t = now()
        if (mode == Mode.MISSION) {                   // en mission on ne l'attrape pas ; au retour, un toucher le libère
            if (e.actionMasked == MotionEvent.ACTION_UP && phase == Phase.BACK && missionShown) finishMission()
            return
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX; downRawY = e.rawY
                grabDx = e.rawX - x; grabDy = e.rawY - y
                dragging = false; petted = false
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
                    if (mode == Mode.HUNT) endMouseGame()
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
                    vx = (velocity?.xVelocity ?: 0f).coerceIn(-4500f, 4500f)
                    vy = (velocity?.yVelocity ?: 0f).coerceIn(-5000f, 5000f)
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
        if (onFloor()) setOverride("happy", 1800)
        setMood(CatView.MOOD_HAPPY, 1800)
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
            Mode.HUNT -> say("Bouge la souris, pas moi ! 🐭", 1200)
            Mode.SLEEP -> { mode = Mode.SIT; setOverride("stretch", 900); say("Mmh… quoi ? 😴", 1500) }
            Mode.MISSION -> Unit
            Mode.THINK -> say("Attends, je regarde… 🔍", 1500)
            else -> if (panel != null) removePanel() else if (now() - panelClosedAt > 350) showPanel()
        }
    }

    // =================================================================== jeu « attrape-moi »

    private fun startGame() {
        removePanel(); removeBubble(); endMouseGame()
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
        do { tx = Random.nextFloat() * maxX() } while (abs(tx - x) < screenW * 0.25f && screenW > cat.viewWidth * 2)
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

    // =================================================================== jeu de la souris (comme KubeCat)
    // Le chat chasse la souris, se tapit, bondit et atterrit dessus. L'utilisateur déplace la souris au doigt.

    @SuppressLint("ClickableViewAccessibility")
    private fun startMouseGame() {
        removePanel(); removeBubble()
        if (mode == Mode.GAME) endGame()
        val ms = mouseSprites ?: MouseSprites(this).also { mouseSprites = it }
        val mv = MouseView(this, ms, cat.k)
        mx = screenW / 2f - mv.viewWidth / 2f
        my = screenH * 0.45f
        val p = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        ).apply { gravity = Gravity.TOP or Gravity.START; x = mx.toInt(); y = my.toInt() }
        mv.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { mouseGrabDx = e.rawX - mx; mouseGrabDy = e.rawY - my }
                MotionEvent.ACTION_MOVE -> {
                    val nx = (e.rawX - mouseGrabDx).coerceIn(0f, (screenW - mv.viewWidth).toFloat())
                    val ny = (e.rawY - mouseGrabDy).coerceIn(topY, (screenH - mv.viewHeight).toFloat())
                    if (abs(nx - mx) > 0.5f) mv.facingRight = nx > mx
                    mx = nx; my = ny
                    mouseMovedAt = now()
                }
            }
            true
        }
        wm.addView(mv, p)
        mouse = mv; mouseParams = p
        dodges = 0; catches = 0
        hunt = Hunt.CHASE; huntT0 = now(); huntCooldown = now() + 1200
        huntEnds = now() + 30_000
        mode = Mode.HUNT
        mouseHiddenUntil = 0L; mouseTeaseUntil = 0L
        say("Bouge la souris avec ton doigt pour qu'il ne l'attrape pas ! 30 s 🐭", 2600)
    }

    private fun stepHunt(dt: Float, t: Long) {
        val mv = mouse ?: run { mode = Mode.FALL; return }
        if (t > huntEnds && hunt == Hunt.CHASE) { endMouseGame(); return }
        // point visé : le centre de la souris ; point du chat : ses pattes avant
        val tx = mx + mv.viewWidth / 2f - cat.viewWidth / 2f
        val ty = my + mv.viewHeight - cat.viewHeight
        val dx = tx - x
        val dy = ty - y
        val dist = hypot(dx, dy)
        val el = t - huntT0
        fun go(h: Hunt) { hunt = h; huntT0 = t }
        when (hunt) {
            Hunt.CHASE -> {
                if (abs(dx) > 4f) cat.facingRight = dx > 0
                if (dist < POUNCE_RANGE * cat.k && t > huntCooldown && t > mouseHiddenUntil) { go(Hunt.CROUCH); return }
                val speed = (CHASE_SPEED + 18f * (catches + dodges)) * cat.k
                val step = min(dist, speed * dt)
                if (dist > 0.5f) { x += dx / dist * step; y += dy / dist * step }
            }
            Hunt.CROUCH -> {
                if (abs(dx) > 4f) cat.facingRight = dx > 0
                if (el > 450) {
                    huntFromX = x; huntFromY = y; huntToX = tx; huntToY = ty
                    go(Hunt.POUNCE)
                }
            }
            Hunt.POUNCE -> {
                val u = min(1f, el / 320f)
                x = huntFromX + (huntToX - huntFromX) * u
                y = huntFromY + (huntToY - huntFromY) * u - 120f * cat.k * sin(PI * u).toFloat()
                if (u >= 1f) go(Hunt.LAND)
            }
            Hunt.LAND -> if (el > 250) {
                huntCaught = dist <= CATCH_RADIUS * cat.k
                if (huntCaught) {
                    catches++
                    mouseHiddenUntil = t + 1300
                    setMood(CatView.MOOD_HAPPY, 1300)
                    say("Attrapée ! 🐭 ($catches)", 1200)
                } else {
                    dodges++
                    mouseTeaseUntil = t + 900
                    say(listOf("Raté… 😾", "Elle est rapide !", "Grrr…").random(), 900)
                }
                go(Hunt.RESULT)
            }
            Hunt.RESULT -> if (el > (if (huntCaught) 1300 else 900)) {
                huntCooldown = t + 700
                if (huntCaught) {                       // la souris réapparaît loin du chat
                    mx = if (x > screenW / 2f) dp(16).toFloat() else (screenW - mv.viewWidth - dp(16)).toFloat()
                    my = (topY + Random.nextFloat() * (screenH * 0.6f)).coerceAtMost((screenH - mv.viewHeight).toFloat())
                }
                go(Hunt.CHASE)
            }
        }
        x = x.coerceIn(0f, maxX())
        y = y.coerceIn(0f, floorY)
    }

    private fun huntFrame(t: Long): String = when (hunt) {
        Hunt.CHASE -> {
            val mv = mouse
            val far = mv != null && hypot(mx - x, my - y) > screenW * 0.45f
            if (far) "dash" else Sprites.RUN[((t / 70) % 6).toInt()]
        }
        Hunt.CROUCH -> if ((t / 120) % 2 == 0L) "hunt_0" else "hunt_1"
        Hunt.POUNCE -> "pounce"
        Hunt.LAND -> "pounce_land"
        Hunt.RESULT -> if (huntCaught) "caught" else "missed"
    }

    private fun stepMouseView(t: Long) {
        val mv = mouse ?: return
        val p = mouseParams ?: return
        val hidden = t < mouseHiddenUntil
        mv.visibility = if (hidden && hunt != Hunt.RESULT) View.INVISIBLE else View.VISIBLE
        mv.frame = when {
            hidden -> "dizzy"
            t < mouseTeaseUntil -> "tease"
            hunt == Hunt.CROUCH || hunt == Hunt.POUNCE -> "scared"
            t - mouseMovedAt < 150 -> MouseSprites.RUN[((t / 90) % 4).toInt()]
            else -> "look"
        }
        // pendant la capture la souris reste visible (étourdie) sous le chat, puis disparaît
        if (hidden && hunt == Hunt.RESULT && t - huntT0 > 500) mv.visibility = View.INVISIBLE
        mv.invalidate()
        val nx = mx.toInt(); val ny = my.toInt()
        if (nx != p.x || ny != p.y) {
            p.x = nx; p.y = ny
            runCatching { wm.updateViewLayout(mv, p) }
        }
    }

    private fun endMouseGame() {
        if (mouse == null) return
        removeMouse()
        if (mode == Mode.HUNT) { mode = Mode.FALL; vx = 0f; vy = 0f }
        val best = prefs.bestDodges
        val msg = if (dodges > best && dodges > 0) { prefs.bestDodges = dodges; "Record ! La souris a esquivé $dodges fois 🏆 (attrapée $catches fois)" }
        else "Souris : $dodges esquives · Chat : $catches prises 🐭"
        setMood(if (catches > dodges) CatView.MOOD_HAPPY else CatView.MOOD_WORRIED, 2500)
        say(msg, 3500)
    }

    private fun removeMouse() {
        mouse?.let { runCatching { wm.removeView(it) } }
        mouse = null; mouseParams = null
    }

    // =================================================================== missions

    /** Écoute « Hey Pixel » si c'est activé et que personne d'autre n'a besoin du micro. */
    private fun syncWake() {
        if (destroyed) return
        if (prefs.wakeWord && micReady && running && !speech.listening) wake.start() else wake.stop()
    }

    private fun onVoiceSetting() {
        if (prefs.wakeWord && !micReady) {
            if (grabber?.active == true) {                 // changer de type ici couperait le partage d'écran
                say("Range-moi puis réveille-moi pour que je t'entende 🎙️", 6000); return
            }
            goForeground(withScreen = false)
        }
        syncWake()
        if (prefs.wakeWord && micReady) say("Je t'écoute ! Dis « Hey Pixel » 👂", 4000)
    }

    /** Micro refusé : on ouvre le panneau pour écrire. */
    private fun talkOrType() { if (micReady) listen() else showPanel() }

    private fun onHeyPixel() {
        if (destroyed || speech.listening) return
        if (mode == Mode.MISSION) {
            if (phase == Phase.BACK && missionShown) finishMission() else { syncWake(); return }
        }
        listen()
    }

    /** Le chat dresse l'oreille, montre ce qu'il comprend au fil des mots, puis s'exécute. */
    private fun listen() {
        if (!micReady) {
            say("Je n'ai pas accès au micro. Ouvre PocketCat et active « Hey Pixel » 🎙️", 5000); return
        }
        wake.stop()
        removePanel(); removeBubble()
        if (mode == Mode.GAME) endGame()
        endMouseGame()
        if (mode == Mode.SLEEP || mode == Mode.WALK) { mode = Mode.SIT; y = floorY }
        lastInteraction = now()
        haptic(strong = false)
        setOverride("present", 15_000); setMood(CatView.MOOD_THINKING, 15_000)
        World.listen()
        say("Oui ? Je t'écoute 👂", 15_000)
        speech.listen(
            onPartial = { say("« $it »", 15_000) },
            onResult = { heard(); onSpoken(it) },
            onFail = { heard(); say(it, 4000) },
        )
    }

    private fun heard() {
        World.idle()
        overrideFrame = null; moodUntil = 0L
        removeQuip()
        main.postDelayed({ syncWake() }, 600)              // laisse le micro se libérer
    }

    private fun onSpoken(said: String) {
        val request = Missions.stripWake(said, prefs.catName)
        if (request.isEmpty()) { say("Oui ? Dis-moi ce que je dois chercher 🐾", 2500); return }
        if (WhatsApp.isRequest(request)) { prepareMessage(request); return }
        val c = Missions.costumeFor(request)
        if (c != null) startMission(request, c) else askBrain(request, grabber?.active == true)
    }

    // =================================================================== messages WhatsApp

    private fun prepareMessage(request: String) {
        abortMission()
        removeBubble(); removeQuip()
        if (mode == Mode.GAME) endGame()
        endMouseGame()
        if (!WhatsApp.installed(this, WhatsApp.APP) && !WhatsApp.installed(this, WhatsApp.BUSINESS)) {
            say("Je ne trouve pas WhatsApp sur ce téléphone 😿", 4000); return
        }
        if (onFloor()) { mode = Mode.THINK; y = floorY }
        lastInteraction = now()
        World.think()
        say("J'écris ton message… ✍️", 30_000)
        worker.execute {
            val m = (if (prefs.hasKey()) runCatching { brain.compose(request) }.getOrNull() else null)
                ?: WhatsApp.parseLocally(request)
            val found = if (m.text.isBlank()) emptyList() else WhatsApp.find(this, m.to)
            main.post { showMessage(m, found) }
        }
    }

    /** Il grimpe sur le bord, en haut : en bas il cacherait le champ de texte. */
    private fun perch() {
        wallRight = true
        x = wallX(); y = floorY * 0.2f; vx = 0f; vy = 0f
        cat.facingRight = true
        mode = Mode.CLING
        modeUntil = now() + 60_000
    }

    private fun showMessage(m: Outgoing, found: List<Contact>) {
        removeQuip()
        if (mode == Mode.THINK) { mode = Mode.SIT; scheduleIdle(now()) }
        if (m.text.isBlank()) {
            World.idle()
            say("Je dois écrire quoi ? Dis par exemple « envoie un message à Awa pour lui dire que j'arrive » ✍️", 7000)
            return
        }
        setOverride("present", 4000); setMood(CatView.MOOD_HAPPY, 6000); World.react("content")
        val note = when {
            found.isNotEmpty() || m.to.isBlank() -> null
            !WhatsApp.contactsAllowed(this) -> "Pour que je trouve « ${m.to} » tout seul, autorise les contacts dans PocketCat."
            else -> "Je ne trouve pas « ${m.to} » dans tes contacts."
        }
        fun go(i: Intent) {
            runCatching { startActivity(i) }
                .onSuccess { removeBubble(); perch() }
                .onFailure { say("Je n'arrive pas à ouvrir WhatsApp 😿", 3000) }
        }
        showBubble(MessageCard(
            themed, prefs.catName, (if (home) World.face("happy") else null) ?: sprites.get("present"), cat.collarColor, m, found, note,
            onSend = { go(WhatsApp.chat(it, m.text)) },
            onPick = { go(WhatsApp.pick(this, m.text)) },
            onClose = { removeBubble() },
        ).build(), tail = true)
    }

    private fun startMission(request: String, c: Costume) {
        removePanel(); removeBubble(); removeQuip()
        if (mode == Mode.GAME) endGame()
        endMouseGame(); removeQuip()
        removeMagic()
        val mv = MagicView(this, cat.k)
        costume = c
        missionResult = null
        missionShown = false
        missionQuestion = request
        overrideFrame = null; shaking = false
        vx = 0f; vy = 0f; y = floorY                   // un tour de magie suffit pour descendre du plafond
        cat.facingRight = true; cat.squash = 1f
        mode = Mode.MISSION
        magic = mv
        runCatching { wm.addView(mv, magicParams(mv)) }
        enter(Phase.ARRIVE)
        setMood(CatView.MOOD_THINKING, 120_000)
        lastInteraction = now()
        val id = ++missionId
        worker.execute {
            val r = runCatching { brain.search(request) }.getOrElse {
                Answer("ERREUR", "Mission interrompue", it.message ?: "Erreur réseau", emptyList(), emptyList(), "perplexe")
            }
            main.post { if (id == missionId && mode == Mode.MISSION) missionResult = r }
        }
    }

    private fun enter(p: Phase) {
        phase = p; phaseT0 = now()
        when (p) {
            Phase.ARRIVE -> World.missionArrive()
            Phase.LEAVE -> World.missionLeave()
            Phase.AWAY -> World.missionAway()
            Phase.BACK -> World.missionBack(missionResult?.verdict == "TROUVE")
        }
    }

    private fun stepMission(t: Long) {
        val el = t - phaseT0
        when (phase) {
            Phase.ARRIVE -> {
                if (el > 900 && quip == null) say("Une mission ? Je mène l'enquête 🔍", 2600)
                if (el > 3400) { removeQuip(); enter(Phase.LEAVE) }
            }
            Phase.LEAVE -> if (el > LEAVE_MS + SMOKE_MS) enter(Phase.AWAY)
            Phase.AWAY -> if (missionResult == null) {
                if (home && quip == null && el > 600) say("Je survole le web… 🌋", 6000)
            } else if (el > 1200) {
                removeQuip()
                val ok = missionResult?.verdict == "TROUVE"
                setMood(if (ok) CatView.MOOD_HAPPY else CatView.MOOD_WORRIED, 12_000)
                enter(Phase.BACK)
            }
            Phase.BACK -> {
                if (!missionShown && el > 1900) {
                    missionShown = true
                    missionResult?.let { showAnswer(it, missionQuestion) }
                }
                // il garde sa tenue tant que la réponse est ouverte, 20 s au plus
                if (missionShown && (el > 20_000 || (bubble == null && el > 4500))) { finishMission(); return }
            }
        }
        val e = now() - phaseT0
        // instant où commence le nuage de la phase en cours (LEAVE : après le tour de cape)
        val puff = when (phase) {
            Phase.ARRIVE, Phase.BACK -> e
            Phase.LEAVE -> e - LEAVE_MS
            Phase.AWAY -> -1L
        }
        magic?.let {
            it.visibility = if (home) View.INVISIBLE else View.VISIBLE       // le dragon s'envole, sans fumée
            it.smokeFrame = when {
                puff < 0 || puff >= SMOKE_MS -> -1
                puff < 100 -> 0
                puff < 220 -> 1
                puff < 500 -> 2
                else -> 3
            }
            it.searching = phase == Phase.AWAY || (phase == Phase.LEAVE && puff > 450) || (phase == Phase.BACK && puff < 220)
            it.clock = t
            it.invalidate()
        }
        val hidden = when (phase) {
            Phase.LEAVE -> puff > 260
            Phase.AWAY -> true
            Phase.BACK -> puff < 260
            Phase.ARRIVE -> false
        }
        cat.visibility = if (hidden || home) View.INVISIBLE else View.VISIBLE
    }

    private fun missionFrame(t: Long): String {
        val el = t - phaseT0
        fun pick(row: String, vararg until: Int): String {
            val i = until.indexOfFirst { el < it }
            return costume.frame(row, if (i < 0) until.size else i)
        }
        return when (phase) {
            // la fumée couvre le chat à 260 ms : c'est là qu'il change de tenue
            Phase.ARRIVE -> if (el < 260) "sit" else pick("arrive", 1000, 1800, 2600)
            Phase.LEAVE -> pick("depart", 500, 900, 1250)
            Phase.AWAY -> costume.frame("depart", 3)
            Phase.BACK -> if (missionResult?.verdict == "TROUVE") pick("succes", 900, 1700, 2900)
            else pick("echec", 1100, 2600, 3800)
        }
    }

    private fun finishMission() {
        if (mode != Mode.MISSION) return
        abortMission()
        setOverride("happy", 1200)
    }

    /** Arrête la mission et ignore une réponse qui arriverait plus tard. */
    private fun abortMission() {
        missionId++
        removeMagic()
        if (mode != Mode.MISSION) return
        World.idle()
        cat.visibility = if (World.visible) View.INVISIBLE else View.VISIBLE
        moodUntil = 0L
        mode = Mode.SIT; y = floorY
        scheduleIdle(now())
    }

    private fun magicParams(mv: MagicView) = overlayParams(
        mv.side, mv.side,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // centré sur le chat debout (≈ 275 px de sprite de haut)
        x = (this@CatService.x + cat.viewWidth / 2f - mv.side / 2f).toInt()
        y = (this@CatService.y + cat.viewHeight - 140f * cat.k - mv.side / 2f).toInt()
    }

    private fun placeMagic() { magic?.let { runCatching { wm.updateViewLayout(it, magicParams(it)) } } }

    private fun removeMagic() {
        magic?.let { runCatching { wm.removeView(it) } }
        magic = null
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

        fun ask(q: String) {
            val request = Missions.stripWake(q, prefs.catName)
            if (request.isEmpty()) return
            removePanel()
            if (WhatsApp.isRequest(request)) { prepareMessage(request); return }
            val c2 = Missions.costumeFor(request)
            if (c2 != null) startMission(request, c2) else askBrain(request, screenBox.isChecked)
        }

        val quick = LinearLayout(c).apply { setPadding(0, c.dp(10), 0, c.dp(6)) }
        listOf(
            "🔍 C'est quoi ?" to "C'est quoi ce que je regarde ? Explique-moi simplement.",
            "✅ C'est vrai ?" to "Est-ce que ce que je vois à l'écran est vrai ? Vérifie.",
            "🤖 Fait par IA ?" to "Est-ce que cette image ou cette vidéo a été générée par IA ? Donne des indices.",
        ).forEachIndexed { i, (label, q) ->
            quick.addView(c.chip(label) { ask(q) }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i > 0) marginStart = c.dp(6)
            })
        }
        root.addView(quick)
        root.addView(c.chip("🚨 Arnaque ? Vérifier le message à l'écran", Color.parseColor("#7C3AED"), Color.WHITE) {
            removePanel(); checkScreen()
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = c.dp(8) })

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
        inputRow.addView(c.chip("🎙️") { removePanel(); listen() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        inputRow.addView(c.chip("➤", Color.parseColor("#7C3AED"), Color.WHITE) { send() },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(8) })
        root.addView(c.chip("🕵️ Mission : trouve-moi…", Color.parseColor("#F5E6D3"), Color.parseColor("#6B3F1D")) {
            input.setText("Trouve-moi ")
            input.setSelection(input.text.length)
            input.requestFocus()
            getSystemService(InputMethodManager::class.java)?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = c.dp(8) })
        root.addView(inputRow)
        root.addView(screenBox)

        val play = LinearLayout(c).apply { setPadding(0, c.dp(4), 0, 0) }
        play.addView(c.chip("🐭 Souris", Color.parseColor("#DCFCE7"), Color.parseColor("#166534")) { startMouseGame() },
            LinearLayout.LayoutParams(0, -2, 1f))
        play.addView(c.chip("🎾 Attrape", Color.parseColor("#FEF3C7"), Color.parseColor("#92400E")) { startGame() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = c.dp(6) })
        play.addView(c.chip("🦘", Color.parseColor("#E0F2FE"), Color.parseColor("#075985")) {
            removePanel()
            if (onFloor()) startJump(vxRange = 700f, power = 1f) else leaveSurface(jump = true)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(6) })
        play.addView(c.chip("💤", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) {
            removePanel()
            if (onFloor()) { mode = Mode.SLEEP; y = floorY } else say("Je ne dors pas accroché ! 🙀", 1500)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(6) })
        play.addView(c.chip("⚙️", Color.parseColor("#F1F5F9"), Color.parseColor("#334155")) {
            removePanel()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.dp(6) })
        root.addView(play)
        root.addView(powerRow(c))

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

    /** Tout éteindre d'ici, sans passer par l'app. */
    private fun powerRow(c: Context): View {
        val fill = Color.parseColor("#F1F5F9")
        val ink = Color.parseColor("#334155")
        val row = LinearLayout(c).apply { setPadding(0, c.dp(8), 0, 0) }
        fun add(v: View) = row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (row.childCount > 0) marginStart = c.dp(6) })
        val dragon = runCatching { DragonWallpaper.isSet(this) }.getOrDefault(false)
        if (!guest) add(c.chip(if (dragon) "⏻ Chat" else "⏻ Ranger le chat", fill, ink) { removePanel(); stopSelf() })
        if (dragon) {
            val on = prefs.dragonOn
            add(c.chip(if (on) "⏻ Dragon" else "🐉 Rallumer", fill, ink) {
                removePanel(); Power.dragon(this, !on)
                say(if (on) "Dragon éteint. Pour le rallumer : ce panneau, la notification ou le volet du haut." else "Le dragon est de retour 🐉", 4000)
            })
            var sure = false
            add(c.chip("🖼️ Retirer", fill, ink) { v ->
                if (sure) { removePanel(); Power.removeWallpaper(this) }
                else { sure = true; (v as TextView).text = "Sûr ?"; v.setTextColor(Color.parseColor("#B91C1C")) }
            })
        }
        return row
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
        abortMission()
        removeBubble(); removeQuip()
        if (mode == Mode.GAME) endGame()
        endMouseGame()
        if (onFloor()) { mode = Mode.THINK; y = floorY }
        World.think()
        lastInteraction = now()
        val g = grabber
        if (useScreen && g != null && g.active) {
            // On masque le chat le temps de la capture, sinon il se voit lui-même
            cat.visibility = View.INVISIBLE
            main.postDelayed({
                worker.execute {
                    val grab = runCatching { g.grab() }.getOrElse { ScreenGrabber.Grab(null, it.message ?: "erreur") }
                    main.post { cat.visibility = if (home) View.INVISIBLE else View.VISIBLE }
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

    /**
     * « Arnaque ? » : le chat lit lui-même l'écran (OCR sur le téléphone), analyse le texte et les liens
     * en local, puis demande l'avis de l'IA sur le TEXTE seul (peu coûteux). On ne touche jamais au message.
     */
    private fun checkScreen() {
        val g = grabber
        if (g == null || !g.active) {
            say("Je ne vois pas ton écran 🙈 Fais une capture du message et partage-la-moi (Partager → Vérifier avec PocketCat).", 6000)
            return
        }
        removeBubble(); removeQuip()
        if (mode == Mode.GAME) endGame()
        endMouseGame()
        if (onFloor()) { mode = Mode.THINK; y = floorY }
        cat.visibility = View.INVISIBLE
        main.postDelayed({
            worker.execute {
                val grab = runCatching { g.grab(maxSide = 2000, asBitmap = true) }
                    .getOrElse { ScreenGrabber.Grab(null, it.message ?: "erreur") }
                main.post { cat.visibility = if (home) View.INVISIBLE else View.VISIBLE }
                val bmp = grab.bitmap
                if (bmp == null) {
                    main.post {
                        if (mode == Mode.THINK) { mode = Mode.SIT; scheduleIdle(now()) }
                        showAnswer(Answer("ERREUR", "Je ne vois pas ton écran", "${grab.error}. Range-moi puis relance-moi depuis l'app.",
                            emptyList(), emptyList(), "perplexe"), "")
                    }
                    return@execute
                }
                val text = runCatching { Ocr.read(bmp) }.getOrDefault("")
                bmp.recycle()
                val a = ScamCheck.analyze(text)
                main.post {
                    if (mode == Mode.THINK && !prefs.hasKey()) { mode = Mode.SIT; scheduleIdle(now()) }
                    showLocalVerdict(a, text.isNotBlank())
                }
                if (prefs.hasKey() && text.isNotBlank()) {
                    main.post { say("Je vérifie plus en détail… 🔍", 30_000) }
                    val question = buildString {
                        append("Voici le texte lu sur mon écran (message, SMS, mail ou publication). ")
                        append("Est-ce une arnaque, une fausse info ou une pub déguisée ? Dis-moi quoi faire.\n")
                        if (a.reasons.isNotEmpty()) append("Indices repérés automatiquement : ${a.reasons.joinToString("; ")}.\n")
                        append("Texte lu à l'écran :\n\"\"\"\n${text.take(3500)}\n\"\"\"\n")
                        append("Ne visite pas les liens suspects : vérifie la réputation des domaines et les arnaques connues.")
                    }
                    runBrain(question, null)
                }
            }
        }, 320)
    }

    private fun showLocalVerdict(a: ScamCheck.Analysis, sawText: Boolean) {
        val (verdict, title, frame, color) = when (a.level) {
            ScamCheck.Level.DANGER -> Quad("ARNAQUE", "Arnaque très probable !", "panic", CatView.MOOD_PANIC)
            ScamCheck.Level.SUSPECT -> Quad("SUSPECT", "Ça sent l'arnaque", "worried", CatView.MOOD_WORRIED)
            ScamCheck.Level.PRUDENCE -> Quad("INCERTAIN", "Un détail me gêne", "confused", CatView.MOOD_WORRIED)
            ScamCheck.Level.RAS -> Quad("INFO", if (sawText) "Rien de louche repéré" else "Je n'ai pas réussi à lire l'écran", "inspect", CatView.MOOD_CALM)
        }
        setOverride(frame, 3500); setMood(color, 6000)
        if (a.level == ScamCheck.Level.DANGER) haptic(strong = true)
        val body = when {
            !sawText -> "Ouvre le message en entier à l'écran puis redemande-moi. Tu peux aussi m'envoyer une capture (Partager → Vérifier avec PocketCat)."
            a.reasons.isEmpty() -> "Aucun signe d'arnaque connu dans ce que je vois. Ça ne garantit pas que c'est sûr : en cas de doute, passe par l'appli ou le site officiel."
            else -> "Ce message " + a.reasons.take(4).joinToString(", ") + "."
        }
        val advice = if (a.level >= ScamCheck.Level.SUSPECT) listOf(
            "Ne touche pas au lien, ne donne aucun code ni coordonnées bancaires.",
            "Passe toi-même par l'appli ou le site officiel (banque, La Poste, impôts…).",
            "Signale le SMS en le transférant gratuitement au 33700, puis supprime-le.",
        ) else emptyList()
        val sites = a.links.filter { it.score > 0 }.map { "⚠️ " + it.host }
        showAnswer(Answer(verdict, title, body, advice + sites, emptyList(), when (a.level) {
            ScamCheck.Level.DANGER -> "panique"; ScamCheck.Level.SUSPECT -> "inquiet"
            ScamCheck.Level.PRUDENCE -> "perplexe"; ScamCheck.Level.RAS -> "content"
        }), "")
    }

    private data class Quad(val verdict: String, val title: String, val frame: String, val color: Int)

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
        if (mode != Mode.MISSION) { setOverride(frame, 4000); setMood(color, 6000); World.react(a.mood) }
        if (a.mood == "panique") haptic(strong = true)

        val retry = if (a.verdict == "ERREUR" && question.isNotBlank()) ({
            removeBubble()
            val again = Missions.costumeFor(question)
            if (again != null) startMission(question, again) else askBrain(question, grabber?.active == true)
        }) else null
        val dragon = if (!home) null else World.face(when {
            a.verdict == "TROUVE" -> "scroll"
            a.mood == "panique" -> "growl"
            a.mood == "inquiet" || a.verdict == "ERREUR" || a.verdict == "RIEN" -> "worried"
            else -> "sit"
        })
        val face = dragon ?: sprites.get(if (mode == Mode.MISSION) costume.frame(if (a.verdict == "TROUVE") "succes" else "echec", 1) else frame)
        showBubble(AnswerCard(themed, a, prefs.catName, face, cat.collarColor, (screenH * 0.34f).toInt(), object : AnswerCard.Actions {
            override fun close() = removeBubble()
            override fun open(url: String) = openUrl(url)
            override fun again() { removeBubble(); showPanel() }
            override fun retry() = retry
            override fun copy() {
                val clip = buildString {
                    append(listOf(a.key, a.title, a.text).filter { it.isNotBlank() }.joinToString("\n"))
                    a.sources.forEach { append("\n${it.second}") }
                }
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("PocketCat", clip))
                say("Copié 📋", 1000)
            }
        }).build(), tail = true)
    }

    /** [tail] : la carte sort du chat, comme une bulle de BD, quand il est au sol. Sinon elle s'affiche en haut. */
    private fun showBubble(content: View, tail: Boolean = false) {
        if (destroyed) return
        removeBubble()
        removeQuip()
        val c = themed
        val head = if (home) World.headY else y + cat.viewHeight - 292f * cat.k           // au-dessus de la tête : chat debout ≈ 285 px de sprite
        val low = tail && (home || (surface() == Surface.FLOOR && mode != Mode.FALL))
        val center = anchorX
        val wrapper = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false; clipChildren = false
            setPadding(dp(12), dp(12), dp(12), if (low) 0 else dp(16))     // place pour l'ombre
            addView(content, LinearLayout.LayoutParams(-1, -2))
            if (low) addView(TailView(c), LinearLayout.LayoutParams(dp(26), dp(14)).apply {
                leftMargin = (center - dp(12) - dp(13)).toInt().coerceIn(dp(24), (screenW - dp(24 + 24 + 26)).coerceAtLeast(dp(24)))
                topMargin = -dp(1)
            })
        }
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.y = if (low) {
            wrapper.measure(
                View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            (head - wrapper.measuredHeight).toInt().coerceAtLeast(topY.toInt())
        } else (topY + dp(4)).toInt()
        // « Voir les détails » agrandit la carte : elle doit monter, pas recouvrir le chat
        if (low) wrapper.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val ny = (head - (bottom - top)).toInt().coerceAtLeast(topY.toInt())
            if (ny != params.y && bubble === v) {
                params.y = ny
                v.post { if (bubble === v) runCatching { wm.updateViewLayout(v, params) } }
            }
        }
        wm.addView(wrapper, params)
        bubble = wrapper
        content.apply {                                     // elle « pousse » depuis le chat
            alpha = 0f; scaleX = 0.92f; scaleY = 0.92f
            pivotX = center; pivotY = if (low) measuredHeight.toFloat() else 0f
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(1.4f)).start()
        }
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
        val suspicious = m.score >= 2
        if (mode == Mode.SIT || mode == Mode.WALK) { mode = Mode.FALL; vy = -1500f }
        if (mode == Mode.MISSION && !suspicious) return       // pas de distraction en mission
        if (mode == Mode.MISSION) abortMission()              // une arnaque passe avant tout
        setOverride(if (suspicious) "panic" else "present", 2500)
        lastInteraction = now()
        if (!suspicious) {
            setMood(CatView.MOOD_HAPPY, 2500)
            say("📩 ${m.app}${if (m.sender.isNotBlank()) " — ${m.sender}" else ""}", 3500)
            return
        }
        setMood(CatView.MOOD_PANIC, 8000); World.react("panique")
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
            text = "Ce message " + m.reasons.take(3).joinToString(", ") + ". Ne clique sur aucun lien et ne donne aucun code avant d'être sûr."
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
        p.x = (anchorX - w / 2f).toInt().coerceIn(dp(4), (screenW - w - dp(4)).coerceAtLeast(dp(4)))
        p.y = (anchorTop - tv.measuredHeight - dp(2)).toInt().coerceAtLeast(topY.toInt())
    }

    private fun moveQuip() {
        val tv = quip ?: return
        val p = quipParams ?: return
        val ox = p.x; val oy = p.y; val ow = tv.measuredWidth
        positionQuip(tv, p)
        if (p.x == ox && p.y == oy && tv.measuredWidth == ow && tv.isLaidOut) return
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
            .apply {
                if (runCatching { DragonWallpaper.isSet(this@CatService) }.getOrDefault(false)) {
                    val dragon = PendingIntent.getService(this@CatService, 2,
                        Intent(this@CatService, CatService::class.java).setAction(ACTION_DRAGON), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, if (prefs.dragonOn) "Éteindre le dragon" else "Rallumer le dragon", dragon).build())
                }
            }
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.aalysy.pocketcat.STOP"
        const val ACTION_RELOAD = "com.aalysy.pocketcat.RELOAD"
        const val ACTION_TALK = "com.aalysy.pocketcat.TALK"
        const val ACTION_DRAGON = "com.aalysy.pocketcat.DRAGON"
        const val ACTION_VOICE = "com.aalysy.pocketcat.VOICE"
        private const val LEAVE_MS = 1600L         // salut, canne, cape
        private const val SMOKE_MS = 720L
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "pocketcat"
        private const val NOTIF_ID = 42
        private const val GRAVITY = 5200f          // px/s²
        private const val WALK_SPEED = 160f        // px/s
        private const val CLIMB_SPEED = 220f       // px/s
        private const val SHIMMY_SPEED = 150f      // px/s
        private const val CHASE_SPEED = 260f       // px de sprite/s (multiplié par l'échelle du chat)
        private const val POUNCE_RANGE = 230f      // px de sprite
        private const val CATCH_RADIUS = 95f       // px de sprite
        private const val SLEEP_AFTER_MS = 90_000L

        @Volatile var isRunning = false

        /** Le chat est vraiment sorti (pas seulement le service, prêté au dragon). */
        @Volatile var catOut = false
    }
}
