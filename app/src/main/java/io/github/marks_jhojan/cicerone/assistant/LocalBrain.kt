package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Pack
import io.github.marks_jhojan.cicerone.pack.SiteMap
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Respuestas por reglas, sin modelo ni servidor: la primera capa del asistente y la red de seguridad
 * cuando el modelo semántico no está.
 *
 * No es una IA: normaliza la pregunta (minúsculas, sin tildes ni signos) y busca intenciones por
 * palabras. Las reglas son genéricas (hora, fecha, clima, horario, contacto, cómo llegar, sobre el
 * robot); lo concreto del lugar sale del paquete activo ([Content.pack]): las «claves» de zonas,
 * datos y temas deciden qué responder.
 *
 * El texto en pantalla ([Answer.display]) y el hablado ([Answer.speech]) pueden diferir:
 * p. ej. un correo se muestra tal cual y se pronuncia «punto», «arroba».
 */
object LocalBrain {

    sealed interface Action {
        /** Abrir Cómo llegar con este destino ya elegido. */
        data class ShowRoute(val zoneId: String) : Action
        /** Abrir el detalle de un tema del Explorador. */
        data class ShowTopic(val topicId: String) : Action
    }

    data class Answer(
        val display: String,
        val speech: String = display,
        val action: Action? = null,
        val tilt: Int = answerTilt,
        /** Intención reconocida (para el registro y el diagnóstico). */
        val intent: String,
    )

    /** Fuente del clima actual: la app usa net/Weather; las pruebas, una falsa. */
    interface WeatherSource {
        /** Clima reciente (temperatura y cielo ya descrito), o null si no hay datos frescos. */
        fun reading(): Reading?

        data class Reading(val tempC: Double, val sky: String)

        object None : WeatherSource {
            override fun reading(): Reading? = null
        }
    }

    @Volatile var weather: WeatherSource = WeatherSource.None

    /** Reloj inyectable para las pruebas. La zona horaria se ajusta siempre a la del paquete. */
    @Volatile var clock: () -> Calendar = { Calendar.getInstance() }

    /** Inclinación de la cabeza al responder (del paquete; 30° si no hay paquete). */
    val answerTilt: Int get() = Content.pack?.dialogues?.answerTilt ?: 30

    /** Respuesta si no cargó ningún paquete de contenido. */
    val NO_CONTENT = Answer(
        display = "Todavía no tengo contenido cargado. Revisa la sección Paquete en Diagnósticos.",
        intent = "sin_contenido",
        tilt = 30,
    )

    /** Respuesta cuando no hay servidor de IA y la pregunta no es frecuente. */
    val OUT_OF_SCOPE: Answer get() = factOrNull("fuera_de_alcance") ?: NO_CONTENT

    /** No se entendió nada (silencio o ruido). */
    val DIDNT_HEAR: Answer get() = factOrNull("no_escuche", "vacio") ?: NO_CONTENT

    /** null = la regla no sabe; probar con el asistente semántico o con el servidor de IA. */
    fun answer(question: String): Answer? {
        val q = normalize(question)
        if (q.isBlank()) return null
        val pack = Content.pack ?: return NO_CONTENT
        val words = q.split(' ').toSet()
        fun has(vararg keys: String) = keys.any { k -> if (' ' in k) k in q else k in words }
        fun hasPrefix(vararg keys: String) = keys.any { k -> words.any { it.startsWith(k) } }

        val asksWhere = has("donde", "llego", "llegar", "ubica", "ubicado", "ubicada", "queda", "quedan",
            "encuentro", "encuentra", "camino", "ruta", "ir", "voy", "dirijo", "mapa", "croquis") ||
            has("como llego", "como voy", "por donde")
        val zone = pack.map?.let { zoneIn(it, q, words) }

        // 0. Conversación general (antes que «hora» → horario y que «dónde estamos» → ruta).
        if (has("que hora es", "que horas son", "me dices la hora", "sabes la hora", "la hora por favor") &&
            !has("a que hora")) return dynamicOrNull("hora")
        if (has("que dia es hoy", "que dia es", "que fecha es", "fecha de hoy", "en que dia estamos", "que dia estamos")) {
            return dynamicOrNull("fecha")
        }
        if (hasPrefix("clima", "temperatura", "llov", "llueve", "lluvia") ||
            has("que tiempo hace", "como esta el tiempo", "hace frio", "hace calor", "va a llover")
        ) return dynamicOrNull("clima")
        if (has("como estas", "que tal estas", "como te va", "como te sientes", "como amaneciste")) return fact("estado")
        if (has("cuantos anos tienes", "que edad tienes", "cuando naciste", "tu edad", "eres nuevo")) return fact("edad")
        if (has("quien te creo", "quien te hizo", "quien te programo", "quien te fabrico", "quien te desarrollo",
                "quien te construyo", "quien te diseno", "quien te invento", "de donde eres")) return fact("creador")
        if (has("eres inteligente", "eres listo", "tienes inteligencia artificial", "usas inteligencia artificial",
                "como piensas", "como me entiendes", "eres una inteligencia artificial")) return fact("inteligente")
        if (has("hablas espanol", "hablas ingles", "que idiomas", "que idioma", "hablas otro idioma",
                "entiendes espanol", "en que idioma")) return fact("idioma")
        if (has("donde estamos", "en que lugar estamos", "que lugar es este", "donde nos encontramos") &&
            !has("parte", "zona")) return fact("sobre_lugar")

        // 1. Cómo llegar: «¿dónde está la cafetería?», «¿cómo llego a la sala…?»
        val home = pack.map?.robotZone
        if (asksWhere && zone != null) return route(zone, "ubicacion:$zone")
        if (asksWhere && home != null && (has("estoy", "estamos") || hasPrefix("salida", "salir"))) {
            return route(home, "ubicacion:$home")
        }
        if (asksWhere && has("bano", "banos", "servicio", "servicios higienicos", "cafeteria", "biblioteca", "secretaria",
                "parqueadero", "estacionamiento")) return fact("fuera_del_mapa", "ubicacion:fuera_del_mapa")

        // 2. Datos del lugar por sus claves (una exhibición, un equipo, un servicio)
        pack.facts.values.firstOrNull { f -> f.keys.any { k -> matches(k, q, words) } }
            ?.let { return Answer(it.spoken.text, it.spoken.speech, intent = "dato:${it.id}") }

        // 3. Temas del Explorador: por sus claves o porque la zona nombrada es también un tema
        pack.topics.firstOrNull { t -> t.id == zone || t.keys.any { k -> matches(k, q, words) } }
            ?.let { return topic(it.id, "tema:${it.id}") }

        // 4. Horario y contacto
        if (has("esta abierto", "estan abiertos", "abren hoy", "atienden hoy", "esta cerrado", "estan cerrados")) {
            return dynamicOrNull("abierto")
        }
        if (has("horario", "horarios", "hora", "horas", "abren", "abre", "cierran", "cierra", "atienden", "atiende", "abierto")) {
            return fact("horario")
        }
        if (has("responsable", "encargado", "encargada", "director", "directora", "contacto", "contactar", "correo",
                "email", "mail", "escribir", "comunicarme", "telefono", "llamar")) return fact("contacto")

        // 5. Sobre el lugar y sobre el robot
        if (pack.meta.placeKeys.any { matches(it, q, words) } && (has("que", "es", "hacen", "hace", "sobre", "cuentame") ||
                hasPrefix("fund", "mision", "historia"))) return fact("sobre_lugar")
        if (has("quien eres", "como te llamas", "tu nombre", "que eres", "eres un robot")) return fact("quien_eres")
        if (has("que puedes", "que sabes", "ayuda", "ayudame", "como funciona", "que haces")) return fact("ayuda")

        // 6. Cortesía
        if (has("gracias", "chao", "adios", "hasta luego", "nos vemos")) return fact("despedida")
        if (has("hola", "buenos dias", "buenas tardes", "buenas noches", "buenas") && words.size <= 4) return fact("saludo")
        return null
    }

    // Constructores de respuestas: también los usan las preguntas frecuentes y el asistente semántico,
    // para que una misma intención suene igual venga de las reglas o de los embeddings.

    /** Ruta del croquis hacia [zone]; null si no hay paquete o el destino no existe. */
    internal fun route(zone: String, intent: String): Answer? {
        val d = Content.pack?.map?.destination(zone) ?: return null
        return Answer(
            display = d.steps.joinToString(" ").ifBlank { d.spoken.text },
            speech = d.spoken.speech,
            action = Action.ShowRoute(zone),
            tilt = d.spoken.tilt,
            intent = intent,
        )
    }

    /** Tema del Explorador [id]; null si no existe. */
    internal fun topicOrNull(id: String, intent: String): Answer? {
        val t = Content.pack?.topic(id) ?: return null
        return Answer(
            display = t.spoken.text,
            speech = t.spoken.speech,
            action = Action.ShowTopic(t.id),
            tilt = t.spoken.tilt,
            intent = intent,
        )
    }

    private fun topic(id: String, intent: String): Answer = topicOrNull(id, intent)!!

    /** Dato del paquete ([id] = id en facts.json); null si no existe. */
    internal fun factOrNull(id: String, intent: String = id): Answer? =
        Content.pack?.facts?.get(id)?.let { Answer(display = it.spoken.text, speech = it.spoken.speech, intent = intent) }

    /** Los datos obligatorios siempre existen en un paquete válido (los exige PackParser). */
    private fun fact(id: String, intent: String = id): Answer = factOrNull(id, intent) ?: NO_CONTENT

    /** Respuestas que cambian con el momento: hora, fecha, clima y si está abierto. null si [id] no es una de ellas. */
    internal fun dynamicOrNull(id: String, intent: String = id): Answer? {
        val pack = Content.pack ?: return null
        // Mismo instante, leído en la zona horaria del lugar (no en la del robot)
        val c = Calendar.getInstance(TimeZone.getTimeZone(pack.meta.place.timeZone)).apply { timeInMillis = clock().timeInMillis }
        return when (id) {
            "hora" -> timeAnswer(c, intent)
            "fecha" -> dateAnswer(c, intent)
            "clima" -> weatherAnswer(pack, intent)
            "abierto" -> openAnswer(pack, c, intent)
            else -> null
        }
    }

    /** ¿Está abierto ahora? Con el horario del paquete y la hora del lugar (no la del robot). */
    private fun openAnswer(pack: Pack, c: Calendar, intent: String): Answer {
        val minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val today = pack.meta.hours.filter { c.get(Calendar.DAY_OF_WEEK) in it.days }.sortedBy { it.openMinute }
        val now = today.firstOrNull { minute >= it.openMinute && minute < it.closeMinute }
        val next = today.firstOrNull { minute < it.openMinute }
        val schedule = pack.facts["horario"]?.spoken
        fun answer(text: String, speech: String) = Answer(display = text, speech = speech, intent = intent)
        return when {
            now != null -> answer(
                "Sí, estamos abiertos. Hoy atendemos hasta las ${clockText(now.closeMinute)}.",
                "Sí, estamos abiertos. Hoy atendemos hasta ${spokenTime(now.closeMinute)}.",
            )
            next != null -> answer(
                "Todavía no. Hoy abrimos a las ${clockText(next.openMinute)}.",
                "Todavía no. Hoy abrimos a ${spokenTime(next.openMinute)}.",
            )
            today.isNotEmpty() -> answer(
                "Ya cerramos por hoy. ${schedule?.text.orEmpty()}".trim(),
                "Ya cerramos por hoy. ${schedule?.speech.orEmpty()}".trim(),
            )
            else -> answer(
                "Hoy no atendemos. ${schedule?.text.orEmpty()}".trim(),
                "Hoy no atendemos. ${schedule?.speech.orEmpty()}".trim(),
            )
        }
    }

    private fun clockText(minute: Int) = "%d:%02d".format(minute / 60, minute % 60)

    private fun period(h: Int) = when {
        h < 6 -> "de la madrugada"
        h < 12 -> "de la mañana"
        h == 12 -> "del mediodía"
        h < 19 -> "de la tarde"
        else -> "de la noche"
    }

    private fun h12(h: Int) = if (h % 12 == 0) 12 else h % 12

    private fun minutesSpoken(m: Int) = when (m) {
        0 -> ""
        15 -> " y cuarto"
        30 -> " y media"
        else -> " y $m"
    }

    /** «las cinco y media de la tarde», «la una de la tarde». */
    internal fun spokenTime(minute: Int): String {
        val h = minute / 60
        val m = minute % 60
        val hour = if (h12(h) == 1) "la una" else "las ${h12(h)}"
        return "$hour${minutesSpoken(m)} ${period(h)}"
    }

    private fun timeAnswer(c: Calendar, intent: String): Answer {
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        val start = if (h12(h) == 1) "Es la una" else "Son las ${h12(h)}"
        val mins = if (m == 0) " en punto" else minutesSpoken(m)
        val clockText = if (h12(h) == 1) "Es la 1:%02d".format(m) else "Son las ${h12(h)}:%02d".format(m)
        return Answer(display = "$clockText ${period(h)}.", speech = "$start$mins ${period(h)}.", intent = intent)
    }

    @Suppress("DEPRECATION") private val ES = Locale("es", "EC")

    private fun dateAnswer(c: Calendar, intent: String): Answer {
        val f = SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy", ES).apply { timeZone = c.timeZone }
        return Answer(display = "Hoy es ${f.format(c.time)}.", intent = intent)
    }

    private fun weatherAnswer(pack: Pack, intent: String): Answer {
        val city = pack.meta.place.city
        val w = weather.reading()
        if (w == null) {
            val typical = pack.meta.place.typicalWeather
            val lead = "Ahora no tengo conexión para consultar el clima."
            return Answer(
                display = listOfNotNull(lead, typical?.text).joinToString(" "),
                speech = listOfNotNull(lead, typical?.speech).joinToString(" "),
                intent = intent,
            )
        }
        val t = Math.round(w.tempC)
        return Answer(
            display = "En $city ahora está ${w.sky} y hace $t °C.",
            speech = "En $city ahora está ${w.sky} y hace $t grados.",
            intent = intent,
        )
    }

    /** Clave de un paquete en la pregunta: frase completa, o prefijo de alguna palabra. */
    private fun matches(key: String, q: String, words: Set<String>): Boolean =
        key.isNotBlank() && if (' ' in key) key in q else words.any { it.startsWith(key) }

    /** Zona del croquis (con destino) mencionada en la pregunta. */
    private fun zoneIn(map: SiteMap, q: String, words: Set<String>): String? =
        map.zones.firstOrNull { z ->
            map.destination(z.id) != null && (z.keys + normalize(z.label)).any { matches(it, q, words) }
        }?.id

    /** minúsculas, sin tildes, sin signos; quita la palabra de activación si quedó en el texto. */
    fun normalize(s: String): String {
        val noAccents = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        return noAccents
            .replace(Regex("[^a-z0-9ñ ]"), " ")
            .replace(Regex("\\bhola robot\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
