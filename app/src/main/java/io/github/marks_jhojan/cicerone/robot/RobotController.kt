package io.github.marks_jhojan.cicerone.robot

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.robotemi.sdk.Robot
import com.robotemi.sdk.TtsRequest
import com.robotemi.sdk.exception.OnSdkExceptionListener
import com.robotemi.sdk.exception.SdkException
import com.robotemi.sdk.listeners.OnMovementStatusChangedListener
import com.robotemi.sdk.listeners.OnRobotReadyListener
import io.github.marks_jhojan.cicerone.core.AndroidTts
import java.lang.ref.WeakReference

/**
 * Única puerta de entrada al SDK de Temi y a la voz.
 *
 * Voz (prueba en un Temi V3: TtsRequest no producía audio;
 * el TextToSpeech de Android sí, como en otras apps para Temi):
 *  - AUTO   : intenta TtsRequest; si Temi no confirma STARTED en [TEMI_START_TIMEOUT_MS],
 *             responde ERROR/NOT_ALLOWED o termina sin haber empezado, repite la frase con el
 *             TTS de Android y recuerda el fallo para hablar directo por Android el resto de la sesión.
 *  - TEMI   : solo TtsRequest (para comprobar el SDK).
 *  - ANDROID: solo TextToSpeech de Android (es-EC → es-ES).
 *  A diferencia de la app de referencia, nunca se habla por los dos motores a la vez.
 *
 * Ninguna llamada al SDK puede tumbar la app: todo va en runCatching. Sin robot (emulador,
 * tablet) se usa el TTS de Android, o una duración simulada si tampoco hay motor.
 */
class RobotController(context: Context) : OnRobotReadyListener, Robot.TtsListener,
    OnSdkExceptionListener, OnMovementStatusChangedListener {

    enum class VoiceMode { AUTO, TEMI, ANDROID }

    interface Listener {
        fun onRobotReadyChanged(ready: Boolean)
        fun onSpeechStarted(text: String)
        fun onSpeechFinished()
    }

    var listener: Listener? = null

    var voiceMode: VoiceMode = VoiceMode.ANDROID
        set(value) {
            field = value
            temiVoiceFailed = false
            Log.i(TAG, "modo de voz: $value")
        }

    var isReady: Boolean = false
        private set

    var lastTilt: Int? = null
        private set

    /** Último estado que devolvió Temi para un TtsRequest. */
    var lastTtsStatus: String = "-"
        private set

    /** Último error reportado por el launcher vía OnSdkExceptionListener. */
    var lastSdkError: String = "-"
        private set

    /** Motor que pronunció la última frase: "Temi", "Android" o "simulada". */
    var lastEngine: String = "-"
        private set

    /** En AUTO: Temi ya falló en esta sesión, así que se habla directo por Android. */
    var temiVoiceFailed = false
        private set

    val androidTtsInfo: String get() = androidTts.info

    private val main = Handler(Looper.getMainLooper())
    private val robot: Robot? = runCatching { Robot.getInstance() }
        .onFailure { Log.e(TAG, "Robot.getInstance() falló", it) }
        .getOrNull()

    private val androidTts = AndroidTts(context, ::onAndroidStart, ::onAndroidDone)

    private var currentSpeech: String? = null
    private var currentId: String? = null
    private var temiStarted = false
    private var currentTemiRequest: java.util.UUID? = null
    private var seq = 0

    private val finishSpeech = Runnable { endSpeech() }
    private val temiWatchdog = Runnable { temiFailed("sin STARTED en ${TEMI_START_TIMEOUT_MS} ms") }

    private var activityRef: WeakReference<Activity>? = null

    fun start(activity: Activity) {
        activityRef = WeakReference(activity)
        val r = robot ?: return
        runCatching {
            r.addOnRobotReadyListener(this)
            r.addTtsListener(this)
            r.addOnSdkExceptionListener(this)
            r.addOnMovementStatusChangedListener(this)
        }.onFailure { Log.e(TAG, "No se pudieron registrar listeners", it) }
        // Si el servicio ya estaba conectado (volver a primer plano), avisar ya;
        // en arranque en frío se avisa en onRobotReady(true).
        if (isReady) notifySkillStart(activity, r)
    }

    fun stop() {
        robot?.let { r ->
            runCatching {
                r.removeOnRobotReadyListener(this)
                r.removeTtsListener(this)
                r.removeOnSdkExceptionListener(this)
                r.removeOnMovementStatusChangedListener(this)
            }
        }
        stopSpeaking()
    }

    fun release() {
        stopSpeaking()
        androidTts.release()
    }

    override fun onRobotReady(isReady: Boolean) {
        main.post {
            this.isReady = isReady
            Log.i(TAG, "onRobotReady($isReady)")
            if (isReady) {
                // Igual que el ejemplo oficial del SDK: onStart(activityInfo) recién cuando el
                // servicio del launcher está conectado. Antes (log del 27 oct) se llamaba en
                // onStart() de la Activity, 300 ms antes de conectar, y no llegaba al launcher.
                val a = activityRef?.get()
                val r = robot
                if (a != null && r != null) notifySkillStart(a, r)
                runCatching { robot?.hideTopBar() }
            }
            listener?.onRobotReadyChanged(isReady)
        }
    }

    // ---------------- Movimiento ----------------

    /** Ángulo dentro del rango físico del SDK (-25..55). */
    fun tilt(degrees: Int) {
        val safe = degrees.coerceIn(MIN_TILT, MAX_TILT)
        lastTilt = safe
        if (!isReady) {
            Log.d(TAG, "tilt($safe) ignorado: robot no listo")
            return
        }
        runCatching { robot?.tiltAngle(safe, TILT_SPEED) }
            .onSuccess { Log.i(TAG, "tiltAngle($safe) enviado") }
            .onFailure { Log.e(TAG, "tiltAngle falló", it) }
    }

    // ---------------- Voz ----------------

    fun speak(text: String) {
        if (text.isBlank()) return
        // Toques repetidos sobre lo mismo (log: 4 veces en 5 s) reiniciaban la síntesis y nunca sonaba
        if (text == currentSpeech) {
            Log.d(TAG, "speak ignorado: ya se está diciendo esa frase")
            return
        }
        // Un toque nuevo interrumpe la locución anterior en vez de encolarla
        if (currentSpeech != null) cancelEngines()
        main.removeCallbacks(finishSpeech)
        main.removeCallbacks(temiWatchdog)

        val id = "u${++seq}"
        currentSpeech = text
        currentId = id
        currentTemiRequest = null
        temiStarted = false
        listener?.onSpeechStarted(text)

        val useTemi = robot != null && isReady && when (voiceMode) {
            VoiceMode.TEMI -> true
            VoiceMode.AUTO -> !temiVoiceFailed
            VoiceMode.ANDROID -> false
        }
        if (useTemi && speakTemi(text)) {
            if (voiceMode == VoiceMode.AUTO) main.postDelayed(temiWatchdog, TEMI_START_TIMEOUT_MS)
        } else {
            speakAndroid(id, text)
        }
        // Seguro por si ningún motor avisa el final (no deja subtítulos colgados)
        main.postDelayed(finishSpeech, estimateDurationMs(text) * 2 + 4_000)
    }

    /** Pre-sintetiza las frases fijas con el TTS de Android (ver AndroidTts). */
    fun precache(lines: List<String>) = androidTts.precache(lines)

    fun stopSpeaking() {
        cancelEngines()
        endSpeech()
    }

    private fun speakTemi(text: String): Boolean {
        val r = robot ?: return false
        val lang = if (voiceMode == VoiceMode.TEMI) TtsRequest.Language.SYSTEM else TtsRequest.Language.ES_ES
        val req = TtsRequest.create(text, false, lang)
        currentTemiRequest = req.id
        return runCatching { r.speak(req) }
            .onSuccess { Log.i(TAG, "speak Temi enviado ($lang) \"${text.take(40)}\"") }
            .onFailure { Log.e(TAG, "speak Temi falló", it) }
            .isSuccess
    }

    private fun speakAndroid(id: String, text: String) {
        lastEngine = if (androidTts.isReady) "Android" else "Android (iniciando)"
        Log.i(TAG, "speak Android \"${text.take(40)}\" · ${androidTts.info}")
        androidTts.speak(id, text)
    }

    /** Temi no habló: en AUTO se recuerda y la misma frase sale por Android. */
    private fun temiFailed(reason: String) {
        main.removeCallbacks(temiWatchdog)
        val text = currentSpeech ?: return
        val id = currentId ?: return
        if (voiceMode != VoiceMode.AUTO) {
            Log.w(TAG, "Temi no habló ($reason)")
            return
        }
        Log.w(TAG, "Temi no habló ($reason) → TTS de Android para el resto de la sesión")
        temiVoiceFailed = true
        callOptional("cancelAllTtsRequests")
        speakAndroid(id, text)
    }

    override fun onTtsStatusChanged(ttsRequest: TtsRequest) {
        val status = runCatching { ttsRequest.status.name }.getOrDefault("")
        val speech = ttsRequest.speech
        Log.i(TAG, "TTS Temi $status \"${speech.take(40)}\"")
        main.post {
            lastTtsStatus = status
            // Solo cuenta la petición vigente (una frase repetida es otra petición con otro id)
            if (ttsRequest.id != currentTemiRequest || speech != currentSpeech) return@post
            when (status) {
                "STARTED" -> {
                    temiStarted = true
                    lastEngine = "Temi"
                    main.removeCallbacks(temiWatchdog)
                }
                "COMPLETED" ->
                    if (temiStarted || voiceMode != VoiceMode.AUTO) endSpeech()
                    else temiFailed("COMPLETED sin STARTED")
                "ERROR", "NOT_ALLOWED" ->
                    if (voiceMode == VoiceMode.AUTO) temiFailed(status) else endSpeech()
                "CANCELED" -> if (voiceMode != VoiceMode.AUTO || temiStarted) endSpeech()
            }
        }
    }

    private fun onAndroidStart(id: String) {
        if (id == currentId) lastEngine = "Android"
    }

    private fun onAndroidDone(id: String, ok: Boolean) {
        if (id != currentId) return
        if (!ok) Log.e(TAG, "TTS Android no pudo hablar · ${androidTts.info}")
        endSpeech()
    }

    private fun cancelEngines() {
        main.removeCallbacks(temiWatchdog)
        if (robot != null && isReady) callOptional("cancelAllTtsRequests")
        androidTts.stop()
    }

    private fun endSpeech() {
        main.removeCallbacks(finishSpeech)
        main.removeCallbacks(temiWatchdog)
        if (currentSpeech == null) return
        currentSpeech = null
        currentId = null
        currentTemiRequest = null
        listener?.onSpeechFinished()
    }

    // ---------------- Diagnóstico del launcher ----------------

    /** Errores que devuelve el launcher de Temi (403 permiso, 409 conflicto, 500 launcher...). */
    override fun onSdkError(sdkException: SdkException) {
        Log.e(TAG, "SDK error ${sdkException.code}: ${sdkException.message}")
        main.post { lastSdkError = "${sdkException.code} ${sdkException.message}" }
    }

    override fun onMovementStatusChanged(type: String, status: String) {
        Log.i(TAG, "movimiento $type → $status")
    }

    /** Solo para pruebas desde Diagnóstico: pide a Temi ser la app Kiosk (lo tiene que aceptar el robot). */
    fun requestKiosk(): String {
        val r = robot ?: return "sin robot"
        return runCatching {
            r.requestToBeKioskApp()
            "solicitado · kiosk actual=${r.isSelectedKioskApp()}"
        }.getOrElse { "error: ${it.message}" }.also { Log.i(TAG, "requestToBeKioskApp: $it") }
    }

    // ---------------- «Hey temi» del launcher ----------------

    /** La app apagó el «Hey temi» y debe devolverlo al salir. */
    var wakeupDisabledByUs = false
        private set

    /** Estado del «Hey temi» según el launcher (null = sin robot). */
    fun isTemiWakeupDisabled(): Boolean? =
        robot?.let { r -> runCatching { r.wakeupWordDisabled }.getOrNull() }

    /**
     * Apaga o devuelve el «Hey temi» del launcher para que no compita con «Hola robot».
     * El SDK solo lo permite a la app Kiosk (si no, el launcher responde 403 por OnSdkExceptionListener).
     * Por diseño: apagarlo solo mientras la app está en primer plano.
     */
    fun setTemiWakeupDisabled(disabled: Boolean, force: Boolean = false): String {
        val r = robot ?: return "sin robot"
        if (!isReady) return "robot no listo"
        if (!disabled && !wakeupDisabledByUs && !force) return "sin cambios (no lo apagó esta app)"
        if (disabled && isSelectedKiosk() != true) return "no se apaga: la app no es Kiosk"
        return runCatching {
            r.toggleWakeup(disabled)
            wakeupDisabledByUs = disabled
            "toggleWakeup($disabled) enviado · launcher=${isTemiWakeupDisabled()}"
        }.getOrElse { "error: ${it.message}" }.also { Log.i(TAG, "Hey temi: $it") }
    }

    // ---------------- Seguimiento (modo técnico) ----------------

    /** Temi sigue a la persona que tiene delante (el operador lo usa para reubicarlo). */
    fun followMe(): String {
        val r = robot ?: return "sin robot"
        if (!isReady) return "robot no listo"
        return runCatching { r.beWithMe(); "beWithMe() enviado" }
            .getOrElse { "error: ${it.message}" }.also { Log.i(TAG, it) }
    }

    fun stopMoving(): String {
        val r = robot ?: return "sin robot"
        return runCatching { r.stopMovement(); "stopMovement() enviado" }
            .getOrElse { "error: ${it.message}" }.also { Log.i(TAG, it) }
    }

    fun isSelectedKiosk(): Boolean? =
        robot?.let { r -> runCatching { r.isSelectedKioskApp() }.getOrNull() }

    private fun notifySkillStart(activity: Activity, r: Robot) {
        // El ejemplo del SDK llama robot.onStart(activityInfo).
        runCatching {
            val info = activity.packageManager
                .getActivityInfo(activity.componentName, PackageManager.GET_META_DATA)
            r.javaClass.getMethod("onStart", ActivityInfo::class.java).invoke(r, info)
            Log.i(TAG, "robot.onStart(activityInfo) invocado")
        }.onFailure { Log.d(TAG, "robot.onStart no disponible en esta versión del SDK") }
    }

    private fun callOptional(method: String) {
        val r = robot ?: return
        runCatching { r.javaClass.getMethod(method).invoke(r) }
            .onFailure { Log.d(TAG, "$method no disponible") }
    }

    private fun estimateDurationMs(text: String): Long = 600L + text.length * 65L

    companion object {
        const val TAG = "CiceroneRobot"
        const val MIN_TILT = -25
        const val MAX_TILT = 55
        private const val TILT_SPEED = 0.6f
        private const val TEMI_START_TIMEOUT_MS = 2_500L
    }
}
