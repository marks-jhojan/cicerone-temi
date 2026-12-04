package io.github.marks_jhojan.cicerone.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.math.sqrt

/**
 * Micrófono de la app: palabra de activación «Hola robot» y dictado de la pregunta.
 *
 * - Palabra de activación: siempre con Vosk (offline) y una gramática cerrada
 *   ["hola robot", "[unk]"], que solo reconoce esa frase y descarta el resto como ruido.
 * - Dictado: [Engine.AUTO] usa el reconocedor de Android si el robot tiene uno (Google) y cae a
 *   Vosk si falla por red/servicio; [Engine.VOSK] y [Engine.ANDROID] fuerzan uno para pruebas.
 *
 * Un solo hilo de captura (AudioRecord 16 kHz mono) alimenta al reconocedor activo, así el
 * micrófono nunca se abre dos veces. Nunca se escucha mientras Temi habla (lo controla MainActivity).
 */
class SpeechInput(context: Context, private val models: VoskModelStore) {

    enum class Engine { AUTO, VOSK, ANDROID }

    interface DictationListener {
        /** El modelo de voz todavía se está preparando (primer arranque: copia ~50 MB). */
        fun onPreparing() {}
        fun onListening(engine: String) {}
        fun onLevel(level: Float) {}
        fun onPartial(text: String) {}
        fun onFinal(text: String)
        fun onError(message: String)
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    var engine: Engine = Engine.AUTO

    // ---- Diagnóstico ----
    @Volatile var lastTranscript: String = "-"; private set
    @Volatile var lastEngineUsed: String = "-"; private set
    @Volatile var lastError: String = "-"; private set
    @Volatile var wakeCount: Int = 0; private set
    /** Nivel máximo (0..1) del micrófono en la última ventana: 0 constante = micrófono mudo/ocupado. */
    @Volatile var recentPeak: Float = 0f; private set
    @Volatile var micStatus: String = "cerrado"; private set
    private var androidFailed = false

    val hasPermission: Boolean
        get() = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    val androidAvailable: Boolean
        get() = runCatching { SpeechRecognizer.isRecognitionAvailable(app) }.getOrDefault(false)

    val isDictating: Boolean get() = dictation != null

    // ---------------- Estado del hilo de captura ----------------
    private enum class Mode { WAKE, DICTATION }

    @Volatile private var mode: Mode = Mode.WAKE
    @Volatile private var running = false
    private var thread: Thread? = null
    private var onWake: (() -> Unit)? = null
    private var wakeEnabled = false
    private var dictation: DictationListener? = null
    private var androidRecognizer: SpeechRecognizer? = null

    // ================= Palabra de activación =================

    /** Escucha «Hola robot» en segundo plano hasta [stopWakeWord]. No hace nada sin permiso o sin modelo. */
    fun startWakeWord(onWake: () -> Unit) {
        this.onWake = onWake
        val already = wakeEnabled && running && mode == Mode.WAKE
        wakeEnabled = true
        if (dictation != null || already) return // ya escucha, o se reanuda sola al terminar el dictado
        startCapture(Mode.WAKE)
    }

    fun stopWakeWord() {
        wakeEnabled = false
        if (dictation == null) stopCapture()
    }

    // ================= Dictado =================

    fun startDictation(listener: DictationListener) {
        cancelDictation()
        if (!hasPermission) {
            listener.onError("Falta el permiso de micrófono")
            return
        }
        dictation = listener
        val useAndroid = when (engine) {
            Engine.ANDROID -> true
            Engine.VOSK -> false
            Engine.AUTO -> androidAvailable && !androidFailed
        }
        if (useAndroid && startAndroid(listener)) return
        startVosk(listener)
    }

    /** Corta el dictado sin entregar resultado (p. ej. el visitante salió de la pantalla). */
    fun cancelDictation() {
        val had = dictation != null
        dictation = null
        main.removeCallbacks(androidSoftStop)
        main.removeCallbacks(androidHardStop)
        androidRecognizer?.let { runCatching { it.cancel(); it.destroy() } }
        androidRecognizer = null
        if (had) resumeWakeOrStop()
    }

    /** Termina el dictado ya y entrega lo escuchado hasta ahora (botón «Listo»). */
    fun finishDictation() {
        androidRecognizer?.let { runCatching { it.stopListening() }; return }
        finishRequested = true
    }

    fun release() {
        cancelDictation()
        wakeEnabled = false
        stopCapture()
    }

    // ---------------- Vosk ----------------

    private fun startVosk(listener: DictationListener) {
        if (models.state != VoskModelStore.State.READY) listener.onPreparing()
        models.load { m ->
            if (dictation !== listener) return@load
            if (m == null) {
                deliverError(listener, "Modelo de voz no disponible: ${models.detail}")
                return@load
            }
            lastEngineUsed = "Vosk"
            listener.onListening("Vosk")
            startCapture(Mode.DICTATION)
        }
    }

    @Volatile private var finishRequested = false

    private fun startCapture(newMode: Mode) {
        if (!hasPermission) {
            micStatus = "sin permiso RECORD_AUDIO"
            return
        }
        if (newMode == Mode.WAKE && models.state != VoskModelStore.State.READY) {
            // Primera vez: carga el modelo y luego empieza a escuchar
            models.load { m -> if (m != null && wakeEnabled && dictation == null) startCapture(Mode.WAKE) }
            return
        }
        mode = newMode
        finishRequested = false
        if (running) {
            resetRequested = true
            return
        }
        val model = models.model ?: return
        // Un hilo anterior que está terminando (finally) debe soltar el micrófono primero
        thread?.let { t -> runCatching { t.join(600) } }
        running = true
        thread = Thread({ captureLoop(model) }, "CiceroneMic").also { it.start() }
    }

    @Volatile private var resetRequested = false

    private fun stopCapture() {
        running = false
        thread?.let { t -> runCatching { t.join(600) } }
        thread = null
        micStatus = "cerrado"
    }

    private fun resumeWakeOrStop() {
        if (wakeEnabled && onWake != null) startCapture(Mode.WAKE) else stopCapture()
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop(model: Model) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, CHUNK * 4)
            )
        }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            micStatus = "no se pudo abrir el micrófono"
            lastError = micStatus
            Log.e(TAG, micStatus)
            record?.release()
            running = false
            main.post { dictation?.let { deliverError(it, micStatus) } }
            return
        }
        var wakeRec: Recognizer? = null
        var dictRec: Recognizer? = null
        val buf = ShortArray(CHUNK)
        var current = mode
        var dictStart = 0L
        var heardSpeech = false
        var lastPartial = ""
        var lastLevelPost = 0L
        var peakWindowStart = SystemClock.uptimeMillis()
        var peak = 0f
        try {
            record.startRecording()
            micStatus = "abierto (${if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) "grabando" else "sin grabar"})"
            Log.i(TAG, "Micrófono $micStatus")
            while (running) {
                if (resetRequested || current != mode) {
                    resetRequested = false
                    current = mode
                    wakeRec?.reset()
                    dictRec?.close(); dictRec = null
                    dictStart = SystemClock.uptimeMillis()
                    heardSpeech = false
                    lastPartial = ""
                }
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) continue

                // Nivel (RMS normalizado) para la UI y el diagnóstico
                var sum = 0.0
                for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                val level = (sqrt(sum / n) / 6000.0).toFloat().coerceIn(0f, 1f)
                val now = SystemClock.uptimeMillis()
                if (level > peak) peak = level
                if (now - peakWindowStart > 3_000) { recentPeak = peak; peak = 0f; peakWindowStart = now }

                when (current) {
                    Mode.WAKE -> {
                        val rec = wakeRec ?: Recognizer(model, RATE.toFloat(), WAKE_GRAMMAR).also { wakeRec = it }
                        val final = rec.acceptWaveForm(buf, n)
                        val text = if (final) field(rec.result, "text") else field(rec.partialResult, "partial")
                        if (WAKE_PHRASE in text) {
                            rec.reset()
                            wakeCount++
                            Log.i(TAG, "Palabra de activación detectada (#$wakeCount)")
                            main.post { if (wakeEnabled && dictation == null) onWake?.invoke() }
                            // Pequeña pausa para no detectar dos veces la misma frase
                            val until = SystemClock.uptimeMillis() + 1_200
                            while (running && SystemClock.uptimeMillis() < until && mode == Mode.WAKE) record.read(buf, 0, buf.size)
                        }
                    }
                    Mode.DICTATION -> {
                        val rec = dictRec ?: Recognizer(model, RATE.toFloat()).also {
                            dictRec = it
                            dictStart = now
                        }
                        if (now - lastLevelPost > 80) {
                            lastLevelPost = now
                            main.post { dictation?.onLevel(level) }
                        }
                        val endpoint = rec.acceptWaveForm(buf, n)
                        if (endpoint) {
                            val text = clean(field(rec.result, "text"))
                            if (text.isNotEmpty()) { finishVosk(text); continue }
                        } else {
                            val p = clean(field(rec.partialResult, "partial"))
                            if (p.isNotEmpty()) heardSpeech = true
                            if (p != lastPartial) {
                                lastPartial = p
                                main.post { dictation?.onPartial(p) }
                            }
                        }
                        val elapsed = now - dictStart
                        val timeout = if (heardSpeech) MAX_DICTATION_MS else NO_SPEECH_TIMEOUT_MS
                        if (finishRequested || elapsed > timeout) {
                            finishRequested = false
                            finishVosk(clean(field(rec.finalResult, "text")).ifEmpty { lastPartial })
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Fallo en la captura de audio", t)
            running = false
            lastError = "captura: ${t.message ?: t.javaClass.simpleName}"
            main.post { dictation?.let { deliverError(it, lastError) } }
        } finally {
            runCatching { record.stop() }
            record.release()
            wakeRec?.close()
            dictRec?.close()
            micStatus = "cerrado"
        }
    }

    /** Llamado desde el hilo de captura: entrega el texto y vuelve a la palabra de activación. */
    private fun finishVosk(text: String) {
        mode = if (wakeEnabled) Mode.WAKE else mode
        if (!wakeEnabled) running = false
        resetRequested = true
        main.post {
            val l = dictation ?: return@post
            dictation = null
            lastTranscript = text.ifEmpty { "(vacío)" }
            Log.i(TAG, "Dictado Vosk: \"$text\"")
            l.onFinal(text)
        }
    }

    // ---------------- Reconocedor de Android ----------------

    // Vigilancia del reconocedor de Android: algunos servicios esperan indefinidamente si no oyen voz
    private var androidPartial = ""
    private val androidSoftStop = Runnable { androidRecognizer?.let { runCatching { it.stopListening() } } }
    private val androidHardStop = Runnable {
        val l = dictation ?: return@Runnable
        Log.w(TAG, "Reconocedor Android sin respuesta: se corta")
        dictation = null
        releaseAndroid()
        lastTranscript = androidPartial.ifEmpty { "(vacío)" }
        l.onFinal(androidPartial)
        resumeWakeOrStop()
    }

    private fun startAndroid(listener: DictationListener): Boolean {
        androidPartial = ""
        main.removeCallbacks(androidSoftStop)
        main.removeCallbacks(androidHardStop)
        main.postDelayed(androidSoftStop, MAX_DICTATION_MS)
        main.postDelayed(androidHardStop, MAX_DICTATION_MS + 3_000)
        // El reconocedor de Android necesita el micrófono: se suelta el hilo de Vosk
        stopCapture()
        val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull() ?: return false.also {
            androidFailed = true
        }
        androidRecognizer = sr
        lastEngineUsed = "Android"
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-EC")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-EC")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.packageName)
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (dictation === listener) listener.onListening("Android") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (dictation === listener) listener.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                val t = first(partialResults)
                if (t.isNotEmpty() && dictation === listener) {
                    androidPartial = t
                    listener.onPartial(t)
                }
            }
            override fun onResults(results: Bundle?) {
                if (dictation !== listener) return
                val t = first(results)
                dictation = null
                releaseAndroid()
                lastTranscript = t.ifEmpty { "(vacío)" }
                Log.i(TAG, "Dictado Android: \"$t\"")
                listener.onFinal(t)
                resumeWakeOrStop()
            }
            override fun onError(error: Int) {
                if (dictation !== listener) return
                releaseAndroid()
                val name = androidErrorName(error)
                Log.w(TAG, "Reconocedor Android: $name")
                when (error) {
                    // El visitante no dijo nada: no es una falla del motor
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        dictation = null
                        lastTranscript = "(vacío)"
                        listener.onFinal("")
                        resumeWakeOrStop()
                    }
                    else -> {
                        lastError = "Android: $name"
                        if (engine == Engine.AUTO) {
                            // Sin Google/red en el robot: se recuerda y se pasa a Vosk
                            androidFailed = true
                            startVosk(listener)
                        } else {
                            deliverError(listener, lastError)
                        }
                    }
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        return runCatching { sr.startListening(intent) }
            .onFailure {
                Log.e(TAG, "startListening falló", it)
                releaseAndroid()
                androidFailed = true
            }.isSuccess
    }

    private fun releaseAndroid() {
        main.removeCallbacks(androidSoftStop)
        main.removeCallbacks(androidHardStop)
        androidRecognizer?.let { runCatching { it.destroy() } }
        androidRecognizer = null
    }

    private fun deliverError(listener: DictationListener, message: String) {
        if (dictation === listener) dictation = null
        lastError = message
        listener.onError(message)
        resumeWakeOrStop()
    }

    // ---------------- Utilidades ----------------

    private fun field(json: String?, key: String): String =
        runCatching { JSONObject(json ?: "{}").optString(key, "") }.getOrDefault("")

    /** Vosk devuelve "[unk]" o vacío para ruido. */
    private fun clean(s: String) = s.replace("[unk]", "").trim()

    private fun first(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    private fun androidErrorName(code: Int) = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "INSUFFICIENT_PERMISSIONS"
        else -> "código $code"
    }

    companion object {
        private const val TAG = "CiceroneVoice"
        private const val RATE = 16_000
        private const val CHUNK = 1_600 // 100 ms
        const val WAKE_PHRASE = "hola robot"
        private const val WAKE_GRAMMAR = "[\"hola robot\", \"[unk]\"]"
        private const val NO_SPEECH_TIMEOUT_MS = 7_000L
        private const val MAX_DICTATION_MS = 12_000L
    }
}
