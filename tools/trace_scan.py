#!/usr/bin/env python3
"""Busca en el repositorio términos que no deben publicarse (datos privados, nombres reales,
restos de otros proyectos). La lista NO vive en el repo: por defecto se lee de
../_privado/terminos_prohibidos.txt (uno por línea, '#' = comentario).

Uso:
    python tools/trace_scan.py                # todo el árbol versionable
    python tools/trace_scan.py --staged       # solo lo que está en el índice (hook pre-commit)
    python tools/trace_scan.py --terms RUTA [rutas...]

Sale con 1 y lista archivo:línea:término si encuentra algo; 0 si está limpio.
"""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_TERMS = ROOT.parent / "_privado" / "terminos_prohibidos.txt"
SKIP_DIRS = {".git", ".gradle", "build", ".idea", "__pycache__"}
BINARY_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".jar", ".apk", ".aab", ".onnx",
              ".zip", ".so", ".fst", ".mdl", ".ttf", ".otf", ".pdf", ".ico"}


def normalize(text: str) -> str:
    text = unicodedata.normalize("NFD", text.lower())
    return "".join(c for c in text if unicodedata.category(c) != "Mn")


def load_terms(path: Path) -> list[tuple[str, re.Pattern[str]]]:
    terms = []
    for line in path.read_text(encoding="utf-8").splitlines():
        t = normalize(line.strip())
        if not t or t.startswith("#"):
            continue
        # Inicio de palabra: atrapa identificadores compuestos («TerminoVoz», «termino_x») sin
        # dar falsos positivos dentro de otras palabras (un término no se busca a mitad de palabra).
        pattern = re.compile(r"(?<![a-z0-9])" + re.escape(t))
        terms.append((t, pattern))
    return terms


def iter_files(paths: list[Path]):
    for p in paths:
        if p.is_file():
            yield p
        elif p.is_dir():
            for f in sorted(p.rglob("*")):
                if f.is_file() and not (set(f.relative_to(p).parts) & SKIP_DIRS):
                    yield f


def staged_files() -> list[Path]:
    out = subprocess.run(["git", "diff", "--cached", "--name-only", "--diff-filter=ACMR"],
                         cwd=ROOT, capture_output=True, text=True, check=True).stdout
    return [ROOT / line for line in out.splitlines() if line]


def scan(files, terms) -> list[str]:
    hits = []
    for f in files:
        if f.suffix.lower() in BINARY_EXT:
            continue
        try:
            text = f.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        rel = f.relative_to(ROOT) if f.is_relative_to(ROOT) else f
        name_hits = [t for t, rx in terms if rx.search(normalize(str(rel)))]
        hits += [f"{rel}:0:{t} (en el nombre)" for t in name_hits]
        for n, line in enumerate(text.splitlines(), 1):
            norm = normalize(line)
            hits += [f"{rel}:{n}:{t}" for t, rx in terms if rx.search(norm)]
    return hits


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--terms", type=Path, default=DEFAULT_TERMS)
    ap.add_argument("--staged", action="store_true")
    ap.add_argument("paths", nargs="*", type=Path)
    a = ap.parse_args(argv)
    if not a.terms.exists():
        print(f"trace_scan: no existe la lista de términos {a.terms}; no se revisó nada.", file=sys.stderr)
        return 2
    terms = load_terms(a.terms)
    files = staged_files() if a.staged else list(iter_files(a.paths or [ROOT]))
    hits = scan(files, terms)
    for h in hits:
        print(h)
    print(f"trace_scan: {len(files)} archivos, {len(hits)} coincidencias.", file=sys.stderr)
    return 1 if hits else 0


if __name__ == "__main__":
    sys.exit(main())
