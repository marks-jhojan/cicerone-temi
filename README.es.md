# Cicerone

**Anfitrión conversacional offline para robots de servicio Temi.** Cicerone recibe a los visitantes, responde sus preguntas por voz o por pantalla y les indica cómo llegar a cada lugar. Todo corre dentro del robot, sin internet ni un LLM en la nube.

El motor no conoce ningún lugar en particular. Todo lo que dice sale de un **paquete de contenido**: una carpeta de archivos JSON que describe el sitio, con sus salas, horario, preguntas frecuentes y croquis. Si cambias el paquete, la misma app sirve de anfitriona para un museo, un laboratorio o una recepción.

[Read in English](README.md)

## Qué hace

- **Voz de entrada y de salida, sin internet.** Palabra de activación («hola robot») y dictado con [Vosk](https://alphacephei.com/vosk/). Responde con el TTS de Android, con texto de pantalla y texto hablado separados para que pronuncie bien correos, horas y marcas.
- **Comprensión semántica en el dispositivo.** Las preguntas se convierten en vectores con un modelo multilingüe de Sentence-Transformers (MiniLM-L12, exportado a **ONNX INT8**) y se clasifican con una regresión logística que se **entrena en el robot** al arrancar. El tokenizador SentencePiece/Unigram está escrito en Kotlin y coincide token a token con la referencia en Python.
- **Tres capas de respuesta.** Reglas por palabras clave, clasificador semántico de intenciones y búsqueda de preguntas frecuentes por vecino más cercano (coseno más cobertura léxica). Un enrutador elige la respuesta más específica. Si dos intenciones empatan, pregunta «¿quieres saber A o B?». Si nada aplica, puede consultar un servidor compatible con OpenAI (opcional).
- **Cómo llegar.** Un croquis animado dibuja la ruta a cada destino mientras el robot la explica paso a paso.
- **Paquetes de contenido.** JSON validado con mensajes de error claros (archivo, campo e id), valores comunes en un paquete `core`, plantillas como `{robot}` y `{lugar}`, y herramientas para calibrar los umbrales de cada paquete.
- **Hecho para un robot real.** Inclinación de la cabeza en cada frase, pantalla de reposo, modo kiosco, ajustes técnicos con PIN y pantalla de diagnóstico.

El motor se validó en un **Temi V3** físico. Esta versión agrega la arquitectura de paquetes y tiene 73 pruebas unitarias en la JVM.

## Paquetes de contenido

Cada paquete vive en `app/src/main/assets/packs/<id>/`:

| Archivo | Qué contiene |
|---|---|
| `pack.json` | Nombre del lugar, persona del robot, ciudad y coordenadas (para el clima), zona horaria, horario y color de acento |
| `facts.json` | Respuestas con texto de pantalla y texto hablado, y las palabras con que los visitantes las piden |
| `topics.json` | Tarjetas del Explorador: áreas y secciones extra, con su presentación en voz |
| `map.json` | Croquis normalizado: zonas, puerta, posición del robot, rutas e indicaciones paso a paso |
| `faq.json` | Preguntas frecuentes y sus variantes |
| `intents.json` | Intenciones del clasificador semántico, con ejemplos y umbrales calibrados |
| `speech_fixes.json` | Correcciones de palabras que el reconocedor de voz entiende mal |

El repositorio trae **`museo-demo`**, un museo de ciencia ficticio. Ninguno de sus datos corresponde a un lugar real. El esquema completo está en [docs/PACKS.md](docs/PACKS.md).

## Compilar

Requisitos: Android Studio (AGP 8.7), JDK 17–21 e internet en la primera compilación.

```bash
git clone https://github.com/marks-jhojan/cicerone-temi.git
cd cicerone-temi
./gradlew testDebugUnitTest assembleDebug
```

La primera compilación descarga el modelo de voz en español de Vosk (~39 MB) y el modelo semántico desde el Release `model-v1` de este repositorio (~130 MB). Ese Release aún no está publicado; mientras tanto, genera el modelo con `tools/export_model.py`. Sin ellos la app compila igual y responde solo con reglas.

Instalación en un Temi (o en una tablet o emulador Android para ver la interfaz):

```bash
adb connect <ip-del-robot>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant io.github.marks_jhojan.cicerone android.permission.RECORD_AUDIO
```

## Calibrar un paquete

```bash
pip install onnxruntime tokenizers numpy
python tools/calibrate.py --pack museo-demo --escribir   # umbrales τ y δ de las intenciones
python tools/faq_eval.py --pack museo-demo               # umbrales de las preguntas frecuentes
```

Las herramientas usan el mismo modelo ONNX, tokenizador, normalización y combinación de paquetes que la app. Con las frases de prueba sintéticas del paquete de ejemplo, el clasificador logra 95 % de exactitud con 83 % de cobertura y ninguna falsa aceptación en preguntas fuera de tema. Antes de confiar en esas cifras hay que agregar grabaciones reales del robot.

## Créditos

- [Vosk](https://alphacephei.com/vosk/) y el modelo `vosk-model-small-es-0.42` (Apache 2.0)
- [paraphrase-multilingual-MiniLM-L12-v2](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2) de Sentence-Transformers (Apache 2.0)
- [ONNX Runtime](https://onnxruntime.ai/) (MIT)
- [Temi SDK](https://github.com/robotemi/sdk)
- Tipografías: Chakra Petch, IBM Plex Sans y JetBrains Mono (SIL Open Font License, ver `docs/licenses/`)

## Autor

**Jhojan Jiménez**, estudiante de Ingeniería en Robótica e Inteligencia Artificial.

Versión independiente derivada de un proyecto universitario hecho en equipo. No representa a la institución ni al resto del equipo.

## Licencia

[Apache License 2.0](LICENSE)
