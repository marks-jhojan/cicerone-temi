import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import trace_scan  # noqa: E402


def _terms(tmp_path, *lines):
    p = tmp_path / "t.txt"
    p.write_text("# comentario\n" + "\n".join(lines), encoding="utf-8")
    return trace_scan.load_terms(p)


def test_detects_accented_and_case_insensitive(tmp_path):
    f = tmp_path / "a.kt"
    f.write_text('val x = "Ánimo total"\n', encoding="utf-8")
    hits = trace_scan.scan([f], _terms(tmp_path, "animo"))
    assert len(hits) == 1 and hits[0].endswith(":1:animo")


def test_word_start_only(tmp_path):
    f = tmp_path / "a.kt"
    f.write_text("desanimo\n", encoding="utf-8")
    assert trace_scan.scan([f], _terms(tmp_path, "animo")) == []


def test_catches_compound_identifiers(tmp_path):
    f = tmp_path / "a.kt"
    f.write_text('const val TAG = "AnimoVoice"\nval animo_x = 1\n', encoding="utf-8")
    assert len(trace_scan.scan([f], _terms(tmp_path, "animo"))) == 2


def test_phrase_and_clean_file(tmp_path):
    f = tmp_path / "a.md"
    f.write_text("hola mundo\nuna frase prohibida aqui\n", encoding="utf-8")
    hits = trace_scan.scan([f], _terms(tmp_path, "frase prohibida"))
    assert hits and ":2:" in hits[0]
    g = tmp_path / "b.md"
    g.write_text("todo limpio\n", encoding="utf-8")
    assert trace_scan.scan([g], _terms(tmp_path, "frase prohibida")) == []


def test_missing_terms_file_returns_2(tmp_path):
    assert trace_scan.main(["--terms", str(tmp_path / "no.txt"), str(tmp_path)]) == 2
