package io.github.marks_jhojan.cicerone.net

import android.util.Log
import io.github.marks_jhojan.cicerone.config.ConfigManager
import io.github.marks_jhojan.cicerone.content.Content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cliente mínimo para servidores compatibles con OpenAI REST (vLLM, Ollama, LM Studio…).
 *
 * - Todas las llamadas son suspend y cancelables: si el visitante sale de la pantalla,
 *   la petición HTTP se cancela con la corrutina.
 * - Nunca lanza excepciones hacia la UI: devuelve [Result] con un mensaje legible.
 */
class LlmClient(private val config: ConfigManager) {

    data class Turn(val role: String, val content: String)

    class LlmException(message: String) : Exception(message)

    private fun client(): OkHttpClient {
        val t = config.timeoutSec.toLong()
        return OkHttpClient.Builder()
            .connectTimeout(minOf(t, 10L), TimeUnit.SECONDS)
            .readTimeout(t, TimeUnit.SECONDS)
            .writeTimeout(t, TimeUnit.SECONDS)
            .callTimeout(t + 5, TimeUnit.SECONDS)
            .build()
    }

    /**
     * "Probar conexión": GET {base}/models. Devuelve un texto de estado para la UI.
     * Si el servidor no expone /models (404/405), cae a un chat de 1 token.
     */
    suspend fun testConnection(
        baseUrl: String = config.serverUrl,
        apiKey: String = config.apiKey,
        model: String = config.modelName,
    ): Result<String> = safe {
        if (!ConfigManager.isValidUrl(baseUrl)) throw LlmException("URL inválida. Formato: http://IP:PUERTO/v1")
        val base = ConfigManager.normalizeUrl(baseUrl)
        val req = Request.Builder()
            .url("$base/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        val (code, body) = execute(req)
        when {
            code in 200..299 -> {
                val ids = parseModelIds(body)
                when {
                    ids.isEmpty() -> "Servidor activo"
                    model in ids -> "Servidor activo · modelo «$model» disponible"
                    else -> "Servidor activo · «$model» no aparece. Modelos: ${ids.take(4).joinToString()}"
                }
            }
            code == 404 || code == 405 -> {
                chatInternal(base, apiKey, model, listOf(Turn("user", "ping")), maxTokens = 1)
                "Servidor activo (sin /models)"
            }
            else -> throw httpError(code)
        }
    }

    /** Pregunta abierta con el historial reciente. */
    suspend fun ask(history: List<Turn>, question: String): Result<String> = safe {
        if (!config.isConfigured) throw LlmException("El modo en línea requiere configuración.")
        val messages = buildList {
            add(Turn("system", systemPrompt()))
            addAll(history.takeLast(MAX_HISTORY))
            add(Turn("user", question))
        }
        val raw = chatInternal(config.serverUrl, config.apiKey, config.modelName, messages, MAX_TOKENS)
        cleanForSpeech(raw).ifBlank { throw LlmException("El modelo devolvió una respuesta vacía.") }
    }

    /** Envuelve en Result sin tragarse la cancelación de la corrutina. */
    private inline fun <T> safe(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(LlmException(friendly(t)))
    }

    private suspend fun chatInternal(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Turn>,
        maxTokens: Int,
    ): String {
        val base = ConfigManager.normalizeUrl(baseUrl)
        val arr = JSONArray()
        messages.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val payload = JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("temperature", 0.4)
            .put("max_tokens", maxTokens)
            .put("stream", false)
        val req = Request.Builder()
            .url("$base/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON))
            .build()
        val (code, body) = execute(req)
        if (code !in 200..299) throw httpError(code)
        return runCatching {
            JSONObject(body).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "")
        }.getOrElse { throw LlmException("Respuesta del servidor con formato inesperado.") }
    }

    private suspend fun execute(req: Request): Pair<Int, String> {
        val response = client().newCall(req).await()
        return withContext(Dispatchers.IO) {
            response.use { it.code to (it.body?.string() ?: "") }
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
        cont.invokeOnCancellation { runCatching { cancel() } }
    }

    private fun parseModelIds(body: String): List<String> = runCatching {
        val data = JSONObject(body).getJSONArray("data")
        (0 until data.length()).mapNotNull { data.getJSONObject(it).optString("id").ifBlank { null } }
    }.getOrDefault(emptyList())

    private fun httpError(code: Int) = LlmException(
        when (code) {
            401, 403 -> "El servidor rechazó la API key (HTTP $code)."
            404 -> "Ruta no encontrada (HTTP 404). ¿La URL termina en /v1?"
            in 500..599 -> "Error interno del servidor (HTTP $code)."
            else -> "El servidor respondió HTTP $code."
        }
    )

    private fun friendly(t: Throwable): String {
        Log.w(TAG, "LLM error", t)
        return when (t) {
            is LlmException -> t.message ?: "Error del servidor."
            is UnknownHostException, is ConnectException, is NoRouteToHostException ->
                "Sin conexión: verifica la IP del servidor y la red Wi-Fi."
            is SocketTimeoutException ->
                "El servidor no respondió en ${config.timeoutSec} s."
            is IllegalArgumentException -> "URL inválida. Formato: http://IP:PUERTO/v1"
            is IOException -> if (t.message?.contains("Canceled", true) == true) "Cancelado."
            else "Fallo de red: ${t.message ?: "desconocido"}"
            else -> "Error inesperado: ${t.javaClass.simpleName}"
        }
    }

    companion object {
        private const val TAG = "CiceroneLLM"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val MAX_HISTORY = 6
        private const val MAX_TOKENS = 300

        /**
         * La respuesta se pronuncia: breve, sin formato, en español. Incluye los datos del paquete de
         * contenido (lugar, horario, contacto, zonas del croquis) y limita el tema a ese lugar.
         */
        fun systemPrompt(): String {
            val pack = Content.pack ?: return "Eres un robot anfitrión. Responde en español, en máximo tres frases."
            val m = pack.meta
            val facts = pack.facts.values.filter { it.keys.isNotEmpty() || it.id in PROMPT_FACTS }
                .joinToString(" ") { it.spoken.text }
            val places = pack.map?.destinations.orEmpty()
                .joinToString(" ") { d -> "${d.title}: ${d.steps.joinToString(" ")}" }
            return "Eres ${m.persona.name}, el robot anfitrión de ${m.name}, en ${m.place.city}. " +
                "Respondes a visitantes en ${m.persona.language}, con un tono amable y claro. Tu respuesta se leerá " +
                "en voz alta: máximo tres frases, sin listas, sin markdown, sin emojis y sin siglas que deban " +
                "deletrearse. Datos confirmados: $facts " +
                (if (places.isNotBlank()) "Cómo llegar, visto desde donde estás: $places " else "") +
                "Solo respondes sobre ${m.shortName} y lo que se ve aquí. Si te preguntan algo ajeno, dilo con " +
                "amabilidad y ofrece ayuda sobre el lugar. Si no conoces un dato concreto, dilo y sugiere " +
                "consultar al personal; no inventes."
        }

        /** Datos generales que siempre van al servidor (los que tienen claves también van). */
        private val PROMPT_FACTS = setOf("sobre_lugar", "horario", "contacto")

        /** Quita razonamiento visible (<think>) y marcas de formato que el TTS leería. */
        fun cleanForSpeech(raw: String): String = raw
            .replace(Regex("(?s)<think>.*?</think>"), "")
            .replace(Regex("[*_`#>]+"), "")
            .replace(Regex("^\\s*[-•]\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
