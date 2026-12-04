"""Evalúa los umbrales de la búsqueda de preguntas frecuentes (vecino más cercano por coseno).

Uso (desde la raíz del proyecto):  python3 tools/faq_eval.py [--pack museo-demo]
Usa el mismo modelo ONNX y tokenizador que la app (assets/semantic), la misma normalización
(semantic_common.normalize), el mismo pooling (promedio + L2) que SentenceEncoder.kt y la misma
combinación de preguntas core + paquete que PackParser.kt. Prueba: tools/eval/<paquete>/faq.csv.
"""
from __future__ import annotations

import csv
import json
import math
import sys
import unicodedata
from pathlib import Path

import argparse

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from semantic_common import DEFAULT_PACK, EVAL, encode, load_pack_json, normalize  # noqa: E402


def faq_entries(faq: dict) -> tuple[list[str], list[str]]:
    """Textos indexados (pregunta + variantes, normalizados y sin repetir) y el id de su pregunta."""
    texts, ids = [], []
    for p in faq["preguntas"]:
        seen = set()
        for t in [p["pregunta"], *p.get("variantes", [])]:
            n = normalize(t)
            if n and n not in seen:
                seen.add(n)
                texts.append(n)
                ids.append(p["id"])
    return texts, ids


# Puntuación híbrida (igual que FaqIndex.kt): coseno con la pregunta o una variante + LEX_WEIGHT × cobertura
# léxica (fracción del IDF de las palabras de la consulta que aparece en la pregunta, variantes o respuesta).
# La parte léxica ayuda con nombres propios que el modelo no conoce (marcas, nombres de salas o exhibiciones).
LEX_WEIGHT = 0.3
STOP = set("""a al algo alguna alguno algunos ante como con cual cuales de del desde donde el ella en entre era
es esa ese eso esta este esto esta estan estas hay la las le les lo los me mi mis muy mas no nos o para pero por
porque puede puedes puedo que se si sin sobre son su sus te tiene tienen tienes tu un una uno unos y ya yo aqui
hacen hace hacer ser soy eres""".split())


def lex_tokens(text: str) -> list[str]:
    """Palabras de contenido: normalizadas, sin tildes, sin palabras vacías y de más de 2 letras."""
    s = unicodedata.normalize("NFD", normalize(text))
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return [w for w in s.split() if len(w) > 2 and w not in STOP]


class Lexicon:
    def __init__(self, faq: dict):
        self.ids = [p["id"] for p in faq["preguntas"]]
        self.docs = [set(lex_tokens(" ".join([p["pregunta"], *p.get("variantes", []), p.get("respuesta", "")])))
                     for p in faq["preguntas"]]
        df: dict[str, int] = {}
        for d in self.docs:
            for w in d:
                df[w] = df.get(w, 0) + 1
        n = len(self.docs)
        self.idf = {w: math.log((n + 1) / (c + 0.5)) for w, c in df.items()}
        self.idf_unknown = math.log((n + 1) / 0.5)

    def coverage(self, text: str) -> np.ndarray:
        q = lex_tokens(text)
        tot = sum(self.idf.get(w, self.idf_unknown) for w in q)
        if tot <= 0:
            return np.zeros(len(self.docs), np.float32)
        return np.array([sum(self.idf.get(w, self.idf_unknown) for w in q if w in d) / tot for d in self.docs],
                        np.float32)


def hybrid(cos_entries: np.ndarray, entry_ids: list[str], lexicon: Lexicon, text: str) -> np.ndarray:
    """Puntuación por pregunta: mejor coseno de sus textos + LEX_WEIGHT × cobertura léxica."""
    pos = {i: k for k, i in enumerate(lexicon.ids)}
    best_cos = np.full(len(lexicon.ids), -1.0, np.float32)
    for c, i in zip(cos_entries, entry_ids):
        k = pos[i]
        if c > best_cos[k]:
            best_cos[k] = c
    return best_cos + LEX_WEIGHT * lexicon.coverage(text)


def best(scores: np.ndarray, ids: list[str]):
    """Mejor pregunta y la mejor de OTRA pregunta distinta (igual que FaqIndex.match en Kotlin)."""
    order = np.argsort(-scores, kind="stable")
    top = ids[order[0]]
    s1 = float(scores[order[0]])
    s2 = next((float(scores[i]) for i in order if ids[i] != top), -1.0)
    return top, s1, s2


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", default=DEFAULT_PACK, help="carpeta del paquete en assets/packs")
    args = ap.parse_args()
    faq = load_pack_json(args.pack, "faq.json", "preguntas", "umbral")
    th = faq.get("umbral", {})
    print(f"Umbrales actuales: mínimo {th.get('minimo')} · fuerte {th.get('fuerte')} · peso léxico {th.get('peso_lexico')}")
    by_q = {normalize(p["pregunta"]): p["id"] for p in faq["preguntas"]}
    texts, ids = faq_entries(faq)
    E = encode(texts)
    rows = list(csv.DictReader((EVAL / args.pack / "faq.csv").open(encoding="utf-8")))
    test = []
    for r in rows:
        exp = r["esperada"].strip()
        if exp != "fuera":
            exp = by_q.get(normalize(exp))
            assert exp, f"pregunta esperada no existe: {r['esperada']}"
        test.append((normalize(r["texto"]), exp))
    Q = encode([t for t, _ in test])
    lexicon = Lexicon(faq)
    res = [best(hybrid(E @ q, ids, lexicon, t), lexicon.ids) + (exp,) for q, (t, exp) in zip(Q, test)]

    pos = [r for r in res if r[3] != "fuera"]
    neg = [r for r in res if r[3] == "fuera"]
    print(f"{len(texts)} textos indexados · prueba: {len(pos)} positivas, {len(neg)} negativas")
    print("  min   margen | acierto  cobertura  falsas(neg)  errores(pos aceptadas mal)")
    grid = []
    for tmin in np.arange(0.70, 1.10, 0.02):
        for mg in (0.0, 0.02, 0.04, 0.06):
            acc = [r for r in pos if r[1] >= tmin and r[1] - r[2] >= mg]
            ok = sum(1 for r in acc if r[0] == r[3])
            far = sum(1 for r in neg if r[1] >= tmin and r[1] - r[2] >= mg)
            grid.append((tmin, mg, ok / max(len(acc), 1), ok / len(pos), far / max(len(neg), 1), len(acc) - ok))
    for g in grid:
        if g[1] in (0.0, 0.04):
            print(f"  {g[0]:.2f}  {g[1]:.2f}  | {g[2]:6.1%}  {g[3]:8.1%}  {g[4]:9.1%}  {g[5]:4d}")
    print("\nNegativas más parecidas:")
    for r, (t, _) in sorted(zip(res, test), key=lambda x: -x[0][1]):
        if r[3] == "fuera":
            print(f"  {r[1]:.3f} «{t}» → {r[0]}")
            if r[1] < 0.75:
                break
    print("\nPositivas falladas o con baja similitud:")
    for r, (t, _) in zip(res, test):
        if r[3] != "fuera" and (r[0] != r[3] or r[1] < 0.85):
            print(f"  {r[1]:.3f}/{r[2]:.3f} «{t}» → {r[0]} (esperada {r[3]})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
