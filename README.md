# Cicerone

**An offline conversational host for Temi service robots.** Cicerone greets visitors, answers their questions by voice or touch, and shows them how to get around: all on the robot, without internet or a cloud LLM.

The engine knows nothing about any particular place. Everything it says comes from a **content pack**, a folder of JSON files describing a venue: its rooms, opening hours, frequently asked questions and floor plan. Swapping the pack turns the same app into a host for a museum, a lab or a reception desk.

[Leer en español](README.es.md)

![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-targetSdk%2028-3DDC84?logo=android&logoColor=white)
![ONNX Runtime](https://img.shields.io/badge/ONNX%20Runtime-1.20-005CED)
![License](https://img.shields.io/badge/license-Apache%202.0-blue)

## What it does

- **Voice in, voice out, offline.** Wake word ("hola robot") and dictation with [Vosk](https://alphacephei.com/vosk/); answers spoken with Android TTS, with separate on-screen and spoken text, so e-mails, times and brand names are pronounced correctly.
- **Semantic understanding on the device.** Questions are embedded with a multilingual Sentence-Transformers model (MiniLM-L12, exported to **ONNX INT8**) and classified by a logistic-regression head trained **on the robot** at start-up. A Kotlin SentencePiece/Unigram tokenizer matches the Python reference token for token.
- **Three answer layers.** Keyword rules → semantic intent classifier → nearest-neighbour FAQ search (cosine + lexical coverage). A small router picks the most specific answer, asks "did you mean A or B?" when two intents tie, and falls back to an optional OpenAI-compatible server.
- **Wayfinding.** An animated floor plan draws the route to each destination while the robot explains it step by step.
- **Content packs.** Validated JSON with clear error messages (file, field, id), shared defaults in a `core` pack, templates like `{robot}` and `{lugar}`, and tools to calibrate the thresholds for each pack.
- **Built for a real robot.** Head tilt per line, idle/standby screen, kiosk mode, PIN-protected technician settings and a diagnostics screen.

The engine was validated on a physical **Temi V3**; this version adds the content-pack architecture and is covered by 73 JVM unit tests.

## Architecture

```mermaid
flowchart LR
    MIC[Microphone] --> VOSK[Vosk STT<br/>offline]
    TOUCH[Touch / text] --> FIX
    VOSK --> FIX[Speech fixes<br/>from pack]
    FIX --> RULES[Rule engine<br/>LocalBrain]
    FIX --> SEM[Sentence encoder<br/>ONNX INT8]
    SEM --> CLS[Intent classifier<br/>trained on device]
    SEM --> FAQ[FAQ search<br/>cosine + lexical]
    RULES --> ROUTER{Answer<br/>router}
    CLS --> ROUTER
    FAQ --> ROUTER
    ROUTER -.optional.-> LLM[OpenAI-compatible<br/>server]
    ROUTER --> TTS[Android TTS<br/>+ head tilt]
    ROUTER --> UI[Explorer · Floor plan · Chat]
    PACK[(Content pack<br/>JSON)] --> RULES & CLS & FAQ & UI & FIX
```

More detail in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Content packs

A pack lives in `app/src/main/assets/packs/<id>/`:

| File | What it holds |
|---|---|
| `pack.json` | Venue name, robot persona, city and coordinates (for weather), time zone, opening hours, accent colour |
| `facts.json` | Answers with on-screen and spoken text, plus the keywords visitors use to ask for them |
| `topics.json` | Explorer cards: areas and extra sections, with their spoken introductions |
| `map.json` | Normalised floor plan: zones, door, robot position, routes and step-by-step directions |
| `faq.json` | Frequently asked questions and phrasing variants |
| `intents.json` | Intents for the semantic classifier, with examples and calibrated thresholds |
| `speech_fixes.json` | Corrections for words the speech recogniser mishears |

The repository ships with **`museo-demo`**, a fictional science museum. None of its data describes a real place. The full schema is in [docs/PACKS.md](docs/PACKS.md).

## Build

Requirements: Android Studio (AGP 8.7), JDK 17–21, internet on the first build.

```bash
git clone https://github.com/marks-jhojan/cicerone-temi.git
cd cicerone-temi
./gradlew testDebugUnitTest assembleDebug
```

The first build downloads the Vosk Spanish model (~39 MB) and the semantic model from this repository's `model-v1` release (~130 MB). That release is not published yet; meanwhile, generate the model with `tools/export_model.py`. Without them the app still builds and answers with rules only.

Install on a Temi (or an Android tablet/emulator for the UI):

```bash
adb connect <robot-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant io.github.marks_jhojan.cicerone android.permission.RECORD_AUDIO
```

## Calibrating a pack

```bash
pip install onnxruntime tokenizers numpy
python tools/calibrate.py --pack museo-demo --escribir   # intent thresholds τ and δ
python tools/faq_eval.py --pack museo-demo               # FAQ thresholds
```

The tools use the same ONNX model, tokenizer, normalisation and pack merging as the app. On the demo pack's synthetic test set the classifier reaches 95 % precision at 83 % coverage with no false accepts on out-of-domain questions. Real recordings from the robot should be added before trusting those numbers.

## Project layout

```
app/src/main/java/io/github/marks_jhojan/cicerone/
  pack/        Content-pack model, parser and loader (pure JVM)
  assistant/   Rule engine, answer router, speech fixes
  semantic/    Tokenizer, ONNX encoder, classifier, FAQ index
  voice/       Vosk model store and speech input
  core/        Android TTS, idle timer, sound effects
  robot/       Temi SDK wrapper
  ui/          Fragments and custom views (floor plan, robot face, animations)
tools/         Calibration and model export scripts, pack test sets
```

## Credits

- [Vosk](https://alphacephei.com/vosk/) speech recognition and `vosk-model-small-es-0.42` (Apache 2.0)
- [paraphrase-multilingual-MiniLM-L12-v2](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2) by Sentence-Transformers (Apache 2.0)
- [ONNX Runtime](https://onnxruntime.ai/) (MIT)
- [Temi SDK](https://github.com/robotemi/sdk)
- Fonts: Chakra Petch, IBM Plex Sans and JetBrains Mono (SIL Open Font License, see `docs/licenses/`)

## Author

**Jhojan Jiménez**, Robotics and AI Engineering student.

Independent version derived from a university team project. It does not represent the institution or the rest of the team.

## License

[Apache License 2.0](LICENSE)
