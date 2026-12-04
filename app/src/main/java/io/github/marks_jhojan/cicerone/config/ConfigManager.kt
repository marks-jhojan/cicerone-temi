package io.github.marks_jhojan.cicerone.config

import android.content.Context
import android.content.SharedPreferences
import io.github.marks_jhojan.cicerone.pack.PackRepository
import io.github.marks_jhojan.cicerone.robot.RobotController
import io.github.marks_jhojan.cicerone.voice.SpeechInput
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/**
 * Parámetros editables del servidor de IA local y del acceso técnico.
 *
 * - Ninguna IP vive en el código: todo sale de SharedPreferences.
 * - El PIN se guarda como SHA-256, nunca en claro.
 * - El modo asistente exige, además de URL válida, la casilla de autorización del responsable.
 */
class ConfigManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, normalizeUrl(value)).apply()

    var modelName: String
        get() = prefs.getString(KEY_MODEL_NAME, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL_NAME, value.trim().ifEmpty { DEFAULT_MODEL }).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, DEFAULT_API_KEY) ?: DEFAULT_API_KEY
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim().ifEmpty { DEFAULT_API_KEY }).apply()

    /** Segundos, acotado a 5..30. */
    var timeoutSec: Int
        get() = prefs.getInt(KEY_TIMEOUT, DEFAULT_TIMEOUT).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        set(value) = prefs.edit().putInt(KEY_TIMEOUT, value.coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)).apply()

    /** Autorización explícita del responsable para el modo de preguntas abiertas. */
    var chatAuthorized: Boolean
        get() = prefs.getBoolean(KEY_CHAT_AUTH, false)
        set(value) = prefs.edit().putBoolean(KEY_CHAT_AUTH, value).apply()

    /** Último resultado de "Probar conexión" (solo informativo para la UI). */
    var lastTestOk: Boolean
        get() = prefs.getBoolean(KEY_LAST_TEST_OK, false)
        set(value) = prefs.edit().putBoolean(KEY_LAST_TEST_OK, value).apply()

    /**
     * Motor de voz (modo técnico). Por defecto ANDROID: en un Temi V3 de pruebas el TTS del launcher
     * no respondió (ningún estado de TtsRequest) y el TTS de Android sí sonaba. AUTO y TEMI quedan
     * para volver a probar el SDK.
     */
    var voiceMode: RobotController.VoiceMode
        get() = runCatching {
            RobotController.VoiceMode.valueOf(prefs.getString(KEY_VOICE_MODE, null) ?: "ANDROID")
        }.getOrDefault(RobotController.VoiceMode.ANDROID)
        set(value) = prefs.edit().putString(KEY_VOICE_MODE, value.name).apply()

    /** Motor de dictado (modo técnico): AUTO (Android → Vosk), VOSK o ANDROID. */
    var sttEngine: SpeechInput.Engine
        get() = runCatching {
            SpeechInput.Engine.valueOf(prefs.getString(KEY_STT_ENGINE, null) ?: "AUTO")
        }.getOrDefault(SpeechInput.Engine.AUTO)
        set(value) = prefs.edit().putString(KEY_STT_ENGINE, value.name).apply()

    /** Paquete de contenido activo (carpeta en assets/packs). Cambiarlo requiere reiniciar la app. */
    var packId: String
        get() = prefs.getString(KEY_PACK_ID, null) ?: PackRepository.DEFAULT_ID
        set(value) = prefs.edit().putString(KEY_PACK_ID, value).apply()

    /** Asistente semántico (embeddings ONNX). Si se apaga, responden solo las reglas de LocalBrain. */
    var semanticEnabled: Boolean
        get() = prefs.getBoolean(KEY_SEMANTIC, true)
        set(value) = prefs.edit().putBoolean(KEY_SEMANTIC, value).apply()

    /** «Hola robot» activo en las pantallas de visitante. */
    var wakeWordEnabled: Boolean
        get() = prefs.getBoolean(KEY_WAKE_WORD, true)
        set(value) = prefs.edit().putBoolean(KEY_WAKE_WORD, value).apply()

    /**
     * La app apagó el «Hey temi» del launcher y todavía no lo devolvió. Se guarda en disco para
     * devolverlo al próximo arranque si la app se cerró de golpe.
     */
    var temiWakeupPendingRestore: Boolean
        get() = prefs.getBoolean(KEY_TEMI_WAKE_RESTORE, false)
        set(value) = prefs.edit().putBoolean(KEY_TEMI_WAKE_RESTORE, value).commit().let { }

    val isConfigured: Boolean
        get() = isValidUrl(serverUrl)

    val isChatEnabled: Boolean
        get() = isConfigured && chatAuthorized

    // ---------- PIN técnico ----------

    fun checkPin(pin: String): Boolean =
        sha256(pin) == (prefs.getString(KEY_PIN_HASH, null) ?: sha256(DEFAULT_PIN))

    val isDefaultPin: Boolean
        get() = prefs.getString(KEY_PIN_HASH, null) == null

    /** Devuelve false si el PIN no tiene entre 4 y 8 dígitos. */
    fun setPin(newPin: String): Boolean {
        if (newPin.length !in 4..8 || !newPin.all(Char::isDigit)) return false
        prefs.edit().putString(KEY_PIN_HASH, sha256(newPin)).apply()
        return true
    }

    companion object {
        private const val PREFS = "CiceronePrefs"
        private const val KEY_SERVER_URL = "KEY_SERVER_URL"
        private const val KEY_MODEL_NAME = "KEY_MODEL_NAME"
        private const val KEY_API_KEY = "KEY_API_KEY"
        private const val KEY_TIMEOUT = "KEY_TIMEOUT_SEC"
        private const val KEY_CHAT_AUTH = "KEY_CHAT_AUTHORIZED"
        private const val KEY_LAST_TEST_OK = "KEY_LAST_TEST_OK"
        private const val KEY_PIN_HASH = "KEY_TECH_PIN_HASH"
        private const val KEY_VOICE_MODE = "KEY_VOICE_MODE"
        private const val KEY_STT_ENGINE = "KEY_STT_ENGINE"
        private const val KEY_WAKE_WORD = "KEY_WAKE_WORD"
        private const val KEY_SEMANTIC = "KEY_SEMANTIC_ENABLED"
        private const val KEY_TEMI_WAKE_RESTORE = "KEY_TEMI_WAKE_RESTORE"
        private const val KEY_PACK_ID = "KEY_PACK_ID"

        const val DEFAULT_MODEL = "modelo_local"
        const val DEFAULT_API_KEY = "EMPTY"
        const val DEFAULT_TIMEOUT = 15
        const val MIN_TIMEOUT = 5
        const val MAX_TIMEOUT = 30

        /** PIN de fábrica; la pantalla de Ajustes avisa mientras no se cambie. */
        const val DEFAULT_PIN = "1357"

        fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

        fun isValidUrl(raw: String): Boolean {
            val url = normalizeUrl(raw)
            return (url.startsWith("http://") || url.startsWith("https://")) &&
                url.toHttpUrlOrNull() != null
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
