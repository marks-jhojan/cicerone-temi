# Architecture

Cicerone is a single-activity Android app (Kotlin, View-based UI) for the Temi V3 service robot. Everything runs on the robot's ARM64 tablet. The only network calls are the weather (Open-Meteo) and an optional OpenAI-compatible server.

## Answer pipeline

```mermaid
sequenceDiagram
    participant V as Visitor
    participant S as SpeechInput (Vosk)
    participant F as SpeechFixes
    participant R as LocalBrain (rules)
    participant E as SemanticBrain (ONNX)
    participant A as AnswerRouter
    participant T as TTS + head tilt
    V->>S: "¿dónde queda el planetario?"
    S->>F: transcript
    F->>R: corrected text
    F->>E: corrected text
    R-->>A: rule answer (or none)
    E-->>A: intent probabilities + nearest FAQ
    A->>T: chosen answer (screen text, spoken text, action)
    T-->>V: speech + floor-plan route
```

1. **SpeechInput.** The wake word runs on Vosk `small-es-0.42`, offline. Dictation uses Android's recogniser when one is installed and falls back to Vosk (configurable: AUTO, VOSK or ANDROID). `VoskModelStore` copies the model to internal storage once and validates it with a stamp. Loading is synchronous to avoid a race that corrupted the copy when two screens requested the model at the same time.
2. **SpeechFixes.** Pack-defined regular expressions fix words the small Vosk model doesn't know (brand names, exhibit names).
3. **LocalBrain.** Generic keyword rules for time, date, weather, opening hours (in the venue's time zone), contact, wayfinding and small talk. Venue-specific matching is driven by the `claves` (keywords) on zones, facts and topics.
4. **SemanticBrain.** Several parts, all in Kotlin:
   - `UnigramTokenizer`: a SentencePiece Unigram tokenizer (Viterbi over the vocabulary, Metaspace pre-tokeniser). Unit tests check it token for token against the Python `tokenizers` library on 261 golden cases.
   - `SentenceEncoder`: ONNX Runtime session over MiniLM-L12 INT8, with mean pooling and L2 normalisation.
   - `SoftmaxClassifier`: multinomial logistic regression trained on the pack's intent examples **on the device** at start-up (full-batch gradient descent, deterministic). It reproduces `tools/semantic_common.train_classifier` exactly, so thresholds calibrated in Python carry over.
   - `FaqBase`: nearest neighbour over FAQ questions and variants. The score is cosine plus 0.3 × lexical coverage (IDF-weighted share of the query's content words). The lexical part rescues proper nouns the model has never seen.
   - Vectors for examples and FAQs are cached on disk, keyed by a SHA-256 of pack, model and normaliser version.
5. **AnswerRouter.** A pure function, unit-tested, that decides between rules, the classifier and the FAQ:
   - The classifier wins when it is confident (`ACCEPT`), except when the rules recognised a more specific keyed fact or a strong FAQ match is more specific than a generic fact.
   - On `AMBIGUOUS`, the rules break the tie. If they can't, the robot asks "¿Quieres saber A o B?".
   - On `LOW`, a confident FAQ match answers, unless the rules recognised a route, a keyed fact or the time.
   - If nothing applies, the question goes to the optional server, or the robot gives the pack's "out of scope" line.

## Content packs

```mermaid
flowchart TB
    A[assets/packs/core] --> P[PackParser]
    B[assets/packs/&lt;id&gt;] --> P
    P -->|Ok| C[Content.pack]
    P -->|Invalid: file + field + id| D[Diagnostics screen]
    C --> LB[LocalBrain] & SB[SemanticBrain] & UI[Explorer / Directions / Chat] & LLM[LLM prompt]
```

`PackParser` is pure JVM code using Gson. Order of operations:

1. Read `pack.json`.
2. Fill the `{robot}` / `{lugar}` templates in every other file.
3. Merge `core` with the pack (same `id` replaces).
4. Validate every cross-reference: FAQ and intent actions → facts, destinations, topics; destinations → zones; hours and time zone.

It never throws on bad content. It returns `PackResult.Invalid` with the full list of errors, so a typo in a JSON file shows up on the diagnostics screen instead of crashing the robot.

## Robot integration

- **RobotController** wraps the Temi SDK: head tilt, kiosk mode, the launcher's own "Hey temi" wake word (turned off only while the app is in front) and robot-ready status. Voice output defaults to Android's `TextToSpeech` played through `MediaPlayer`, because on the test robot the SDK's `TtsRequest` produced no audio.
- **IdleTimer** returns to the standby screen after inactivity, but pauses while the robot is speaking or waiting for the server. A pending-root mechanism (`onPostResume`) avoids fragment transactions while the activity is in the background.

## Tests

73 JVM unit tests (`./gradlew testDebugUnitTest`) cover:

- Pack parsing and validation
- The real demo pack, end to end
- Rules, including time-zone handling
- The router
- The FAQ index
- The classifier
- Text normalisation
- Tokenizer parity with Python

The debug APK is not produced unless they pass.
