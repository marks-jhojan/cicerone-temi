# Changelog

## 2.0.0 (2026-12)

Rewrite of the host app as a venue-agnostic engine.

- **Content packs:** everything venue-specific (facts, Explorer topics, floor plan, FAQs, intents,
  speech fixes) moved from Kotlin code into validated JSON packs, with a shared `core` pack and templates.
- **Demo pack:** `museo-demo`, a fictional science museum.
- **Rules engine:** generic rules driven by pack keywords. "Are you open now?" uses the venue's
  time zone and opening hours.
- **FAQ actions:** FAQs can answer with routes and topics, not only facts.
- **Calibration tools:** `tools/calibrate.py` and `tools/faq_eval.py` work per pack and use the same
  ONNX model as the app (no PyTorch needed).
- **Semantic model:** downloaded from the `model-v1` release at build time; the app still builds and
  answers with rules without it.
- **Identity:** new name, icon and colours.
- **Diagnostics:** a pack status section lists every validation error.
- **ADB:** `--es pack <id>` switches packs without touching the screen.
- **Tests:** 73 JVM unit tests.

## 1.x

First version, built and tested on a physical Temi V3: offline voice (Vosk), on-device semantic
search (ONNX), floor-plan wayfinding and the Explorer.
