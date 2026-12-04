package io.github.marks_jhojan.cicerone.core

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Motor de voz de Android (Google TTS) en español: la vía que sí sonó en un Temi V3 de pruebas.
 *
 * Prueba del 27 oct (log): la voz neuronal es-US de Google tarda ~2 s en arrancar en el RK3399
 * y a veces sintetiza más lento que el tiempo real (AudioTrack "underrun"), lo que corta el audio.
 * Por eso las frases fijas se pre-sintetizan a WAV (synthesizeToFile) en segundo plano.
 *
 * Corrección del 5 nov 2026: antes los WAV se registraban con addSpeech(), pero entonces quien
 * abre el archivo es el servicio de Google TTS (otro uid), que no puede leer filesDir de esta
 * app. En el Temi eso dejó todas las frases fijas mudas: el log mostraba "speak Android … caché
 * 33/33" y ninguna pista de audio en audio_flinger. Ahora la app reproduce sus propios WAV con
 * MediaPlayer (mismo canal multimedia) y, si el archivo falla, cae a la síntesis en vivo.
 * La caché vive en filesDir y sobrevive a `adb install -r`. Todas las callbacks llegan al hilo
 * principal.
 */
class AndroidTts(
    context: Context,
    private val startCb: (utteranceId: String) -> Unit,
    private val doneCb: (utteranceId: String, ok: Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val cacheDir = File(context.filesDir, "tts_cache").apply { mkdirs() }
    private var tts: TextToSpeech? = null

    var isReady = false
        private set

    private var voiceInfo = "inicializando"
    val info: String
        get() = "$voiceInfo · caché $cachedCount/$cacheTotal" + if (caching != null) " (generando)" else ""

    /** Si se pidió hablar antes de que el motor terminara de iniciar, se habla al quedar listo. */
    private var pending: Pair<String, String>? = null

    // ---- reproducción propia de la caché ----
    private var player: MediaPlayer? = null
    private var playerId: String? = null
    private var liveId: String? = null
    private var liveStarted = false
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var pendingPrecache: List<String>? = null

    // ---- caché ----
    private val toCache = ArrayDeque<String>()
    private var caching: String? = null
    private var cachingId: String? = null
    private var liveActive = false
    private var cachedCount = 0
    private var cacheTotal = 0
    private var voiceKey = ""
    private var cacheSeq = 0

    init {
        tts = TextToSpeech(context.applicationContext) { status -> main.post { onInit(status) } }
    }

    private fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            voiceInfo = "falló la inicialización ($status)"
            Log.e(TAG, "TextToSpeech no inicializó: $status")
            pending?.let { (id, _) -> doneCb(id, false) }
            pending = null
            return
        }
        // es-EC primero (acento local); si el motor no lo trae, otras variantes de español
        val locale = CANDIDATES.firstOrNull {
            runCatching { t.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
        }
        if (locale == null) {
            voiceInfo = "sin voz en español · motor ${t.defaultEngine}"
            Log.e(TAG, "El motor ${t.defaultEngine} no tiene ninguna voz en español")
        } else {
            t.setLanguage(locale)
            voiceInfo = "${locale.toLanguageTag()} · motor ${t.defaultEngine}"
        }
        t.setSpeechRate(RATE)
        t.setPitch(1.0f)
        // Canal de multimedia: lo controla el volumen general del Temi
        t.setAudioAttributes(attrs)
        voiceKey = "${runCatching { t.voice?.name }.getOrNull() ?: locale?.toLanguageTag()}|$RATE"
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) { main.post { onUttStart(utteranceId) } }
            override fun onDone(utteranceId: String) { main.post { onUttEnd(utteranceId, true) } }
            @Deprecated("API < 21")
            override fun onError(utteranceId: String) { main.post { onUttEnd(utteranceId, false) } }
            override fun onError(utteranceId: String, errorCode: Int) {
                Log.e(TAG, "Error de TTS Android $errorCode en $utteranceId")
                main.post { onUttEnd(utteranceId, false) }
            }
            override fun onStop(utteranceId: String, interrupted: Boolean) {
                main.post { onUttStopped(utteranceId) }
            }
        })
        isReady = true
        Log.i(TAG, "TTS Android listo: $voiceInfo (voz ${voiceKey})")
        pendingPrecache?.let { startPrecache(it) }
        pendingPrecache = null
        pending?.let { (id, text) -> speak(id, text) }
        pending = null
    }

    // ---------------- Voz en vivo ----------------

    fun speak(utteranceId: String, text: String) {
        val t = tts
        if (t == null || !isReady) {
            pending = utteranceId to text
            return
        }
        stopPlayer()
        val cached = if (voiceKey.isNotEmpty()) fileFor(text) else null
        if (cached != null && cached.length() > MIN_WAV_BYTES && playCached(utteranceId, text, cached)) return
        speakLive(utteranceId, text)
    }

    /** Síntesis en vivo con el motor (frases nuevas, respuestas del chat, o si falla un WAV). */
    private fun speakLive(utteranceId: String, text: String) {
        val t = tts ?: run { doneCb(utteranceId, false); return }
        // QUEUE_FLUSH también descarta la frase que se estaba cacheando: se reencola
        interruptCaching()
        liveActive = true
        liveId = utteranceId
        liveStarted = false
        val r = t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId)
        if (r != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TextToSpeech.speak devolvió $r")
            liveActive = false
            liveId = null
            doneCb(utteranceId, false)
            pumpCache()
            return
        }
        // Si el motor acepta la frase pero nunca empieza (servicio colgado), no bloquear la app
        main.postDelayed({
            if (liveId == utteranceId && !liveStarted) {
                Log.e(TAG, "TTS Android no empezó en ${LIVE_START_TIMEOUT_MS} ms: $utteranceId")
                liveId = null
                liveActive = false
                runCatching { tts?.stop() }
                doneCb(utteranceId, false)
                pumpCache()
            }
        }, LIVE_START_TIMEOUT_MS)
    }

    /** Reproduce un WAV de la caché con MediaPlayer en este proceso. false = no se pudo abrir. */
    private fun playCached(utteranceId: String, text: String, file: File): Boolean {
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(attrs)
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { finishPlayer(utteranceId, true) }
            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error $what/$extra en caché \"${text.take(30)}\": se sintetiza en vivo")
                val wasCurrent = playerId == utteranceId
                stopPlayer()
                file.delete() // se regenera la próxima vez
                if (wasCurrent) speakLive(utteranceId, text)
                true
            }
            mp.prepare() // archivo local corto: preparar en el hilo principal tarda pocos ms
            player = mp
            playerId = utteranceId
            mp.start()
            Log.i(TAG, "reproduciendo caché \"${text.take(30)}\" (${file.length() / 1024} KB)")
            startCb(utteranceId)
            true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo abrir la caché \"${text.take(30)}\": ${e.message}")
            runCatching { mp.release() }
            file.delete()
            false
        }
    }

    private fun finishPlayer(utteranceId: String, ok: Boolean) {
        if (playerId != utteranceId) return
        stopPlayer()
        doneCb(utteranceId, ok)
        pumpCache()
    }

    private fun stopPlayer() {
        val mp = player ?: return
        player = null
        playerId = null
        runCatching { if (mp.isPlaying) mp.stop() }
        runCatching { mp.release() }
    }

    fun stop() {
        pending = null
        stopPlayer()
        liveId = null
        interruptCaching()
        runCatching { tts?.stop() }
        liveActive = false
        main.postDelayed({ pumpCache() }, 300)
    }

    fun release() {
        pending = null
        stopPlayer()
        toCache.clear()
        caching = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        isReady = false
    }

    private fun onUttStart(id: String) {
        if (id.startsWith(CACHE_PREFIX)) return
        if (id == liveId) liveStarted = true
        startCb(id)
    }

    private fun onUttEnd(id: String, ok: Boolean) {
        if (id.startsWith(CACHE_PREFIX)) {
            onCacheFinished(id, ok)
            return
        }
        if (id == liveId) liveId = null
        liveActive = false
        doneCb(id, ok)
        pumpCache()
    }

    private fun onUttStopped(id: String) {
        if (id.startsWith(CACHE_PREFIX)) return // ya reencolada en interruptCaching()
        liveActive = false
        doneCb(id, true)
        pumpCache()
    }

    // ---------------- Caché ----------------

    /** Registra las frases ya cacheadas y genera en segundo plano las que falten. */
    fun precache(texts: List<String>) {
        if (!isReady) {
            pendingPrecache = texts
            return
        }
        startPrecache(texts)
    }

    private fun startPrecache(texts: List<String>) {
        val t = tts ?: return
        val wanted = texts.filter { it.isNotBlank() }.distinct()
        cacheTotal = wanted.size
        cachedCount = 0
        toCache.clear()
        val keep = HashSet<String>()
        wanted.forEach { text ->
            val f = fileFor(text)
            keep += f.name
            if (f.length() > MIN_WAV_BYTES) {
                cachedCount++
            } else {
                toCache.addLast(text)
            }
        }
        // Borra audios de frases o voces que ya no existen
        cacheDir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
        Log.i(TAG, "caché TTS: $cachedCount/$cacheTotal listas, ${toCache.size} por generar")
        pumpCache()
    }

    private fun pumpCache() {
        val t = tts ?: return
        if (!isReady || liveActive || caching != null) return
        val text = toCache.removeFirstOrNull() ?: return
        val id = "$CACHE_PREFIX${++cacheSeq}"
        caching = text
        cachingId = id
        val r = t.synthesizeToFile(text, Bundle(), partFor(text), id)
        if (r != TextToSpeech.SUCCESS) {
            Log.e(TAG, "synthesizeToFile devolvió $r")
            caching = null
            cachingId = null
        }
    }

    private fun onCacheFinished(id: String, ok: Boolean) {
        if (id != cachingId) return
        val text = caching ?: return
        caching = null
        cachingId = null
        val part = partFor(text)
        val f = fileFor(text)
        if (ok && part.length() > MIN_WAV_BYTES && part.renameTo(f)) {
            cachedCount++
            Log.d(TAG, "caché TTS $cachedCount/$cacheTotal: \"${text.take(30)}\"")
        } else {
            part.delete()
            Log.w(TAG, "No se pudo cachear \"${text.take(30)}\"")
        }
        pumpCache()
    }

    private fun interruptCaching() {
        val text = caching ?: return
        caching = null
        cachingId = null
        partFor(text).delete()
        toCache.addFirst(text)
    }

    private fun fileFor(text: String) = File(cacheDir, sha1("$voiceKey|$text") + ".wav")
    private fun partFor(text: String) = File(cacheDir, sha1("$voiceKey|$text") + ".part")

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "CiceroneTts"
        const val CACHE_PREFIX = "cache:"
        const val RATE = 0.95f
        const val MIN_WAV_BYTES = 4_000L
        const val LIVE_START_TIMEOUT_MS = 8_000L
        val CANDIDATES = listOf(
            Locale("es", "EC"), Locale("es", "US"), Locale("es", "MX"),
            Locale("es", "ES"), Locale("es"),
        )
    }
}
