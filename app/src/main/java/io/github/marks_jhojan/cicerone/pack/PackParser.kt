package io.github.marks_jhojan.cicerone.pack

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.util.Calendar
import java.util.TimeZone

/** Resultado de cargar un paquete: o el paquete listo (con advertencias) o la lista de errores. */
sealed interface PackResult {
    data class Ok(val pack: Pack, val warnings: List<String>) : PackResult
    data class Invalid(val errors: List<String>) : PackResult
}

/**
 * Convierte los archivos JSON de un paquete (y los del paquete base `core`) en un [Pack] validado.
 *
 * Es código JVM puro (Gson): se prueba sin Android. Nunca lanza excepciones por contenido mal
 * escrito; devuelve [PackResult.Invalid] con mensajes que dicen archivo y campo, para mostrarlos
 * en Diagnósticos en vez de cerrar la app.
 *
 * Orden: se lee `pack.json`, se sustituyen las plantillas (`{lugar}`, `{lugar_corto}`, `{robot}`,
 * `{ciudad}`, `{creador}`) en todos los demás archivos, y se combinan `core` + paquete: los datos y
 * líneas del paquete reemplazan a los de `core` con el mismo id; las preguntas frecuentes, las
 * intenciones y las correcciones de voz se suman.
 */
object PackParser {

    const val PACK = "pack.json"
    const val FACTS = "facts.json"
    const val DIALOGUES = "dialogues.json"
    const val TOPICS = "topics.json"
    const val MAP = "map.json"
    const val FAQ = "faq.json"
    const val INTENTS = "intents.json"
    const val SPEECH_FIXES = "speech_fixes.json"
    val FILES = listOf(PACK, FACTS, DIALOGUES, TOPICS, MAP, FAQ, INTENTS, SPEECH_FIXES)

    /** Datos que el motor usa siempre (reglas de [io.github.marks_jhojan.cicerone.assistant.LocalBrain]). */
    val REQUIRED_FACTS = listOf(
        "sobre_lugar", "horario", "contacto", "ayuda", "quien_eres", "saludo", "despedida",
        "fuera_de_alcance", "no_escuche", "fuera_del_mapa",
        "estado", "edad", "creador", "inteligente", "idioma",
    )

    /** Respuestas que calcula la app en el momento (acción «dinamico»). */
    val DYNAMIC_TARGETS = setOf("hora", "fecha", "clima", "abierto")

    private val DAYS = mapOf(
        "dom" to Calendar.SUNDAY, "lun" to Calendar.MONDAY, "mar" to Calendar.TUESDAY,
        "mie" to Calendar.WEDNESDAY, "jue" to Calendar.THURSDAY, "vie" to Calendar.FRIDAY,
        "sab" to Calendar.SATURDAY,
    )

    fun parse(packFiles: Map<String, String>, coreFiles: Map<String, String> = emptyMap()): PackResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val ctx = Ctx(errors)

        val packJson = packFiles[PACK] ?: return PackResult.Invalid(listOf("$PACK requerido"))
        val metaObj = ctx.obj(packJson, PACK) ?: return PackResult.Invalid(errors)
        val meta = ctx.meta(metaObj) ?: return PackResult.Invalid(errors)

        val vars = mapOf(
            "lugar" to meta.name, "lugar_corto" to meta.shortName, "robot" to meta.persona.name,
            "ciudad" to meta.place.city, "creador" to meta.persona.creator,
        )
        fun load(files: Map<String, String>, name: String): JsonObject? =
            files[name]?.let { ctx.obj(fill(it, vars), if (files === coreFiles) "core/$name" else name) }

        // Datos: core primero, el paquete los reemplaza por id.
        val facts = LinkedHashMap<String, Fact>()
        listOf(coreFiles, packFiles).forEach { files ->
            load(files, FACTS)?.let { o -> ctx.facts(o).forEach { facts[it.id] = it } }
        }
        (REQUIRED_FACTS - facts.keys).forEach { errors += "$FACTS: falta el dato obligatorio «$it»" }

        // Diálogos: líneas por id; saludos del paquete si los trae.
        val coreDlg = load(coreFiles, DIALOGUES)?.let { ctx.dialogues(it, DIALOGUES) }
        val packDlg = load(packFiles, DIALOGUES)?.let { ctx.dialogues(it, DIALOGUES) }
        val dialogues = mergeDialogues(coreDlg, packDlg)
        (Dialogues.REQUIRED - dialogues.lines.keys).forEach { errors += "$DIALOGUES: falta la línea «$it»" }
        if (dialogues.greetings.isEmpty()) errors += "$DIALOGUES: «saludos» no puede estar vacío"

        val topics = load(packFiles, TOPICS)?.let { ctx.topics(it) }.orEmpty()
        topics.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach { errors += "$TOPICS: id repetido «$it»" }
        if (topics.isEmpty()) warnings += "$TOPICS: el paquete no tiene temas; el Explorador quedará vacío"

        val map = load(packFiles, MAP)?.let { ctx.map(it) }
        if (map == null && MAP !in packFiles) warnings += "$MAP: el paquete no tiene croquis; «Cómo llegar» quedará vacío"

        val fixes = listOf(coreFiles, packFiles).flatMap { files -> load(files, SPEECH_FIXES)?.let { ctx.fixes(it) }.orEmpty() }

        val refs = Refs(
            facts = facts.keys,
            zones = map?.destinations?.map { it.zoneId }?.toSet().orEmpty(),
            topics = topics.map { it.id }.toSet(),
        )
        val faq = mergeList(load(coreFiles, FAQ), load(packFiles, FAQ), "preguntas", keepFrom = "umbral")
        faq?.let { ctx.checkActions(it, "preguntas", FAQ, refs) }
        val intents = mergeList(load(coreFiles, INTENTS), load(packFiles, INTENTS), "intenciones", keepFrom = "calibracion")
        intents?.let { ctx.checkActions(it, "intenciones", INTENTS, refs) }
        if (faq == null) warnings += "$FAQ: sin preguntas frecuentes"
        if (intents == null) warnings += "$INTENTS: sin intenciones; el asistente semántico no se activará"

        (packFiles.keys - FILES.toSet()).filter { it.endsWith(".json") }
            .forEach { warnings += "$it: archivo desconocido, se ignora" }

        if (errors.isNotEmpty()) return PackResult.Invalid(errors)
        return PackResult.Ok(
            Pack(
                meta = meta,
                facts = facts,
                dialogues = dialogues,
                topics = topics,
                map = map,
                faqJson = faq?.toString(),
                intentsJson = intents?.toString(),
                speechFixes = fixes,
            ),
            warnings,
        )
    }

    /** Reemplaza `{clave}` por su valor ya escapado para ir dentro de una cadena JSON. */
    internal fun fill(json: String, vars: Map<String, String>): String {
        var out = json
        for ((k, v) in vars) out = out.replace("{$k}", JsonPrimitive(v).toString().removeSurrounding("\""))
        return out
    }

    private fun mergeDialogues(core: Dialogues?, pack: Dialogues?): Dialogues = Dialogues(
        greetings = pack?.greetings?.takeIf { it.isNotEmpty() } ?: core?.greetings.orEmpty(),
        greetingTilt = pack?.greetingTilt ?: core?.greetingTilt ?: 25,
        answerTilt = pack?.answerTilt ?: core?.answerTilt ?: 30,
        standbyTilt = pack?.standbyTilt ?: core?.standbyTilt ?: 0,
        lines = core?.lines.orEmpty() + pack?.lines.orEmpty(),
    )

    /**
     * Junta la lista [key] de core y del paquete; un elemento del paquete con el mismo «id» que uno de
     * core lo reemplaza en su lugar. Los demás campos salen del paquete (o de core).
     */
    private fun mergeList(core: JsonObject?, pack: JsonObject?, key: String, keepFrom: String): JsonObject? {
        if (core == null && pack == null) return null
        val out = (pack ?: core)!!.deepCopy()
        if (!out.has(keepFrom) && core?.has(keepFrom) == true) out.add(keepFrom, core.get(keepFrom))
        fun id(e: JsonElement) = (e as? JsonObject)?.get("id")?.takeIf { it.isJsonPrimitive }?.asString
        val packItems = (pack?.get(key) as? JsonArray)?.toList().orEmpty()
        val byId = packItems.mapNotNull { e -> id(e)?.let { it to e } }.toMap()
        val all = JsonArray()
        (core?.get(key) as? JsonArray)?.forEach { e -> all.add(id(e)?.let { byId[it] } ?: e) }
        val used = (core?.get(key) as? JsonArray)?.mapNotNull { id(it) }?.toSet().orEmpty()
        packItems.filter { id(it) !in used }.forEach { all.add(it) }
        out.add(key, all)
        return out
    }

    private class Refs(val facts: Set<String>, val zones: Set<String>, val topics: Set<String>)

    /** Lectura con mensajes de error; cada función devuelve null o un valor por defecto si falla. */
    private class Ctx(val errors: MutableList<String>) {

        fun obj(json: String, file: String): JsonObject? = runCatching { JsonParser.parseString(json).asJsonObject }
            .getOrElse { errors += "$file: JSON mal formado (${it.message?.substringBefore('\n')})"; null }

        fun str(o: JsonObject, key: String, where: String, required: Boolean = true): String? {
            val e = o.get(key)
            if (e != null && e.isJsonPrimitive && e.asJsonPrimitive.isString && e.asString.isNotBlank()) return e.asString
            if (required) errors += "$where: falta «$key» (texto)"
            return null
        }

        fun num(o: JsonObject, key: String, where: String): Double? {
            val e = o.get(key)
            if (e != null && e.isJsonPrimitive && e.asJsonPrimitive.isNumber) return e.asDouble
            errors += "$where: falta «$key» (número)"
            return null
        }

        fun strings(o: JsonObject, key: String): List<String> =
            (o.get(key) as? JsonArray)?.mapNotNull { e -> e.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() } }.orEmpty()

        fun point(e: JsonElement?, where: String): P? {
            val a = e as? JsonArray
            if (a == null || a.size() != 2 || a.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isNumber }) {
                errors += "$where: se esperaba un punto [x, y]"
                return null
            }
            val p = P(a[0].asFloat, a[1].asFloat)
            if (p.x !in 0f..1f || p.y !in 0f..1f) errors += "$where: el punto [${p.x}, ${p.y}] está fuera de 0…1"
            return p
        }

        /** {"texto": …, "voz": …?, "inclinacion": …?}; si es una cadena, texto = voz. */
        fun spoken(e: JsonElement?, where: String, defaultTilt: Int = 0): Spoken? {
            if (e != null && e.isJsonPrimitive && e.asJsonPrimitive.isString) return Spoken(e.asString, e.asString, defaultTilt)
            val o = e as? JsonObject ?: run { errors += "$where: falta el texto hablado"; return null }
            val text = str(o, "texto", where) ?: return null
            val speech = str(o, "voz", where, required = false) ?: text
            val tilt = o.get("inclinacion")?.takeIf { it.isJsonPrimitive }?.asInt ?: defaultTilt
            return Spoken(text, speech, tilt)
        }

        fun <E : Enum<E>> enumOf(values: Array<E>, json: (E) -> String, o: JsonObject, key: String, where: String, default: E): E {
            val raw = str(o, key, where, required = false) ?: return default
            return values.firstOrNull { json(it) == raw } ?: run {
                errors += "$where: «$key» = «$raw» no existe (usa: ${values.joinToString { json(it) }})"
                default
            }
        }

        fun minutes(raw: String?, where: String): Int? {
            val m = raw?.let { Regex("^(\\d{1,2}):(\\d{2})$").find(it.trim()) }
            val h = m?.groupValues?.get(1)?.toInt()
            val min = m?.groupValues?.get(2)?.toInt()
            if (h == null || min == null || h > 23 || min > 59) {
                errors += "$where: hora inválida «$raw» (formato HH:MM)"
                return null
            }
            return h * 60 + min
        }

        fun meta(o: JsonObject): PackMeta? {
            val w = PACK
            val id = str(o, "id", w)
            val name = str(o, "nombre", w)
            val persona = (o.get("persona") as? JsonObject).also { if (it == null) errors += "$w: falta «persona»" }
            val place = (o.get("lugar") as? JsonObject).also { if (it == null) errors += "$w: falta «lugar»" }
            val pName = persona?.let { str(it, "nombre", "$w persona") }
            val creator = persona?.let { str(it, "creador", "$w persona") }
            val language = persona?.let { str(it, "idioma", "$w persona", required = false) } ?: "español"
            val city = place?.let { str(it, "ciudad", "$w lugar") }
            val lat = place?.let { num(it, "latitud", "$w lugar") }
            val lon = place?.let { num(it, "longitud", "$w lugar") }
            val tz = place?.let { str(it, "zona_horaria", "$w lugar") }
            if (tz != null && TimeZone.getTimeZone(tz).id != tz) errors += "$w lugar: zona horaria desconocida «$tz»"
            val typical = place?.get("clima_tipico")?.let { spoken(it, "$w lugar.clima_tipico") }
            val hours = (o.get("horario") as? JsonArray)?.mapIndexedNotNull { i, e -> slot(e, "$w horario[$i]") }
            if (hours.isNullOrEmpty()) errors += "$w: «horario» debe tener al menos una franja"
            val accent = enumOf(Accent.values(), { it.json }, o, "acento", w, Accent.CYAN)
            if (id == null || name == null || pName == null || creator == null || city == null || lat == null ||
                lon == null || tz == null || hours.isNullOrEmpty()
            ) return null
            return PackMeta(
                id = id,
                version = str(o, "version", w, required = false) ?: "1",
                name = name,
                shortName = str(o, "nombre_corto", w, required = false) ?: name,
                persona = Persona(pName, creator, language),
                place = Place(city, lat, lon, tz, typical),
                hours = hours,
                accent = accent,
                placeKeys = strings(o, "claves_lugar").map(::norm),
                logo = str(o, "logo", w, required = false),
                suggestions = strings(o, "sugerencias"),
            )
        }

        fun slot(e: JsonElement, where: String): OpenSlot? {
            val o = e as? JsonObject ?: run { errors += "$where: se esperaba un objeto"; return null }
            val days = strings(o, "dias").map { d ->
                DAYS[norm(d).take(3)] ?: run { errors += "$where: día desconocido «$d»"; -1 }
            }.filter { it > 0 }.toSet()
            if (days.isEmpty()) errors += "$where: «dias» vacío"
            val open = minutes(str(o, "abre", where), "$where abre")
            val close = minutes(str(o, "cierra", where), "$where cierra")
            if (open != null && close != null && open >= close) errors += "$where: «abre» debe ser antes de «cierra»"
            if (days.isEmpty() || open == null || close == null || open >= close) return null
            return OpenSlot(days, open, close)
        }

        fun facts(o: JsonObject): List<Fact> = (o.get("datos") as? JsonArray)?.mapIndexedNotNull { i, e ->
            val w = "$FACTS datos[$i]"
            val f = e as? JsonObject ?: return@mapIndexedNotNull null
            val id = str(f, "id", w) ?: return@mapIndexedNotNull null
            val spoken = spoken(f, "$w ($id)") ?: return@mapIndexedNotNull null
            Fact(id, spoken, strings(f, "claves").map(::norm))
        } ?: run { errors += "$FACTS: falta la lista «datos»"; emptyList() }

        fun dialogues(o: JsonObject, file: String): Dialogues {
            val lines = (o.get("lineas") as? JsonObject)?.entrySet()?.mapNotNull { (k, v) ->
                spoken(v, "$file lineas.$k", defaultTilt = 25)?.let { k to it }
            }?.toMap().orEmpty()
            fun tilt(key: String) = o.get(key)?.takeIf { it.isJsonPrimitive }?.asInt
            return Dialogues(
                greetings = strings(o, "saludos"),
                greetingTilt = tilt("inclinacion_saludo") ?: 25,
                answerTilt = tilt("inclinacion_respuesta") ?: 30,
                standbyTilt = tilt("inclinacion_reposo") ?: 0,
                lines = lines,
            )
        }

        fun topics(o: JsonObject): List<Topic> = (o.get("temas") as? JsonArray)?.mapIndexedNotNull { i, e ->
            val t = e as? JsonObject ?: return@mapIndexedNotNull null
            val id = str(t, "id", "$TOPICS temas[$i]") ?: return@mapIndexedNotNull null
            val w = "$TOPICS temas[$i] ($id)"
            val title = str(t, "titulo", w)
            val summary = str(t, "resumen", w)
            val spoken = spoken(t.get("voz"), "$w voz", defaultTilt = 20)
            val sections = (t.get("secciones") as? JsonArray)?.mapNotNull { s ->
                (s as? JsonObject)?.let { so -> str(so, "titulo", "$w secciones")?.let { Topic.Section(it, strings(so, "items")) } }
            }.orEmpty()
            if (title == null || summary == null || spoken == null) return@mapIndexedNotNull null
            Topic(
                id = id,
                group = enumOf(Topic.Group.values(), { it.json }, t, "grupo", w, Topic.Group.AREA),
                kicker = str(t, "etiqueta", w, required = false).orEmpty(),
                title = title,
                summary = summary,
                sections = sections,
                spoken = spoken,
                anim = enumOf(Anim.values(), { it.json }, t, "animacion", w, Anim.ORBITS),
                accent = enumOf(Accent.values(), { it.json }, t, "acento", w, Accent.CYAN),
                icon = enumOf(Icon.values(), { it.json }, t, "icono", w, Icon.ROBOT),
                meta = str(t, "meta", w, required = false).orEmpty(),
                keys = strings(t, "claves").map(::norm),
            )
        } ?: run { errors += "$TOPICS: falta la lista «temas»"; emptyList() }

        fun map(o: JsonObject): SiteMap? {
            val w = MAP
            val aspect = num(o, "aspecto", w)?.toFloat()
            val outline = (o.get("contorno") as? JsonArray)?.mapIndexedNotNull { i, e -> point(e, "$w contorno[$i]") }
            if (outline == null || outline.size < 3) errors += "$w: «contorno» necesita al menos 3 puntos"
            val door = (o.get("puerta") as? JsonArray)?.takeIf { it.size() == 2 }?.let { it[0].asFloat to it[1].asFloat }
                ?: run { errors += "$w: «puerta» debe ser [x_izquierda, x_derecha]"; null }
            val robot = point(o.get("robot"), "$w robot")
            val dock = o.get("base_carga")?.let { point(it, "$w base_carga") }
            val zones = (o.get("zonas") as? JsonArray)?.mapIndexedNotNull { i, e -> zone(e, "$w zonas[$i]") }.orEmpty()
            val ids = zones.map { it.id }.toSet()
            val destinations = (o.get("destinos") as? JsonArray)?.mapIndexedNotNull { i, e ->
                destination(e, "$w destinos[$i]", ids)
            }.orEmpty()
            val robotZone = str(o, "zona_robot", w)
            if (robotZone != null && destinations.none { it.zoneId == robotZone }) {
                errors += "$w: «zona_robot» = «$robotZone» no tiene destino"
            }
            if (destinations.isEmpty()) errors += "$w: no hay destinos"
            if (aspect == null || outline == null || outline.size < 3 || door == null || robot == null || robotZone == null) return null
            return SiteMap(aspect, outline, door, robot, dock, robotZone, zones, destinations)
        }

        fun zone(e: JsonElement, where: String): SiteMap.Zone? {
            val z = e as? JsonObject ?: return null
            val id = str(z, "id", where) ?: return null
            val w = "$where ($id)"
            val label = str(z, "nombre", w)
            val rect = (z.get("rect") as? JsonArray)?.takeIf { a -> a.size() == 4 && a.all { it.isJsonPrimitive } }
                ?.map { it.asFloat }
            if (rect == null) errors += "$w: «rect» debe ser [izquierda, arriba, derecha, abajo]"
            else if (rect.any { it !in 0f..1f } || rect[0] >= rect[2] || rect[1] >= rect[3]) errors += "$w: «rect» fuera de 0…1 o invertido"
            if (label == null || rect == null) return null
            return SiteMap.Zone(
                id, label, rect[0], rect[1], rect[2], rect[3],
                accent = enumOf(Accent.values(), { it.json }, z, "acento", w, Accent.CYAN),
                isDestination = z.get("destino")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true,
                keys = strings(z, "claves").map(::norm),
            )
        }

        fun destination(e: JsonElement, where: String, zoneIds: Set<String>): SiteMap.Destination? {
            val d = e as? JsonObject ?: return null
            val zoneId = str(d, "zona", where) ?: return null
            val w = "$where ($zoneId)"
            if (zoneId !in zoneIds) errors += "$w: la zona «$zoneId» no existe en «zonas»"
            val title = str(d, "titulo", w)
            val route = (d.get("ruta") as? JsonArray)?.mapIndexedNotNull { i, p -> point(p, "$w ruta[$i]") }
            if (route.isNullOrEmpty()) errors += "$w: «ruta» necesita al menos un punto"
            val spoken = spoken(d.get("voz"), "$w voz", defaultTilt = 20)
            if (title == null || route.isNullOrEmpty() || spoken == null) return null
            return SiteMap.Destination(zoneId, title, str(d, "subtitulo", w, required = false).orEmpty(), route,
                strings(d, "pasos"), spoken)
        }

        fun fixes(o: JsonObject): List<Pair<Regex, String>> = (o.get("correcciones") as? JsonArray)?.mapIndexedNotNull { i, e ->
            val f = e as? JsonObject ?: return@mapIndexedNotNull null
            val w = "$SPEECH_FIXES correcciones[$i]"
            val pattern = str(f, "patron", w) ?: return@mapIndexedNotNull null
            val to = f.get("reemplazo")?.takeIf { it.isJsonPrimitive }?.asString
                ?: run { errors += "$w: falta «reemplazo»"; return@mapIndexedNotNull null }
            runCatching { Regex(pattern) to to }.getOrElse { errors += "$w: expresión regular inválida «$pattern»"; null }
        }.orEmpty()

        /** Cada «accion» de una pregunta o intención debe apuntar a algo que existe. */
        fun checkActions(o: JsonObject, key: String, file: String, refs: Refs) {
            (o.get(key) as? JsonArray)?.forEachIndexed { i, e ->
                val item = e as? JsonObject ?: return@forEachIndexed
                val id = item.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: "#$i"
                val a = item.get("accion") as? JsonObject ?: return@forEachIndexed
                val type = a.get("tipo")?.takeIf { it.isJsonPrimitive }?.asString
                val target = a.get("destino")?.takeIf { it.isJsonPrimitive }?.asString
                val problem = when (type) {
                    "dato" -> if (target !in refs.facts) "dato desconocido: $target" else null
                    "ruta" -> if (target !in refs.zones) "ruta desconocida: $target" else null
                    "tema" -> if (target !in refs.topics) "tema desconocido: $target" else null
                    "dinamico" -> if (target !in DYNAMIC_TARGETS) "dinámico desconocido: $target" else null
                    "texto", "fuera" -> null
                    else -> "tipo de acción desconocido: $type"
                }
                problem?.let { errors += "$file $id: $it" }
            }
        }
    }

    /** Minúsculas y sin tildes: así se comparan las claves con la pregunta normalizada. */
    fun norm(s: String): String = java.text.Normalizer.normalize(s.lowercase().trim(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
}
