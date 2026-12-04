# Paquetes de contenido

Un paquete es una carpeta en `app/src/main/assets/packs/<id>/` con archivos JSON. Al arrancar, la app carga el paquete base **`core`** y el paquete elegido en Ajustes (`museo-demo` por defecto), y los combina:

- **Datos y líneas del guion:** el paquete reemplaza los de `core` que tengan el mismo `id`.
- **Preguntas frecuentes e intenciones:** se suman. Un elemento del paquete con el mismo `id` que uno de `core` lo reemplaza.
- **Correcciones de voz:** se suman.

Si algo está mal escrito, la app **no se cierra**. Diagnósticos → *Paquete de contenido* lista cada error con archivo, campo e id. El asistente responde que no tiene contenido.

## Plantillas

En cualquier texto se pueden usar estos marcadores, que se llenan con `pack.json`:

| Marcador | Valor |
|---|---|
| `{robot}` | `persona.nombre` |
| `{creador}` | `persona.creador` |
| `{lugar}` | `nombre` |
| `{lugar_corto}` | `nombre_corto` |
| `{ciudad}` | `lugar.ciudad` |

## Texto hablado

Todo lo que el robot dice puede tener dos formas:

```json
{"texto": "Escribe a hola@ejemplo.com.", "voz": "Escribe a hola, arroba ejemplo punto com."}
```

`texto` se muestra en pantalla y `voz` es lo que lee el TTS. Si no hay `voz`, se lee `texto`. Una cadena sola equivale a `{"texto": …}`. `inclinacion` es el ángulo de la cabeza de Temi en grados (−25 a 55).

## `pack.json` (obligatorio)

```json
{
  "id": "mi-lugar",
  "version": "1.0",
  "nombre": "Centro de Visitantes Ejemplo",
  "nombre_corto": "el Centro",
  "persona": {"nombre": "Cicerone", "creador": "Tu Nombre", "idioma": "español"},
  "lugar": {
    "ciudad": "Ciudad Ejemplo", "latitud": 0.0, "longitud": 0.0, "zona_horaria": "America/Guayaquil",
    "clima_tipico": {"texto": "Aquí suele hacer calor."}
  },
  "horario": [{"dias": ["lun", "mar", "mie", "jue", "vie"], "abre": "08:00", "cierra": "17:00"}],
  "acento": "cian",
  "claves_lugar": ["centro"],
  "sugerencias": ["¿Cuál es el horario?"]
}
```

- `zona_horaria`: identificador IANA. «¿Está abierto?» usa la hora del lugar, no la del robot.
- `horario`: franjas con días (`dom lun mar mie jue vie sab`) y horas `HH:MM`. Puede haber varias franjas por día.
- `acento` (y el de zonas y temas): `cian`, `verde`, `primario`, `rubi` o `neutro`.
- `claves_lugar`: palabras con que los visitantes nombran el sitio («¿qué es el *centro*?»).
- `sugerencias`: preguntas que se muestran como botones en el asistente.

## `facts.json`

```json
{"datos": [
  {"id": "horario", "texto": "Abrimos de 8:00 a 17:00.", "voz": "Abrimos de ocho de la mañana a cinco de la tarde."},
  {"id": "piano", "texto": "Tenemos un piano de cola.", "claves": ["piano", "teclado"]}
]}
```

**Obligatorios** (entre `core` y el paquete): `sobre_lugar`, `horario`, `contacto`, `ayuda`, `quien_eres`, `saludo`, `despedida`, `fuera_de_alcance`, `no_escuche`, `fuera_del_mapa`, `estado`, `edad`, `creador`, `inteligente`, `idioma`. `core` trae todos salvo los cuatro primeros.

`claves` hace que las reglas respondan ese dato cuando la pregunta contiene la clave. Las claves se comparan sin tildes. Una clave de una palabra coincide por inicio de palabra (`fotografi` atrapa *fotografía* y *fotografías*). Una de varias palabras coincide como frase.

## `topics.json`

```json
{"temas": [
  {"id": "sala1", "grupo": "area", "etiqueta": "SALA 1", "titulo": "Sala Uno", "resumen": "…",
   "secciones": [{"titulo": "Qué puedes hacer", "items": ["…"]}],
   "voz": {"texto": "En la Sala Uno…", "inclinacion": 20},
   "animacion": "orbitas", "acento": "cian", "icono": "mapa", "meta": "A · B · C", "claves": ["sala uno"]}
]}
```

- `grupo`: `area` (tarjeta grande) o `extra` (fila compacta).
- `animacion`: `brazo`, `red_neuronal`, `circuito`, `orbitas` o `cadena`.
- `icono`: `robot`, `cerebro`, `chip`, `escuela`, `manos`, `mapa` o `chat`.

## `map.json`

Coordenadas normalizadas: `[0, 0]` es arriba a la izquierda y `[1, 1]` abajo a la derecha. La puerta va en la pared de abajo.

```json
{
  "aspecto": 1.6,
  "contorno": [[0, 0], [1, 0], [1, 1], [0, 1]],
  "puerta": [0.44, 0.56],
  "robot": [0.5, 0.93],
  "base_carga": [0.5, 0.12],
  "zona_robot": "entrada",
  "zonas": [
    {"id": "sala1", "nombre": "Sala Uno", "rect": [0.02, 0.03, 0.42, 0.48], "acento": "cian", "claves": ["sala uno"]},
    {"id": "pasillo", "nombre": "Pasillo", "rect": [0.44, 0.03, 0.56, 0.88], "acento": "neutro", "destino": false},
    {"id": "entrada", "nombre": "Entrada", "rect": [0.38, 0.88, 0.62, 0.99]}
  ],
  "destinos": [
    {"zona": "sala1", "titulo": "Sala Uno", "subtitulo": "Al fondo, a la izquierda",
     "ruta": [[0.5, 0.93], [0.5, 0.30], [0.30, 0.25]],
     "pasos": ["Camina hasta el fondo.", "Entra por la izquierda."],
     "voz": "Para llegar a la Sala Uno, camina hasta el fondo y entra por la izquierda."}
  ]
}
```

- Las zonas con `"destino": false` (pasillos) se dibujan punteadas y no se pueden elegir.
- `zona_robot` debe tener un destino: es la respuesta a «¿dónde estoy?» y a «¿dónde está la salida?».
- Las rutas deberían empezar en la posición del robot.

## `faq.json` y `intents.json`

```json
{"umbral": {"minimo": 0.92, "fuerte": 1.05, "peso_lexico": 0.3},
 "preguntas": [
   {"id": "p1", "pregunta": "¿Puedo pagar con tarjeta?", "variantes": ["aceptan tarjeta"], "respuesta": "Sí."},
   {"id": "p2", "pregunta": "¿Dónde queda la Sala Uno?", "accion": {"tipo": "ruta", "destino": "sala1"}}
 ]}
```

```json
{"calibracion": {"tau": 0.27, "delta": 0.06},
 "intenciones": [
   {"id": "ubicacion:sala1", "titulo": "cómo llegar a la Sala Uno", "accion": {"tipo": "ruta", "destino": "sala1"},
    "ejemplos": ["dónde queda la sala uno", "cómo llego a la sala uno", "…al menos 3, mejor 8"]}
 ]}
```

Tipos de acción:

| `tipo` | `destino` | Responde |
|---|---|---|
| `dato` | id de `facts.json` | ese dato |
| `ruta` | id de zona con destino | la ruta en el croquis |
| `tema` | id de `topics.json` | el tema del Explorador |
| `dinamico` | `hora`, `fecha`, `clima` o `abierto` | la app, en el momento |
| `texto` | — | `respuesta` / `respuesta_voz` del propio elemento |
| `fuera` | — | nada (solo intenciones: «fuera de dominio») |

**Convención de ids de intención:** se usan los mismos que producen las reglas, para que el enrutador sepa cuándo coinciden: `ubicacion:<zona>`, `tema:<id>`, `dato:<id>` para datos con claves, y el id del dato para los generales (`horario`, `contacto`, `sobre_lugar`).

Los ejemplos se escriben como los transcribe Vosk: en minúsculas, sin signos y en frases cortas. Un mismo ejemplo no puede estar en dos intenciones.

## `speech_fixes.json`

```json
{"correcciones": [{"patron": "\\b(teremin|terremin)\\b", "reemplazo": "theremin"}]}
```

Se aplican a la pregunta transcrita antes de buscar la respuesta. Conviene agregar solo errores vistos en el log: `adb logcat -s CiceroneVoice`.

## Probar un paquete

1. `./gradlew testDebugUnitTest`: `MuseumPackTest` muestra cómo validar un paquete real. Copia la prueba y cambia el id.
2. Escribe frases de prueba en `tools/eval/<id>/intenciones.csv` (`texto,esperada,origen`) y `tools/eval/<id>/faq.csv` (`texto,esperada`, donde `esperada` es el texto de la pregunta o `fuera`).
3. Ejecuta `python tools/calibrate.py --pack <id> --escribir` y `python tools/faq_eval.py --pack <id>`.
4. En el robot, cambia de paquete con `adb shell am start -n io.github.marks_jhojan.cicerone/.MainActivity --es pack <id>` y revisa Diagnósticos.
