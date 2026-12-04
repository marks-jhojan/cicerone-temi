"""
Piezas compartidas por export_model.py, calibrate.py y faq_eval.py.

IMPORTANTE: normalize(), decide() y la combinación core + paquete deben comportarse igual que sus
equivalentes en Kotlin (semantic/TextNormalizer.kt, semantic/SemanticBrain.decide y pack/PackParser.kt).
Si se cambia uno, se cambia el otro.
"""
from __future__ import annotations

import csv
import json
import re
import unicodedata
from dataclasses import dataclass
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app" / "src" / "main" / "assets" / "semantic"
PACKS = ROOT / "app" / "src" / "main" / "assets" / "packs"
EVAL = ROOT / "tools" / "eval"
EXPORT_DIR = ROOT / "tools" / ".model_export"
DEFAULT_PACK = "museo-demo"

MODEL_ID = "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2"
QUANT_FILE = "onnx/model_qint8_arm64.onnx"
MAX_TOKENS = 128

FUERA = "fuera_de_dominio"

_WAKE = re.compile(r"\bhola\s+robot\b")
_NOT_WORD = re.compile(r"[^\w\s]|_")
_SPACES = re.compile(r"\s+")


def normalize(text: str) -> str:
    """NFC, minúsculas, signos → espacio, sin «hola robot», espacios simples. Conserva tildes y ñ."""
    s = unicodedata.normalize("NFC", text).lower()
    s = _NOT_WORD.sub(" ", s)
    s = _WAKE.sub(" ", s)
    return _SPACES.sub(" ", s).strip()


# Clasificador (regresión logística multiclase) entrenado sobre los vectores de los ejemplos.
# Descenso de gradiente por lotes completos, pesos iniciales en cero, float32: determinista y
# replicado tal cual en Kotlin (semantic/SoftmaxClassifier.kt). En validación cruzada 5-fold sobre los
# ejemplos del JSON acierta 64 % frente a 52 % del «ejemplo más parecido» (10 nov 2026).
GD_LAMBDA = 1e-3
GD_ETA = 4.0
GD_ITERS = 300


def train_classifier(X: np.ndarray, y: np.ndarray, k: int):
    X = X.astype(np.float32)
    n, d = X.shape
    W = np.zeros((k, d), np.float32)
    b = np.zeros(k, np.float32)
    Y = np.eye(k, dtype=np.float32)[y]
    for _ in range(GD_ITERS):
        Z = X @ W.T + b
        Z -= Z.max(1, keepdims=True)
        P = np.exp(Z)
        P /= P.sum(1, keepdims=True)
        G = (P - Y) / n
        W -= np.float32(GD_ETA) * (G.T @ X + np.float32(GD_LAMBDA) * W)
        b -= np.float32(GD_ETA) * G.sum(0)
    return W, b


def class_probs(Q: np.ndarray, W: np.ndarray, b: np.ndarray) -> np.ndarray:
    Z = Q @ W.T + b
    Z -= Z.max(-1, keepdims=True)
    P = np.exp(Z)
    return P / P.sum(-1, keepdims=True)


@dataclass
class KnowledgeBase:
    raw: dict
    examples: list[str]      # normalizados
    labels: list[str]        # id de intención de cada ejemplo
    tau: float
    delta: float

    @property
    def intent_ids(self) -> list[str]:
        """Orden de las clases = orden de las intenciones en el JSON (igual que en Kotlin)."""
        return [i["id"] for i in self.raw["intenciones"] if i["id"] in set(self.labels)]

    @property
    def y(self) -> np.ndarray:
        ids = self.intent_ids
        return np.array([ids.index(l) for l in self.labels])

    @staticmethod
    def load(pack: str = DEFAULT_PACK) -> "KnowledgeBase":
        raw = load_pack_json(pack, "intents.json", "intenciones", "calibracion")
        ex, lab = [], []
        for intent in raw["intenciones"]:
            for e in intent["ejemplos"]:
                n = normalize(e)
                if n:
                    ex.append(n)
                    lab.append(intent["id"])
        cal = raw.get("calibracion", {})
        return KnowledgeBase(raw, ex, lab, float(cal.get("tau", 0.55)), float(cal.get("delta", 0.03)))


def load_test(pack: str = DEFAULT_PACK) -> list[tuple[str, str]]:
    """Frases de prueba de las intenciones: tools/eval/<paquete>/intenciones.csv (texto, esperada, origen)."""
    with (EVAL / pack / "intenciones.csv").open(encoding="utf-8", newline="") as f:
        return [(normalize(r["texto"]), r["esperada"].strip()) for r in csv.DictReader(f) if r["texto"].strip()]


def decide(scores: np.ndarray, intent_ids: list[str], tau: float, delta: float):
    """
    Regla de decisión (igual que SemanticBrain.decide en Kotlin) sobre las probabilidades por intención.
    Devuelve (veredicto, mejor, s1, segunda, s2). veredicto: "acepta" | "ambigua" | "baja".
    """
    order = np.argsort(-scores, kind="stable")
    top, s1 = intent_ids[order[0]], float(scores[order[0]])
    second, s2 = (intent_ids[order[1]], float(scores[order[1]])) if len(order) > 1 else (None, -1.0)
    if s1 < tau:
        return "baja", top, s1, second, s2
    if s1 - s2 < delta:
        return "ambigua", top, s1, second, s2
    return "acepta", top, s1, second, s2


def predicted(verdict: str, top: str) -> str:
    """Lo que el asistente semántico hace por sí solo: una intención del paquete o «fuera»."""
    return top if verdict == "acepta" and top != FUERA else "fuera"


# ---------------------------------------------------------------------------------------------
# Paquetes de contenido (igual que pack/PackParser.kt): plantillas + combinación core + paquete
# ---------------------------------------------------------------------------------------------

def pack_vars(pack: str) -> dict[str, str]:
    meta = json.loads((PACKS / pack / "pack.json").read_text(encoding="utf-8"))
    return {"lugar": meta["nombre"], "lugar_corto": meta.get("nombre_corto", meta["nombre"]),
            "robot": meta["persona"]["nombre"], "ciudad": meta["lugar"]["ciudad"],
            "creador": meta["persona"]["creador"]}


def _fill(text: str, vars_: dict[str, str]) -> str:
    for k, v in vars_.items():
        text = text.replace("{" + k + "}", json.dumps(v, ensure_ascii=False)[1:-1])
    return text


def load_pack_json(pack: str, name: str, key: str, keep_from: str) -> dict:
    """Archivo [name] de core + paquete, con plantillas llenas; un elemento del paquete con el mismo id reemplaza al de core."""
    vars_ = pack_vars(pack)
    parts = []
    for d in (PACKS / "core", PACKS / pack):
        f = d / name
        parts.append(json.loads(_fill(f.read_text(encoding="utf-8"), vars_)) if f.exists() else None)
    core, own = parts
    if core is None and own is None:
        raise FileNotFoundError(f"ni core ni {pack} tienen {name}")
    out = dict(own or core)
    if keep_from not in out and core and keep_from in core:
        out[keep_from] = core[keep_from]
    own_items = (own or {}).get(key, [])
    by_id = {i.get("id"): i for i in own_items}
    core_items = (core or {}).get(key, [])
    merged = [by_id.get(i.get("id"), i) for i in core_items]
    used = {i.get("id") for i in core_items}
    merged += [i for i in own_items if i.get("id") not in used]
    out[key] = merged
    return out


# Codificador ONNX igual que semantic/SentenceEncoder.kt: input_ids sin relleno, promedio de los
# vectores por token y normalización L2. Usa el mismo model.onnx y tokenizer.json que la app.
_ENC = None


def encode(texts: list[str]) -> np.ndarray:
    global _ENC
    if _ENC is None:
        import onnxruntime as ort
        from tokenizers import Tokenizer
        tok = Tokenizer.from_file(str(ASSETS / "tokenizer.json"))
        tok.no_padding()
        tok.enable_truncation(MAX_TOKENS)
        _ENC = (tok, ort.InferenceSession(str(ASSETS / "model.onnx")))
    tok, sess = _ENC
    out = []
    for t in texts:
        a = np.array([tok.encode(t).ids], dtype=np.int64)
        h = sess.run(None, {"input_ids": a, "attention_mask": np.ones_like(a), "token_type_ids": np.zeros_like(a)})[0][0]
        v = h.mean(0)
        out.append(v / max(np.linalg.norm(v), 1e-12))
    return np.array(out, dtype=np.float32)
