package com.aalysy.pocketcat

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.nio.FloatBuffer
import kotlin.concurrent.thread
import kotlin.math.sqrt

object Mic {
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}

/**
 * « Hey Pixel » : détection SUR le téléphone, aucun son n'est enregistré ni envoyé.
 * Chaîne : audio 16 kHz → spectrogramme mel → empreinte vocale (modèles openWakeWord, Apache 2.0)
 * → petit classifieur entraîné pour « Hey Pixel » dit par des francophones (tools/wakeword/).
 * Dans le silence, rien n'est calculé : c'est ce qui préserve la batterie.
 */
class WakeWord(private val context: Context, private val onWake: () -> Unit, private val onError: (String) -> Unit) {

    @Volatile private var active: Session? = null
    val running get() = active != null

    fun start() {
        if (active != null) return
        val s = Session()
        active = s
        s.worker = thread(name = "hey-pixel", isDaemon = true) {
            runCatching { s.listen() }.onFailure {
                if (active === s) { active = null; onError(it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    /** Rend le micro avant de revenir : la reconnaissance vocale en a besoin juste après. */
    fun stop() {
        val s = active ?: return
        active = null
        s.worker?.let { if (it !== Thread.currentThread()) it.join(400) }
    }

    private inner class Session {
        var worker: Thread? = null
        private val env = OrtEnvironment.getEnvironment()

        private fun load(name: String): OrtSession {
            val bytes = context.assets.open("wakeword/$name.onnx").use { it.readBytes() }
            return OrtSession.SessionOptions().use { o ->
                o.setIntraOpNumThreads(1)
                env.createSession(bytes, o)
            }
        }

        private fun run(s: OrtSession, data: FloatArray, vararg shape: Long): FloatArray =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { t ->
                s.run(mapOf(s.inputNames.first() to t)).use { r ->
                    val b = (r[0] as OnnxTensor).floatBuffer
                    FloatArray(b.remaining()).also { b.get(it) }
                }
            }

        @SuppressLint("MissingPermission")
        fun listen() {
            if (!Mic.allowed(context)) throw IllegalStateException("micro non autorisé")
            val mel = load("melspectrogram")
            val emb = load("embedding")
            val cls = load("hey_pixel")
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 2 * 8)
            )
            var fired = false
            try {
                if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("micro indisponible")
                rec.startRecording()
                val pcm = ShortArray(CHUNK)
                val wave = FloatArray(CONTEXT + CHUNK)                       // 30 ms du bloc précédent + 80 ms
                val mels = FloatArray(MEL_FRAMES * MEL_BINS) { 1f }
                val feats = FloatArray(FEATS * EMB)
                val waiting = ArrayDeque<ShortArray>()                       // blocs calmes pas encore calculés
                var filled = 0
                var floor = 80f
                var awake = 0
                var streak = 0
                while (active === this) {
                    var n = 0
                    while (n < CHUNK && active === this) {
                        val r = rec.read(pcm, n, CHUNK - n)
                        if (r < 0) throw IllegalStateException("lecture du micro impossible ($r)")
                        n += r
                    }
                    if (active !== this) break
                    val level = rms(pcm)
                    floor = if (level < floor) floor * 0.8f + level * 0.2f else floor * 1.004f + 0.05f
                    if (level > maxOf(45f, floor * 1.6f)) awake = AWAKE_CHUNKS else if (awake > 0) awake--
                    waiting.addLast(pcm.copyOf())
                    if (awake == 0) {
                        while (waiting.size > FEATS + 10) waiting.removeFirst()
                        continue
                    }
                    while (waiting.isNotEmpty()) {
                        val block = waiting.removeFirst()
                        System.arraycopy(wave, CHUNK, wave, 0, CONTEXT)
                        for (i in 0 until CHUNK) wave[CONTEXT + i] = block[i].toFloat()
                        val m = run(mel, wave, 1, wave.size.toLong())         // 8 images mel
                        System.arraycopy(mels, m.size, mels, 0, mels.size - m.size)
                        for (i in m.indices) mels[mels.size - m.size + i] = m[i] / 10f + 2f
                        val e = run(emb, mels, 1, MEL_FRAMES.toLong(), MEL_BINS.toLong(), 1)
                        System.arraycopy(feats, EMB, feats, 0, feats.size - EMB)
                        System.arraycopy(e, 0, feats, feats.size - EMB, EMB)
                        if (++filled < FEATS) continue
                        val p = run(cls, feats, 1, FEATS.toLong(), EMB.toLong())[0]
                        streak = if (p > THRESHOLD) streak + 1 else 0
                        if (streak >= 2) { fired = true; break }
                    }
                    if (fired) break
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
                mel.close(); emb.close(); cls.close()
            }
            if (fired && active === this) { active = null; onWake() }
        }

        private fun rms(b: ShortArray): Float {
            var s = 0.0
            for (v in b) s += v.toDouble() * v
            return sqrt(s / b.size).toFloat()
        }
    }

    private companion object {
        const val RATE = 16_000
        const val CHUNK = 1280
        const val CONTEXT = 480
        const val MEL_FRAMES = 76
        const val MEL_BINS = 32
        const val FEATS = 16
        const val EMB = 96
        const val AWAKE_CHUNKS = 25          // on continue 2 s après le dernier bruit
        const val THRESHOLD = 0.7f
    }
}

/** Écoute UNE demande avec la reconnaissance vocale du téléphone. À utiliser sur le thread principal. */
class SpeechInput(private val context: Context) {
    private var rec: SpeechRecognizer? = null
    val listening get() = rec != null

    fun listen(onPartial: (String) -> Unit, onResult: (String) -> Unit, onFail: (String) -> Unit) {
        cancel()
        attempt(engines(), onPartial, onResult, onFail)
    }

    /** Google d'abord (le mieux en français), puis le moteur par défaut : sur Xiaomi, celui-ci n'est pas toujours réglé. */
    private fun engines(): List<ComponentName?> {
        val found = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        val google = found.filter { it.packageName == "com.google.android.googlequicksearchbox" } +
            found.filter { it.packageName == "com.google.android.tts" }
        return google + (if (found.isNotEmpty()) listOf(null) else emptyList())
    }

    private fun attempt(
        engines: List<ComponentName?>, onPartial: (String) -> Unit, onResult: (String) -> Unit, onFail: (String) -> Unit,
    ) {
        if (engines.isEmpty()) {
            onFail("Ce téléphone n'a pas de reconnaissance vocale. Installe ou active l'appli Google.")
            return
        }
        val engine = engines.first()
        val r = if (engine != null) SpeechRecognizer.createSpeechRecognizer(context, engine)
        else SpeechRecognizer.createSpeechRecognizer(context)
        rec = r
        var last = ""
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) {
                if (rec !== r) return
                first(b)?.let { last = it; onPartial(it) }
            }
            override fun onResults(b: Bundle?) {
                if (rec !== r) return
                cancel()
                val said = first(b) ?: last
                if (said.isBlank()) onFail("Je n'ai rien entendu 🙉") else onResult(said)
            }
            override fun onError(error: Int) {
                if (rec !== r) return
                cancel()
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        if (last.isNotBlank()) onResult(last) else onFail("Je n'ai rien entendu 🙉")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        onFail("Pas de réseau pour comprendre ta voix 😿")
                    // moteur inutilisable : on essaie le suivant avant d'abandonner
                    else -> if (engines.size > 1) attempt(engines.drop(1), onPartial, onResult, onFail)
                    else onFail(
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                            "L'appli Google n'a pas accès au micro : autorise-la dans les réglages du téléphone."
                        else "La reconnaissance vocale a échoué (erreur $error)."
                    )
                }
            }
            override fun onReadyForSpeech(p: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(v: Float) = Unit
            override fun onBufferReceived(b: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(t: Int, p: Bundle?) = Unit
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        runCatching { r.startListening(i) }.onFailure {
            cancel()
            attempt(engines.drop(1), onPartial, onResult, onFail)
        }
    }

    private fun first(b: Bundle?) =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun cancel() {
        val r = rec ?: return
        rec = null
        runCatching { r.cancel() }
        runCatching { r.destroy() }
    }
}
