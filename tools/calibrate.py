"""
Calibra el umbral tau y el margen delta del asistente semántico.

Uso (con model.onnx y tokenizer.json en app/src/main/assets/semantic):
    python tools/calibrate.py                          # paquete museo-demo
    python tools/calibrate.py --pack mi-paquete        # otro paquete de assets/packs
    python tools/calibrate.py --escribir               # además guarda tau y delta en intents.json del paquete

Usa el mismo modelo, tokenizador, normalización y combinación core + paquete que la app.
Criterio: la mayor cobertura con falsa aceptación (FAR) <= 5 % y exactitud de lo aceptado >= 95 %.
El conjunto tools/eval/<paquete>/intenciones.csv empieza con frases sintéticas; la calibración que vale
es la que se hace con transcripciones de Vosk grabadas en el lugar (columna origen = vosk).
"""
from __future__ import annotations

import argparse
import json
import sys


import numpy as np

from semantic_common import (DEFAULT_PACK, PACKS, KnowledgeBase, class_probs, decide, encode, load_test,
                             predicted, train_classifier)

MAX_FAR = 0.05
MIN_ACC = 0.95


def metrics(probs_test, kb, test, tau, delta):
    acc_ok = acc_n = cov = n_in = far = n_out = 0
    for probs, (_, exp) in zip(probs_test, test):
        verdict, top, *_ = decide(probs, kb.intent_ids, tau, delta)
        pred = predicted(verdict, top)
        if exp == "fuera":
            n_out += 1
            far += pred != "fuera"
        else:
            n_in += 1
            cov += pred != "fuera"
        if pred != "fuera":
            acc_n += 1
            acc_ok += pred == exp
    return (acc_ok / acc_n if acc_n else 0.0, cov / n_in if n_in else 0.0, far / n_out if n_out else 0.0)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", default=DEFAULT_PACK, help="carpeta del paquete en assets/packs")
    ap.add_argument("--escribir", action="store_true", help="guardar tau y delta en intents.json del paquete")
    args = ap.parse_args()

    kb = KnowledgeBase.load(args.pack)
    test = load_test(args.pack)
    unknown = sorted({e for _, e in test if e != "fuera" and e not in kb.intent_ids})
    if unknown:
        print(f"La prueba espera intenciones que no existen: {unknown}")
        return 1
    name = "paraphrase-multilingual-MiniLM-L12-v2 INT8 (assets/semantic)"
    enc = encode
    E, Q = enc(kb.examples), enc([t for t, _ in test])
    k = len(kb.intent_ids)
    S = class_probs(Q, *train_classifier(E, kb.y, k))   # probabilidad por intención
    print(f"Modelo: {name}\nBase: {len(kb.examples)} ejemplos, {len(set(kb.labels))} intenciones. "
          f"Prueba: {len(test)} frases ({sum(e != 'fuera' for _, e in test)} en dominio).")

    # Validación cruzada 5-fold estratificada sobre los ejemplos del JSON (no usa la prueba)
    y = kb.y
    rng = np.random.default_rng(0)
    folds = np.zeros(len(y), int)
    for c in range(k):
        idx = np.where(y == c)[0]
        rng.shuffle(idx)
        folds[idx] = np.arange(len(idx)) % 5
    cv = np.mean([np.mean(class_probs(E[folds == f], *train_classifier(E[folds != f], y[folds != f], k)).argmax(1)
                          == y[folds == f]) for f in range(5)])
    print(f"Validación cruzada 5-fold (ejemplos del JSON): top-1 = {cv:.1%}")

    rows = []
    for tau in np.arange(0.05, 0.901, 0.01):
        for delta in np.arange(0.0, 0.401, 0.01):
            acc, cov, far = metrics(S, kb, test, tau, delta)
            rows.append((round(float(tau), 2), round(float(delta), 2), acc, cov, far))
    ok = [r for r in rows if r[4] <= MAX_FAR and r[2] >= MIN_ACC]
    if ok:
        # mayor cobertura; a igualdad, el umbral más exigente (más margen ante voz real)
        best = max(ok, key=lambda r: (r[3], r[0], r[1]))
        crit = f"FAR <= {MAX_FAR:.0%} y exactitud >= {MIN_ACC:.0%}"
    else:
        best = max(rows, key=lambda r: r[2] * r[3] * (1 - r[4]))
        crit = "ningún par cumple el criterio; se maximiza exactitud × cobertura × (1 − FAR)"
    tau, delta, acc, cov, far = best

    cur = metrics(S, kb, test, kb.tau, kb.delta)
    print(f"\nValores actuales del JSON  tau={kb.tau:.2f} delta={kb.delta:.2f}: "
          f"exactitud {cur[0]:.1%} · cobertura {cur[1]:.1%} · FAR {cur[2]:.1%}")
    print(f"Recomendado ({crit})")
    print(f"                           tau={tau:.2f} delta={delta:.2f}: "
          f"exactitud {acc:.1%} · cobertura {cov:.1%} · FAR {far:.1%}")

    print("\nErrores con los valores recomendados:")
    errors = 0
    for sims, (text, exp) in zip(S, test):
        verdict, top, s1, second, s2 = decide(sims, kb.intent_ids, tau, delta)
        pred = predicted(verdict, top)
        if pred != exp:
            errors += 1
            print(f"  «{text}» esperada={exp} → {pred} ({verdict}; {top} {s1:.2f} / {second} {s2:.2f})")
    if not errors:
        print("  ninguno")

    if args.escribir:
        path = PACKS / args.pack / "intents.json"
        raw = json.loads(path.read_text(encoding="utf-8"))
        raw.setdefault("calibracion", {}).update({
            "tau": tau, "delta": delta,
            "estado": f"tools/calibrate.py con {len(test)} frases sintéticas: exactitud {acc:.1%}, cobertura {cov:.1%}, "
                      f"falsas aceptaciones {far:.1%} ({crit}). Recalibrar con frases reales de Vosk."})
        path.write_text(json.dumps(raw, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"\nGuardado en {args.pack}/intents.json: tau={tau:.2f}, delta={delta:.2f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
