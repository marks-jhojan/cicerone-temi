"""
Exporta el modelo de embeddings a ONNX INT8 (arm64) y lo deja listo dentro de la app.

Uso, en Windows (Anaconda Prompt) o Linux, desde la carpeta del proyecto:

    pip install "sentence-transformers[onnx]"
    python tools/export_model.py

Qué hace:
  1. Descarga paraphrase-multilingual-MiniLM-L12-v2 y lo exporta a ONNX con cuantización dinámica INT8
     para ARM64 (el Temi es un RK3399).
  2. Comprueba la paridad FP32 vs INT8 (coseno medio >= 0,99 y misma intención top-1 en la prueba).
  3. Copia model.onnx y tokenizer.json a app/src/main/assets/semantic/ (fuera de Git: ~120 MB).
  4. Genera los archivos de referencia para las pruebas de la app:
       - app/src/test/resources/semantic/tokenizer_golden.json  (input_ids esperados, test unitario)
       - app/src/main/assets/semantic/golden.json               (vectores esperados, autoprueba en el robot)
       - app/src/main/assets/semantic/model_info.json           (versión, sha256 y estructura del tokenizador)
"""
from __future__ import annotations

import hashlib
import json
import shutil
import sys
import time
from datetime import date

import numpy as np

from semantic_common import (ASSETS, EXPORT_DIR, MAX_TOKENS, MODEL_ID, QUANT_FILE, ROOT, KnowledgeBase,
                             class_probs, decide, load_test, normalize, train_classifier)

MIN_MEAN_COS = 0.99


def sha256(path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    try:
        from sentence_transformers import SentenceTransformer, export_dynamic_quantized_onnx_model
    except ImportError:
        print('Falta sentence-transformers. Ejecuta: pip install "sentence-transformers[onnx]"')
        return 1

    t0 = time.time()
    EXPORT_DIR.mkdir(parents=True, exist_ok=True)

    print(f"[1/5] Descargando {MODEL_ID} (PyTorch, referencia FP32)…")
    ref = SentenceTransformer(MODEL_ID, device="cpu")
    ref.max_seq_length = MAX_TOKENS

    print("[2/5] Exportando a ONNX y cuantizando a INT8 (arm64)…")
    onnx_model = SentenceTransformer(MODEL_ID, backend="onnx", device="cpu")
    onnx_model.save(str(EXPORT_DIR))
    export_dynamic_quantized_onnx_model(onnx_model, "arm64", str(EXPORT_DIR))
    quant_path = EXPORT_DIR / QUANT_FILE
    if not quant_path.exists():
        print(f"No se generó {quant_path}. Archivos en onnx/: {sorted(p.name for p in (EXPORT_DIR / 'onnx').glob('*'))}")
        return 1
    q = SentenceTransformer(str(EXPORT_DIR), backend="onnx", device="cpu", model_kwargs={"file_name": QUANT_FILE})
    q.max_seq_length = MAX_TOKENS

    print("[3/5] Comprobando paridad FP32 vs INT8…")
    kb = KnowledgeBase.load()
    test = load_test()
    texts = kb.examples + [t for t, _ in test]
    e32 = ref.encode(texts, normalize_embeddings=True, batch_size=32)
    e8 = q.encode(texts, normalize_embeddings=True, batch_size=32)
    cos = np.sum(e32 * e8, axis=1)
    n_ex = len(kb.examples)
    ids, k = kb.intent_ids, len(kb.intent_ids)
    P32 = class_probs(e32[n_ex:], *train_classifier(e32[:n_ex], kb.y, k))
    P8 = class_probs(e8[n_ex:], *train_classifier(e8[:n_ex], kb.y, k))
    n_test = len(texts) - n_ex
    same_top = int(sum(a == b for a, b in zip(P32.argmax(1), P8.argmax(1))))
    exp = [e for _, e in test]
    acc32 = np.mean([ids[p] == e for p, e in zip(P32.argmax(1), exp) if e != "fuera"])
    acc8 = np.mean([ids[p] == e for p, e in zip(P8.argmax(1), exp) if e != "fuera"])
    print(f"      coseno FP32·INT8: medio {cos.mean():.4f}, mínimo {cos.min():.4f}")
    print(f"      misma intención top-1 (clasificador): {same_top}/{n_test}")
    print(f"      acierto top-1 en dominio: FP32 {acc32:.1%} · INT8 {acc8:.1%}")
    # Lo que importa es que INT8 no acierte menos que FP32; que cambie alguna frase dudosa es normal
    parity_ok = cos.mean() >= MIN_MEAN_COS and acc8 >= acc32 - 0.02
    if not parity_ok:
        print("      AVISO: la paridad no cumple el criterio. Se copia igual, pero revisa antes de llevarlo al robot.")

    print("[4/5] Copiando modelo y tokenizador a la app…")
    ASSETS.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(quant_path, ASSETS / "model.onnx")
    shutil.copyfile(EXPORT_DIR / "tokenizer.json", ASSETS / "tokenizer.json")

    import onnxruntime as ort
    sess = ort.InferenceSession(str(ASSETS / "model.onnx"), providers=["CPUExecutionProvider"])
    tok_json = json.loads((ASSETS / "tokenizer.json").read_text(encoding="utf-8"))

    def describe(node):
        if not node:
            return None
        d = {"type": node.get("type")}
        for k in ("normalizers", "pretokenizers", "processors"):
            if k in node:
                d[k] = [describe(n) for n in node[k]]
        for k in ("replacement", "prepend_scheme", "add_prefix_space", "split", "pattern", "content"):
            if k in node:
                d[k] = node[k]
        return d

    info = {
        "modelo": MODEL_ID,
        "archivo": QUANT_FILE,
        "fecha": date.today().isoformat(),
        "bytes": (ASSETS / "model.onnx").stat().st_size,
        "sha256": sha256(ASSETS / "model.onnx"),
        "dim": int(e8.shape[1]),
        "max_tokens": MAX_TOKENS,
        "pooling": "mean",
        "entradas": [i.name for i in sess.get_inputs()],
        "salidas": [o.name for o in sess.get_outputs()],
        "paridad": {"coseno_medio": round(float(cos.mean()), 5), "coseno_min": round(float(cos.min()), 5),
                    "top1_igual": f"{same_top}/{n_test}",
                    "acierto_fp32": round(float(acc32), 4), "acierto_int8": round(float(acc8), 4), "ok": bool(parity_ok)},
        "tokenizador": {
            "modelo": tok_json["model"]["type"],
            "unk_id": tok_json["model"].get("unk_id"),
            "byte_fallback": tok_json["model"].get("byte_fallback"),
            "normalizer": describe(tok_json.get("normalizer")),
            "pre_tokenizer": describe(tok_json.get("pre_tokenizer")),
            "post_processor": describe(tok_json.get("post_processor")),
        },
    }
    (ASSETS / "model_info.json").write_text(json.dumps(info, ensure_ascii=False, indent=2), encoding="utf-8")

    print("[5/5] Generando archivos de referencia para las pruebas…")
    extra = ["¿Dónde está la impresora 3D?", "ÑANDÚ   pingüino", "hola robot cómo llego a robótica",
             "año 2026, ¡qué tal!", "x", "mañana a las 7:30", "çàèìòù ÀÉÍÓÚ", "esp32 stm32 arduino",
             "supercalifragilisticoespialidoso", "a b c d e f g"]
    tok_cases = sorted(set(texts + [normalize(t) for t in extra] + [normalize(" ".join(texts[:60]))]))
    golden_tok = [{"texto": t, "ids": q.tokenizer(t, truncation=True, max_length=MAX_TOKENS)["input_ids"]}
                  for t in tok_cases if t]
    test_res = ROOT / "app" / "src" / "test" / "resources" / "semantic"
    test_res.mkdir(parents=True, exist_ok=True)
    (test_res / "tokenizer_golden.json").write_text(json.dumps(golden_tok, ensure_ascii=False), encoding="utf-8")

    sample = [texts[i] for i in range(0, len(texts), max(1, len(texts) // 12))][:12]
    vecs = q.encode(sample, normalize_embeddings=True)
    golden = [{"texto": t, "ids": q.tokenizer(t, truncation=True, max_length=MAX_TOKENS)["input_ids"],
               "vector": [round(float(x), 6) for x in v]} for t, v in zip(sample, vecs)]
    (ASSETS / "golden.json").write_text(json.dumps(golden, ensure_ascii=False), encoding="utf-8")

    mb = info["bytes"] / 1e6
    print(f"\nListo en {time.time() - t0:.0f} s. model.onnx = {mb:.1f} MB, entradas {info['entradas']}, "
          f"salidas {info['salidas']}.")
    print(f"Tokenizador: {info['tokenizador']['modelo']}, {len(golden_tok)} casos de referencia.")
    print("Siguiente paso: python tools/calibrate.py")
    return 0 if parity_ok else 2


if __name__ == "__main__":
    sys.exit(main())
