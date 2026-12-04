package io.github.marks_jhojan.cicerone.net

import android.util.Log
import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Clima actual del lugar del paquete de contenido para responder «¿qué clima hace?».
 *
 * Usa Open-Meteo (gratis, sin clave). Se consulta al arrancar y cada [REFRESH_MS]; la respuesta de Temi
 * usa el último dato guardado, así nunca espera a la red. Si no hay internet o el dato tiene más de
 * [MAX_AGE_MS], Temi lo dice en vez de inventar.
 */
object Weather : LocalBrain.WeatherSource {

    data class Snapshot(val tempC: Double, val code: Int, val atMillis: Long)

    const val REFRESH_MS = 30 * 60_000L
    const val MAX_AGE_MS = 2 * 60 * 60_000L
    private const val TAG = "CiceroneWeather"

    /** Se arma en [init] con las coordenadas del paquete; null = clima desactivado. */
    @Volatile private var url: String? = null

    @Volatile var current: Snapshot? = null
    @Volatile private var inFlight = false

    /** null en pruebas unitarias: no se toca la red. */
    @Volatile var client: OkHttpClient? = null

    fun init(latitude: Double, longitude: Double) {
        url = "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code"
            .format(java.util.Locale.US, latitude, longitude)
        if (client == null) {
            client = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
        }
        refresh()
    }

    fun isFresh(now: Long = System.currentTimeMillis()): Boolean =
        current?.let { now - it.atMillis <= MAX_AGE_MS } ?: false

    fun refreshIfStale(now: Long = System.currentTimeMillis()) {
        val c = current
        if (c == null || now - c.atMillis > REFRESH_MS) refresh()
    }

    fun refresh() {
        val http = client ?: return
        val url = url ?: return
        if (inFlight) return
        inFlight = true
        http.newCall(Request.Builder().url(url).get().build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                inFlight = false
                Log.w(TAG, "Sin clima: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    inFlight = false
                    val body = it.body?.string()
                    if (!it.isSuccessful || body == null) {
                        Log.w(TAG, "Sin clima: HTTP ${it.code}")
                        return
                    }
                    runCatching {
                        val cur = JSONObject(body).getJSONObject("current")
                        Snapshot(cur.getDouble("temperature_2m"), cur.getInt("weather_code"), System.currentTimeMillis())
                    }.onSuccess { s ->
                        current = s
                        Log.i(TAG, "Clima: ${s.tempC} °C · código ${s.code}")
                    }.onFailure { e -> Log.w(TAG, "Respuesta de clima inválida: ${e.message}") }
                }
            }
        })
    }

    override fun reading(): LocalBrain.WeatherSource.Reading? {
        refreshIfStale()
        val w = current?.takeIf { isFresh() } ?: return null
        return LocalBrain.WeatherSource.Reading(w.tempC, describe(w.code))
    }

    /** Descripción en español del código WMO que devuelve Open-Meteo. */
    fun describe(code: Int): String = when (code) {
        0 -> "despejado"
        1 -> "mayormente despejado"
        2 -> "parcialmente nublado"
        3 -> "nublado"
        45, 48 -> "con neblina"
        51, 53, 55, 56, 57 -> "con llovizna"
        61, 63, 66, 80, 81 -> "con lluvia"
        65, 67, 82 -> "con lluvia fuerte"
        71, 73, 75, 77, 85, 86 -> "con nieve"
        95, 96, 99 -> "con tormenta"
        else -> "variable"
    }
}
