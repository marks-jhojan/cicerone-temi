package io.github.marks_jhojan.cicerone.pack

/**
 * Paquetes mínimos para las pruebas: un lugar inventado («Casa de Prueba») con lo justo para
 * ejercitar reglas, rutas, temas y validaciones. Los tests copian el mapa y cambian un archivo.
 */
object TestPacks {

    val CORE: Map<String, String> = mapOf(
        PackParser.DIALOGUES to """
            {"saludos": ["Hola, soy {robot}."],
             "inclinacion_saludo": 25, "inclinacion_respuesta": 30, "inclinacion_reposo": 0,
             "lineas": {
               "abrir_explorador": {"texto": "Esto es {lugar_corto}.", "inclinacion": 30},
               "abrir_direcciones": "¿A dónde quieres ir?",
               "abrir_chat": "Pregúntame.",
               "chat_sin_servidor": "Sin servidor.",
               "chat_pensando": "Déjame pensar.",
               "chat_error": "Error.",
               "prueba_voz": "Prueba de voz."
             }}
        """.trimIndent(),
        PackParser.FACTS to """
            {"datos": [
              {"id": "quien_eres", "texto": "Soy {robot}, el anfitrión de {lugar}."},
              {"id": "saludo", "texto": "¡Hola!"},
              {"id": "despedida", "texto": "¡Adiós!"},
              {"id": "fuera_de_alcance", "texto": "No lo sé."},
              {"id": "no_escuche", "texto": "No te escuché."},
              {"id": "fuera_del_mapa", "texto": "No está en mi croquis."},
              {"id": "estado", "texto": "Muy bien."},
              {"id": "edad", "texto": "No tengo edad."},
              {"id": "creador", "texto": "Me programó {creador}."},
              {"id": "inteligente", "texto": "Uso un modelo local."},
              {"id": "idioma", "texto": "Hablo español."},
              {"id": "ayuda", "texto": "Pregúntame por {lugar_corto}."}
            ]}
        """.trimIndent(),
        PackParser.FAQ to """{"umbral": {"minimo": 0.9}, "preguntas": [
            {"id": "c1", "pregunta": "¿Qué hora es?", "accion": {"tipo": "dinamico", "destino": "hora"}}]}""",
    )

    val HOUSE: Map<String, String> = mapOf(
        PackParser.PACK to """
            {"id": "casa", "version": "1", "nombre": "Casa de Prueba", "nombre_corto": "la Casa",
             "persona": {"nombre": "Robi", "creador": "el equipo de pruebas"},
             "lugar": {"ciudad": "Villa Test", "latitud": -2.9, "longitud": -79.0, "zona_horaria": "America/Guayaquil",
                       "clima_tipico": {"texto": "Suele ser templado.", "voz": "Suele ser templado, de verdad."}},
             "horario": [{"dias": ["lun", "mar", "miércoles", "jue", "vie"], "abre": "09:00", "cierra": "17:00"}],
             "acento": "verde", "claves_lugar": ["casa", "Prueba"]}
        """.trimIndent(),
        PackParser.FACTS to """
            {"datos": [
              {"id": "sobre_lugar", "texto": "{lugar} es un lugar de pruebas en {ciudad}."},
              {"id": "horario", "texto": "Abrimos de 9:00 a 17:00.", "voz": "Abrimos de nueve a cinco."},
              {"id": "contacto", "texto": "Escribe a hola@ejemplo.com."},
              {"id": "piano", "texto": "Tenemos un piano de cola.", "claves": ["piano", "Teclado"]}
            ]}
        """.trimIndent(),
        PackParser.TOPICS to """
            {"temas": [
              {"id": "musica", "grupo": "area", "etiqueta": "ÁREA 1", "titulo": "Música", "resumen": "Sala de música.",
               "secciones": [{"titulo": "Qué hay", "items": ["Piano"]}],
               "voz": {"texto": "En música hay un piano.", "inclinacion": 20},
               "animacion": "circuito", "acento": "primario", "icono": "chip", "meta": "PIANO", "claves": ["musica"]},
              {"id": "talleres", "grupo": "extra", "titulo": "Talleres", "resumen": "Talleres.",
               "voz": "Hay talleres cada sábado."}
            ]}
        """.trimIndent(),
        PackParser.MAP to """
            {"aspecto": 1.5, "contorno": [[0,0],[1,0],[1,1],[0,1]], "puerta": [0.4, 0.6],
             "robot": [0.5, 0.9], "base_carga": [0.1, 0.1], "zona_robot": "entrada",
             "zonas": [
               {"id": "sala", "nombre": "Sala de Música", "rect": [0.0, 0.0, 0.5, 0.5], "acento": "primario", "claves": ["sala de musica", "musica"]},
               {"id": "pasillo", "nombre": "Pasillo", "rect": [0.45, 0.5, 0.55, 1.0], "acento": "neutro", "destino": false},
               {"id": "entrada", "nombre": "Entrada", "rect": [0.4, 0.85, 0.6, 1.0], "claves": ["entrada", "salida"]}
             ],
             "destinos": [
               {"zona": "sala", "titulo": "Sala de Música", "subtitulo": "Al fondo", "ruta": [[0.5,0.9],[0.25,0.25]],
                "pasos": ["Camina al fondo.", "Gira a la izquierda."], "voz": {"texto": "La sala está al fondo.", "inclinacion": 20}},
               {"zona": "entrada", "titulo": "Entrada", "ruta": [[0.5,0.9]], "pasos": ["Estás aquí."], "voz": "Estás en la entrada."}
             ]}
        """.trimIndent(),
        PackParser.FAQ to """{"preguntas": [
            {"id": "p1", "pregunta": "¿Hay piano?", "accion": {"tipo": "dato", "destino": "piano"}},
            {"id": "p2", "pregunta": "¿Dónde está la sala?", "accion": {"tipo": "ruta", "destino": "sala"}}]}""",
        PackParser.INTENTS to """{"calibracion": {"tau": 0.3, "delta": 0.05}, "intenciones": [
            {"id": "ubicacion:sala", "titulo": "ir a la sala", "accion": {"tipo": "ruta", "destino": "sala"}, "ejemplos": ["donde esta la sala"]},
            {"id": "tema:musica", "titulo": "música", "accion": {"tipo": "tema", "destino": "musica"}, "ejemplos": ["que hay en musica"]}]}""",
        PackParser.SPEECH_FIXES to """{"correcciones": [{"patron": "\\bpia no\\b", "reemplazo": "piano"}]}""",
    )

    fun house(): Pack = (PackParser.parse(HOUSE, CORE) as PackResult.Ok).pack
}
