"""Tests for the reference adapter; run inside the reference image (``just harness test-reference``)."""

from __future__ import annotations

import json
import struct
import zipfile
import zlib
from pathlib import Path

import httpx
import pytest

from harness import (
    COMPARISONS,
    an_roundtrip,
    epub_an_push,
    epub_books,
    epub_cfi,
    epub_chapter_map,
    epub_highlights,
    epub_moon_render,
    epub_parser_parity,
    epub_po_push,
    epub_structure,
    mobi6_chapters,
    mobi_sections,
    pdf_po_push,
    po_roundtrip,
)
from harness.__main__ import write_reference
from harness.fake_grimmory import FakeGrimmoryClient
from harness.inputs import Roots

DEVICE_FIXTURE = {
    "captures": [
        {"id": "po-1", "kind": "po", "raw": "1738611943423*3@0#0:1.4%"},
        {
            "id": "P1",
            "kind": "probe",
            "raw": "#\n1\nBook\n/p\n/p\n3\n0\n0\n5\n-1\n2\n\n\nHello\n0\n0\n0\n",
            "anHeader": ["1000", "indent:true", "trim:true"],
        },
        {"id": "D1", "kind": "deleted", "raw": "#\n0\n\n\n\n3\n0\n0\n0\n0\n2\n\nnote\n0\n0\n0\n*DELETED*\n"},
    ]
}


@pytest.fixture
def roots(tmp_path: Path) -> Roots:
    samples, corpus = tmp_path / "samples", tmp_path / "corpus"
    (samples / "device").mkdir(parents=True)
    (samples / "format").mkdir()
    corpus.mkdir()
    (samples / "format" / "a.po").write_text("1*2@3#4:5.5%|-7\n", encoding="utf-8")
    (samples / "format" / "bad.po").write_text("not a position\n", encoding="utf-8")
    (samples / "device" / "book.json").write_text(json.dumps(DEVICE_FIXTURE), encoding="utf-8")
    (samples / "format" / "pdf.an").write_bytes(zlib.compress(b"100#A*#1#A1#2#A2#3#A3#4#A4#5#A5##A6##A7#t#A8##A@#"))
    (corpus / "Book.epub").write_bytes(b"epub bytes")
    return Roots(samples=samples, corpus=corpus)


def test_po_cases_cover_files_and_device_captures(roots: Roots) -> None:
    ids = [case.id for case in po_roundtrip.cases(roots)]
    assert ids == ["samples/format/a.po", "samples/format/bad.po", "samples/device/book.json#po-1"]


def test_po_output_has_fields_serialization_and_percent_rewrites(roots: Roots) -> None:
    output = po_roundtrip.run({"text": "1*2@3#4:5.5%", "percents": [0.25, 100.0]}, roots)
    assert output == {
        "format": "epub", "deviceId": "1", "percent": 5.5, "chapter": 2, "split": 3, "offset": 4, "page": None,
        "scroll": None, "serialized": "1*2@3#4:5.5%", "withPercent": ["1*2@3#4:0.2%", "1*2@3#4:100.0%"],
    }


def test_po_parse_failure_is_an_error_output(roots: Roots) -> None:
    assert "error" in po_roundtrip.run({"file": "samples/format/bad.po", "percents": []}, roots)


def test_pdf_po_push_cases_are_a_phones_and_made_up_ones(roots: Roots) -> None:
    captures = [
        {"id": name, "kind": "po", "raw": f"1*{page}:{percent}%", "parsed": {"format": "pdf", "page": page, "percent": percent}}
        for name, page, percent in [("page-3", 2, "30.0"), ("last", 9, "100")]
    ]
    (roots.samples / "device").mkdir(exist_ok=True)
    (roots.samples / "device" / "a-pdf.json").write_text(json.dumps({"captures": captures}), encoding="utf-8")
    cases = {case.id: case.input for case in pdf_po_push.cases(roots)}
    assert cases["samples/device/a-pdf.json#page-3"] == {"text": "1*2:30.0%", "pages": 10}
    assert cases["338 pages, 0"]["text"] == "1738611943423*0:0.2%"
    assert cases["338 pages, 337"]["text"] == "1738611943423*337:100%"
    assert cases["1 pages, 0"]["text"] == "1738611943423*0:100%"


def test_pdf_po_push_brings_the_page_back(roots: Roots) -> None:
    output = pdf_po_push.run({"text": "1738611943423*22:6.8%", "pages": 338}, roots)
    assert output == {"device": "1738611943423", "page": 22, "percent": 6.8, "grimmoryPage": 22}


def test_an_cases_cover_files_probes_and_deleted_captures(roots: Roots) -> None:
    cases = list(an_roundtrip.cases(roots))
    assert [c.id for c in cases] == ["samples/format/pdf.an", "samples/device/book.json#P1", "samples/device/book.json#D1"]
    assert cases[1].input["text"].startswith("1000\nindent:true\ntrim:true\n#\n")
    assert cases[2].input["text"].startswith("#\n")


def test_an_probe_parses_through_readsync(roots: Roots) -> None:
    case = next(c for c in an_roundtrip.cases(roots) if c.id.endswith("#P1"))
    output = an_roundtrip.run(case.input, roots)
    assert output["kind"] == "epub"
    assert output["header"] == {"totalLength": "1000", "indent": True, "trim": True}
    assert output["records"][0]["text"] == "Hello"
    assert output["reparsed"] == output["records"]
    assert output["reparsedHeader"] == output["header"]


def test_an_pdf_and_header_less_inputs(roots: Roots) -> None:
    assert an_roundtrip.run({"file": "samples/format/pdf.an"}, roots) == {"kind": "pdf"}
    header_less = next(c for c in an_roundtrip.cases(roots) if c.id.endswith("#D1"))
    output = an_roundtrip.run(header_less.input, roots)
    assert "error" in output["header"]
    assert "reparsed" not in output


def test_roots_refuse_paths_outside_the_mounts(roots: Roots) -> None:
    with pytest.raises(ValueError):
        roots.resolve("samples/../corpus/Book.epub")
    with pytest.raises(ValueError):
        roots.resolve("elsewhere/x")


@pytest.mark.asyncio
async def test_fake_client_serves_corpus_files_and_404s_the_rest(roots: Roots) -> None:
    client = FakeGrimmoryClient(roots.corpus)
    response = await client.request("GET", "download_book", path_params={"bookId": "Book.epub"})
    assert response.content == b"epub bytes"
    with pytest.raises(httpx.HTTPStatusError):
        await client.request("GET", "download_book", path_params={"bookId": "Missing.epub"})
    with pytest.raises(httpx.HTTPStatusError):
        await client.request("GET", "download_book", path_params={"bookId": "../samples/format/a.po"})
    with pytest.raises(NotImplementedError):
        await client.request("GET", "book_progress", path_params={"bookId": "Book.epub"})


def test_write_reference_writes_one_document_per_comparison(roots: Roots, tmp_path: Path) -> None:
    out = tmp_path / "out"
    assert write_reference(roots, out, []) == 0
    written = sorted(p.name for p in (out / "reference").glob("*.json"))
    assert written == sorted(f"{name}.json" for name in COMPARISONS)
    document = json.loads((out / "reference" / "po-roundtrip.json").read_text(encoding="utf-8"))
    assert document["formatVersion"] == 1 and document["comparison"] == "po-roundtrip"
    assert [c["id"] for c in document["cases"]][0] == "samples/format/a.po"


def test_write_reference_records_a_partial_selection(roots: Roots, tmp_path: Path) -> None:
    out = tmp_path / "out"
    assert write_reference(roots, out, ["po-roundtrip"]) == 0
    assert (out / "reference" / "selection.txt").read_text(encoding="utf-8") == "po-roundtrip\n"
    assert write_reference(roots, out, []) == 0
    assert not (out / "reference" / "selection.txt").exists()


def test_saved_regression_cases_are_not_samples(roots: Roots) -> None:
    saved = roots.samples / "harness" / "regressions" / "po-roundtrip"
    saved.mkdir(parents=True)
    (saved / "case-1234.po").write_text("1*2@3#4:5.5%\n", encoding="utf-8")
    assert not any("regressions" in case.id for case in po_roundtrip.cases(roots))


def test_roots_refuse_unknown_root_names(roots: Roots) -> None:
    with pytest.raises(ValueError):
        roots.root("elsewhere")


def test_write_reference_rejects_unknown_names(roots: Roots, tmp_path: Path) -> None:
    assert write_reference(roots, tmp_path / "out", ["nope"]) == 2


@pytest.mark.asyncio
@pytest.mark.skipif(not Path("/app/src/readsync").is_dir(), reason="needs the reference image (Node bridge)")
async def test_bridge_answers_through_readsync_env(tmp_path: Path) -> None:
    from harness.readsync_env import ReadsyncEnv

    env = ReadsyncEnv(tmp_path)
    try:
        split_map = await env.bridge.describe_moon_split_map("<html><body><p>Hello</p></body></html>")
    finally:
        await env.aclose()
    assert len(split_map["chunks"]) == 1


IN_IMAGE = pytest.mark.skipif(not Path("/app/src/readsync").is_dir(), reason="needs the reference image (Node bridge)")

_OPF = """<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata/>
  <manifest>
    <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
    <item id="b" href="b%20c.xhtml" media-type="application/xhtml+xml"/>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
  </manifest>
  <spine toc="ncx"><itemref idref="a"/><itemref idref="b"/></spine>
</package>
"""
_NCX = """<?xml version="1.0"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
  <navPoint playOrder="1"><content src="a.xhtml"/></navPoint>
  <navPoint playOrder="7"><content src="a.xhtml#two"/></navPoint>
  <navPoint><content src="b%20c.xhtml"/></navPoint>
</navMap></ncx>
"""


def _write_small_epub(path: Path, first_body: str) -> None:
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("META-INF/container.xml", '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
                    '<rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>')
        zf.writestr("OEBPS/content.opf", _OPF)
        zf.writestr("OEBPS/toc.ncx", _NCX)
        zf.writestr("OEBPS/a.xhtml", f"<html><body>{first_body}</body></html>")
        zf.writestr("OEBPS/b%20c.xhtml", "<html>\r\n<body><p>three</p></body></html>")


@pytest.fixture
def epub_roots(tmp_path: Path) -> Roots:
    samples, corpus = tmp_path / "samples", tmp_path / "corpus"
    samples.mkdir()
    corpus.mkdir()
    _write_small_epub(corpus / "Small.epub", '<p>one</p><h2 id="two">two</h2>')
    (corpus / "Broken.epub").write_bytes(b"not a zip")
    return Roots(samples=samples, corpus=corpus)


def test_epub_cases_are_corpus_books(epub_roots: Roots) -> None:
    for module in (epub_structure, epub_parser_parity, epub_chapter_map, epub_moon_render, epub_cfi, epub_po_push, epub_highlights,
                   epub_an_push):
        assert [c.id for c in module.cases(epub_roots)] == ["corpus/Broken.epub", "corpus/Small.epub"]
    with pytest.raises(ValueError):
        epub_books.book_id({"file": "samples/x.epub"})


@IN_IMAGE
def test_epub_structure_through_readsync(epub_roots: Roots) -> None:
    output = epub_structure.run({"file": "corpus/Small.epub"}, epub_roots)
    assert output["spineHrefs"] == ["a.xhtml", "b%20c.xhtml"]
    assert output["spinePaths"] == ["OEBPS/a.xhtml", "OEBPS/b%20c.xhtml"]
    assert output["ncxTrusted"] is True
    assert [n["playOrder"] for n in output["navPoints"]] == [1, 7, None]
    assert output["navPointSpineIndex"] == [0, 0, 1]
    assert "error" in epub_structure.run({"file": "corpus/Broken.epub"}, epub_roots)


@IN_IMAGE
def test_epub_parser_parity_signs_every_spine_file(epub_roots: Roots) -> None:
    files = epub_parser_parity.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert [f["textLength"] for f in files] == [len("onetwo"), len("three")]
    assert all(len(f["digest"]) == 64 for f in files)


@IN_IMAGE
def test_epub_chapter_map_resolves_both_ways(epub_roots: Roots) -> None:
    output = epub_chapter_map.run({"file": "corpus/Small.epub"}, epub_roots)
    assert [c["relaxed"] for c in output["chapters"]] == [[0, 0], [0, 3], [1, 0], None, None]
    assert {"spine": 0, "offset": 4, "result": [1, 3]} in output["reverse"]


def test_epub_moon_render_samples_are_both_ends_their_neighbours_and_sixteenths() -> None:
    assert epub_moon_render.samples(0) == [0, 1, 5]
    assert epub_moon_render.samples(32) == [0, 1, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30, 31, 32, 37]
    assert epub_moon_render.digest("a") == "ffe9aaeaa2a2d5048174df0b80599ef0197ec024c4b051bc9860cff58ef7f9f3"
    assert epub_moon_render.utf16_slice("a\U0001F600b", 1, 3) == "\U0001F600"


@IN_IMAGE
def test_epub_moon_render_renders_every_chunk_in_every_mode(epub_roots: Roots) -> None:
    files = epub_moon_render.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert [len(f["split"]["chunks"]) for f in files] == [1, 1]
    modes = files[1]["chunks"][0]["modes"]
    assert set(modes) == set(epub_moon_render.MODES)
    assert modes["trim"]["length"] == len("three\n")
    assert modes["notrim"]["length"] == len("three\n\n")
    assert "error" in epub_moon_render.run({"file": "corpus/Broken.epub"}, epub_roots)


@IN_IMAGE
def test_epub_moon_render_slices_and_labels_the_chunks_of_a_long_file(epub_roots: Roots) -> None:
    long = "x" * 100_000
    _write_small_epub(epub_roots.corpus / "Long.epub", f"<p>{long}</p><p>second</p>")
    file = epub_moon_render.run({"file": "corpus/Long.epub"}, epub_roots)["files"][0]
    assert [c["subIndex"] for c in file["split"]["chunks"]] == [0, 1]
    first, second = (chunk["modes"]["trim"] for chunk in file["chunks"])
    assert first["sha256"] == epub_moon_render.digest(f"{long}\n[1/2]")
    assert second["sha256"] == epub_moon_render.digest("second\n")


@IN_IMAGE
def test_epub_cfi_makes_and_resolves_cfis_at_every_sample(epub_roots: Roots) -> None:
    first, second = epub_cfi.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert first["length"] == first["shownLength"] == len("onetwo")
    assert [p[0] for p in first["points"]] == epub_moon_render.samples(6)
    assert [3, "epubcfi(/6/2!/4/4[two]/1:0)", 3] in first["points"]
    assert first["points"][-1] == [11, "epubcfi(/6/2!/4/4[two]/1:3)", 6]
    assert [2, 3, "epubcfi(/6/2!/4,/2/1:2,/4[two]/1:0)", 2, 3] in first["ranges"]
    assert second["points"][0] == [0, "epubcfi(/6/4!/4/2/1:0)", 0]
    assert "error" in epub_cfi.run({"file": "corpus/Broken.epub"}, epub_roots)


@IN_IMAGE
def test_epub_po_push_writes_a_position_for_every_sixth_of_a_file(epub_roots: Roots) -> None:
    assert epub_po_push.samples(0) == [0]
    assert epub_po_push.samples(100) == [0, 16, 33, 50, 66, 83, 100]
    first, second = epub_po_push.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert [p["offset"] for p in first["places"]] == [0, 1, 2, 3, 4, 5, 6]
    assert first["places"][1]["po"] == "1738611943423*0@0#1:12.3%"
    assert first["places"][4]["po"] == "1738611943423*1@0#2:12.3%"  # its second chapter, from the line break before it
    assert second["length"] == len("three")
    assert "error" in epub_po_push.run({"file": "corpus/Broken.epub"}, epub_roots)


@IN_IMAGE
def test_epub_highlights_come_back_from_moon(epub_roots: Roots) -> None:
    assert epub_highlights.samples(0) == []
    assert epub_highlights.samples(3) == [(0, 3), (1, 3), (2, 3)]
    assert epub_highlights.samples(1200)[:2] == [(0, 60), (100, 160)]
    first, second = epub_highlights.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert second["length"] == len("three")
    assert second["highlights"][0] == {"offset": 0, "end": 5, "cfi": "epubcfi(/6/4!/4/2,/1:0,/1:5)"}
    assert "error" in epub_highlights.run({"file": "corpus/Broken.epub"}, epub_roots)


@IN_IMAGE
def test_epub_an_push_adds_a_record_for_every_passage(epub_roots: Roots) -> None:
    first, second = epub_an_push.run({"file": "corpus/Small.epub"}, epub_roots)["files"]
    assert second["highlights"][0] == {
        "offset": 0, "end": 5, "kept": True,
        "record": ["8", "A Book", "/sdcard/Books/a.epub", "/sdcard/books/a.epub", "2", "0", "0", "5", str(0x77FACC15), "1798106400000", "", ""],
    }
    assert len(first["highlights"]) == 6
    assert "error" in epub_an_push.run({"file": "corpus/Broken.epub"}, epub_roots)


def _write_small_mobi(path: Path, text: bytes) -> None:
    """A MOBI6 book of one text record that isn't compressed, without any index."""
    header = bytearray(264)
    struct.pack_into(">HHIHHH", header, 0, 1, 0, len(text), 1, 4096, 0)
    struct.pack_into(">4sIIIII", header, 16, b"MOBI", len(header) - 16, 2, 65001, 1, 6)
    struct.pack_into(">I", header, 108, 0xFFFFFFFF)  # no pictures
    struct.pack_into(">I", header, 244, 0xFFFFFFFF)  # no index
    records = [bytes(header), text]
    offset = 78 + 8 * len(records) + 2
    entries = b""
    for number, record in enumerate(records):
        entries += struct.pack(">II", offset, number)
        offset += len(record)
    name = struct.pack(">32s28x8s8xH", b"small", b"BOOKMOBI", len(records))
    path.write_bytes(name + entries + b"\0\0" + b"".join(records))


def test_mobi_sections_cases_are_every_mobi_type(roots: Roots) -> None:
    for name in ("a.mobi", "b.azw", "C.AZW3", "d.epub"):
        (roots.corpus / name).write_bytes(b"")
    ids = [case.id for case in mobi_sections.cases(roots)]
    assert ids == ["corpus/a.mobi", "corpus/b.azw", "corpus/C.AZW3"]


@IN_IMAGE
def test_mobi_sections_runs_grimmorys_reader(roots: Roots) -> None:
    _write_small_mobi(roots.corpus / "Small.mobi", "<p>oné</p><mbp:pagebreak/><p>two</p>".encode())
    output = mobi_sections.run({"file": "corpus/Small.mobi"}, roots)
    assert output["format"] == "MOBI6"
    first, second = output["sections"]
    assert (first["type"], first["html"]["length"]) == ("text/html", len("<p>oné</p>"))
    assert first["size"] == len("<p>oné</p>".encode())
    assert second["html"]["length"] == len("<p>two</p>")
    assert first["tree"]["digest"] != second["tree"]["digest"]


def test_mobi6_chapters_samples_have_the_first_and_the_last() -> None:
    assert mobi6_chapters.samples([1, 2, 3]) == [1, 2, 3]
    sampled = mobi6_chapters.samples(list(range(100)))
    assert (sampled[0], sampled[-1], len(sampled)) == (0, 99, mobi6_chapters.SAMPLES)


@IN_IMAGE
def test_mobi6_chapters_follows_readsyncs_cfis(roots: Roots, monkeypatch: pytest.MonkeyPatch) -> None:
    text = b"<p>one <a filepos=0000000000>to four</a></p><mbp:pagebreak/><p>two</p><p>three</p><p>four</p>"
    linked, unlinked = text.index(b"<p>four"), text.index(b"<p>three")
    _write_small_mobi(roots.corpus / "Small.mobi", text.replace(b"0000000000", b"%010d" % linked))
    monkeypatch.setattr(mobi6_chapters, "mobi6_chapter_fileposes", lambda _: [linked, unlinked, None, 0])
    output = mobi6_chapters.run({"file": "corpus/Small.mobi"}, roots)
    assert output == {
        "order": [linked, unlinked, None, 0],
        "chapters": [
            {"filepos": 0, "section": 0, "text": "onetofour", "atPlace": None},
            {"filepos": unlinked, "section": 1, "text": "twothreefour", "atPlace": None},
            {"filepos": linked, "section": 1, "text": "twothreefour", "atPlace": "four"},
        ],
    }


@IN_IMAGE
def test_mobi6_chapters_of_a_book_without_contents_is_an_error(roots: Roots) -> None:
    _write_small_mobi(roots.corpus / "Small.mobi", b"<p>one</p>")
    (roots.corpus / "Broken.mobi").write_bytes(b"not a book")
    assert "error" in mobi6_chapters.run({"file": "corpus/Small.mobi"}, roots)
    assert "error" in mobi6_chapters.run({"file": "corpus/Broken.mobi"}, roots)


@IN_IMAGE
def test_mobi_sections_of_another_file_is_an_error(roots: Roots) -> None:
    (roots.corpus / "Broken.mobi").write_bytes(b"not a book")
    assert "error" in mobi_sections.run({"file": "corpus/Broken.mobi"}, roots)
