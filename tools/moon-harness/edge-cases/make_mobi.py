"""Builds ``edge-cases-mobi6.mobi``, ``edge-cases-mobi6-valid.mobi`` and ``edge-cases-kf8.azw3`` in ``backend/src/test/resources/moonsync/books/``: synthetic
books (original content, free to commit) with what ordinary MOBI books rarely have, so that every harness run covers it.

- MOBI6: Huffman compression, Windows-1252 text, links to every kind of place, HTML that is only right in quirks mode or
  that changes when it is written out and parsed again. The valid one is the same without what makes positions impossible.
- KF8: several fragments in a skeleton, a file without any, drawings, a file that isn't well-formed, damaged UTF-8.

Run from the repo root: ``python tools/moon-harness/edge-cases/make_mobi.py``. The output is deterministic. With a
folder as argument, it writes the first and the last one there instead, in a form that libmobi can read.
"""

from __future__ import annotations

import re
import struct
import sys
from pathlib import Path

BOOKS = Path(__file__).resolve().parents[3] / "backend/src/test/resources/moonsync/books"
RECORD_SIZE = 4096
NONE = 0xFFFFFFFF
#: One white pixel.
PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010802000000907753de"
                    "0000000c49444154789c63f8ffff3f0005fe02fea72d1b9d0000000049454e44ae426082")


# ---- Container ----

def palm_database(name: str, records: list[bytes]) -> bytes:
    start = 78 + 8 * len(records) + 2
    listing, body = b"", b""
    for i, record in enumerate(records):
        listing += struct.pack(">LL", start + len(body), i)
        body += record
    header = name.encode("ascii").ljust(32, b"\0") + bytes(28) + b"BOOKMOBI" + bytes(8) + struct.pack(">H", len(records))
    return header + listing + bytes(2) + body


def header_record(*, title: str, compression: int, text_length: int, text_records: int, encoding: int, version: int,
                  fields: dict[int, int]) -> bytes:
    """Record 0: PalmDOC and MOBI header, EXTH with the title, title. ``fields`` are more numbers by their place."""
    length = 264
    record = bytearray(length)
    struct.pack_into(">HHLHHHH", record, 0, compression, 0, text_length, text_records, RECORD_SIZE, 0, 0)
    struct.pack_into(">4sLLLLL", record, 16, b"MOBI", length - 16, 2, encoding, 1, version)
    data = title.encode("ascii")
    exth_record = struct.pack(">LL", 503, 8 + len(data)) + data
    exth = struct.pack(">4sLL", b"EXTH", 12 + len(exth_record), 1) + exth_record
    exth += bytes(-len(exth) % 4)
    # 40 to 80: indexes, the first of which makes the book a dictionary.
    for at in (*range(40, 84, 4), 112, 192, 244, 248, 252, 260):
        struct.pack_into(">L", record, at, NONE)
    for at, value in {84: length + len(exth), 88: len(data), 128: 0x40, **fields}.items():
        struct.pack_into(">L", record, at, value)
    return bytes(record) + exth + data + bytes(4)


def trailing(following: bytes, overlap: int) -> bytes:
    """What flags 0b11 say follows a record's text: the rest of a cut character, then an entry with its length."""
    return following[:overlap] + bytes([overlap]) + b"\x01\x02\x83"


# ---- Huffman compression: 8-bit codes for the first 128 phrases, 12-bit codes for the others ----

class Huffman:
    def __init__(self, phrases: list[bytes | list[int]]) -> None:
        """A phrase is its bytes, or the numbers of other phrases, which it is then compressed with."""
        self.phrases = phrases
        self.texts = [b"".join(phrases[n] for n in p) if isinstance(p, list) else p for p in phrases]  # type: ignore[misc]
        self.by_length = sorted(range(len(phrases)), key=lambda n: -len(self.texts[n]))

    def encode(self, numbers: list[int]) -> bytes:
        bits = "".join(f"{0xFF - n:08b}" if n < 128 else f"{128 + 0x7FF - n:012b}" for n in numbers)
        # The zeros at the end start a 12-bit code that isn't all there.
        return bytes(int(bits[i:i + 8].ljust(8, "0"), 2) for i in range(0, len(bits), 8))

    def compress(self, text: bytes) -> bytes:
        numbers, at = [], 0
        while at < len(text):
            number = next(n for n in self.by_length if text.startswith(self.texts[n], at))
            numbers.append(number)
            at += len(self.texts[number])
        return self.encode(numbers)

    def records(self) -> list[bytes]:
        by_first_byte = b"".join(struct.pack(">L", 0xFF << 8 | 0x80 | 8 if i >= 0x80 else 9) for i in range(256))
        by_length = b"".join(struct.pack(">LL", 0, 128 + 0x7FF) if i == 12 else struct.pack(">LL", NONE, 0) for i in range(1, 33))
        huff = struct.pack(">4sLLLLL", b"HUFF", 24, 24, 24 + len(by_first_byte), 0, 0) + by_first_byte + by_length
        return [huff] + [self.cdic(self.phrases[i:i + 256]) for i in range(0, len(self.phrases), 256)]

    def cdic(self, phrases: list[bytes | list[int]]) -> bytes:
        places, data = b"", b""
        for phrase in phrases:
            places += struct.pack(">H", 2 * len(phrases) + len(data))
            stored = self.encode(phrase) if isinstance(phrase, list) else phrase
            data += struct.pack(">H", len(stored) | (0 if isinstance(phrase, list) else 0x8000)) + stored
        return struct.pack(">4sLLL", b"CDIC", 16, len(self.phrases), 8) + places + data


# ---- MOBI6 ----

#: ``[[name]]`` marks a place; ``filepos={name}`` links to it.
MOBI6 = """<html><head><guide><reference type="cover" title="Cover" filepos={cover} />\
<reference type="other toc" title="Contents" filepos={contents} /></guide></head><body>\
<h1>[[cover]]Edge cases</h1><p>The first section gets no anchors, though the contents link to it.</p>\
<mbp:pagebreak/>[[contents]]<h2>Contents</h2><p>[[in-contents]]Nor does this one.</p>\
<blockquote><a filepos={cover}>Cover</a></blockquote><p><a filepos={one}>One</a></p><p><a filepos={two}>Two</a></p>\
<p><a filepos={in-contents}>Here</a> <a href="x" filepos='{middle}'>The middle of a sentence</a></p>\
<p><a filepos={in-tag}>A tag</a> <a filepos={end}>The end</a> <a filepos=99999999999999999999>Nowhere</a></p>\
< PageBreak >[[one]]<h2>One</h2><p>\x93Quotes\x94 and a dash \x97 are one byte each, and so is \x81, which is no character.</p>\
<p>In the [[middle]]middle of a sentence. The same place <a filepos={middle:unpadded}>written in another way</a> is another anchor.</p>\
<p>A paragraph with a table <table border=1><tr><td>in quirks mode<td>it stays inside</table> and goes on.</p>\
<pre>\n\nA line break at the start is dropped each time it is parsed.</pre>\
<p [[in-tag]]align="center">An anchor in a tag.</p>\
<b>Bold <p>across paragraphs</b> and <i>italic <b>both</i> bold</b></p>\
<a filepos={two}><p>A link around</p><p>two paragraphs</p></a>\
<p>&amp;lt; &lt;b&gt; &nbsp; &#151; &#xD800; &copy</p><img recindex="00001" align="baseline"><br/><br>\
<ul><li>one<li>two<ul><li>three</ul></ul><font size=+1>Unclosed <i>elements\
<mbp:pagebreak /><MBP:PAGEBREAK><html><head><meta http-equiv="Content-Type" content="text/html; charset=windows-1252"></head>\
<body><p>A section that says it is in Windows-1252 \x96 a dash.</p>\
<mbp:pagebreak/>[[declared]]<html><head><meta http-equiv="Content-Type" content="text/html; charset=windows-1252"></head>\
<body><p>The same \x96 with <a filepos={declared}>a link to its start</a>, which puts what it says into the body.</p>\
<mbp:pagebreak/>[[two]]<h2>Two</h2>\
<div height="1em"></div><p width="0pt">The second section before this one is empty.<mbp:nu>Unknown</mbp:nu></p>\
<xmp><b>raw & text</b></xmp><textarea>\n\nx</textarea><p>{filler}</p><center>Last[[end]]</center></body></html>"""


def mobi6_text(*, valid: bool) -> bytes:
    filler = " ".join(f"Sentence {i} of a long paragraph, which takes the text into another record." for i in range(90))
    text = MOBI6.replace("{filler}", filler)
    if valid:
        text = text.replace("\x81", "x").replace("< PageBreak >", "<mbp:pagebreak>")
    marks = re.compile(r"\[\[([\w-]+)]]")
    links = re.compile(r"\{([\w-]+)(:unpadded)?}")
    # Links are as long as what they are replaced with, so that the places don't move: 10 digits, or 3.
    sized = links.sub(lambda m: "0" * (3 if m[2] else 10), text)
    places: dict[str, int] = {}
    before = 0
    for mark in marks.finditer(sized):
        places[mark[1]] = mark.start() - before
        before += len(mark[0])
    assert 100 <= places["middle"] < 1000
    filled = links.sub(lambda m: str(places[m[1]]) if m[2] else f"{places[m[1]]:010d}", marks.sub("", text))
    return filled.encode("latin-1")


def mobi6_contents(text: bytes) -> list[bytes]:
    """A table of contents whose entries, sorted by level as in real books, aren't in the order of the text."""
    places = [text.index(b"<h1>"), text.index(b"<h2>Two"), text.index(b"<h2>One"), text.index(b"In the middle") + 7]
    labels = ["Edge cases", "Two \u2013 & last", "One", "The middle"]
    # Place, label, level, and where these are: parent, first child, last child.
    return contents([1], [(0x07, [places[0], 0, 0]), (0x07, [places[1], 1, 0]), (0x3F, [places[2], 2, 0, 0, 3, 3]),
                          (0x0F, [places[3], 3, 1, 2])], labels)


def mobi6(*, compressed: bool = True, valid: bool = False) -> bytes:
    """``compressed=False`` is for libmobi, which can't read this Huffman table. ``valid=True`` leaves out what keeps places
    from being converted: the byte that is no character (what Moon+ makes of it isn't known, so there are no positions in a
    book with one), and the page break written so that it is text in Moon+ and nothing in Grimmory's reader."""
    text = mobi6_text(valid=valid)
    words = [b" paragraph", b"Sentence ", b" of a long", b"record.", b" ", b"which takes "]
    single = [bytes([i]) for i in range(256)]
    # Phrases of phrases: " of a long paragraph" and, of that one, " of a long paragraph" twice.
    huffman = Huffman([*words, *single, [2, 0], [4, 4], b", ", b"into another "])
    records = [(huffman.compress(part) if compressed else part) + b"\x01\x02\x83"
               for part in (text[i:i + RECORD_SIZE] for i in range(0, len(text), RECORD_SIZE))]
    tables = huffman.records()
    ncx = mobi6_contents(text)
    first = 1 + len(records)
    at_ncx = first + len(tables)
    header = header_record(title="Edge cases MOBI6", compression=17480 if compressed else 1, text_length=len(text),
                           text_records=len(records), encoding=1252, version=6,
                           fields={108: at_ncx + len(ncx), 112: first, 116: len(tables), 240: 0b10, 244: at_ncx})
    return palm_database("Edge_cases_MOBI6", [header, *records, *tables, *ncx, PNG])


# ---- KF8 ----

def number(value: int) -> bytes:
    """A number of 7 bits per byte, the last one with the highest bit set."""
    out = [value & 0x7F | 0x80]
    while value := value >> 7:
        out.insert(0, value & 0x7F)
    return bytes(out)


def index(tags: list[tuple[int, int, int]], entries: list[tuple[str, int, bytes]], labels: bytes = b"") -> list[bytes]:
    """An index of ``(name, control byte, numbers)``, whose tags are ``(tag, values each, mask)``."""
    def indx(at: int, count: int, rest: bytes) -> bytes:
        return struct.pack(">4sLLLLLLLLLLLLL", b"INDX", 192, 0, 0, 0, at, count, 65001, NONE, len(entries), 0, 0, 0,
                           1 if labels else 0).ljust(192, b"\0") + rest

    table = b"".join(bytes([*tag, 0]) for tag in tags) + bytes([0, 0, 0, 1])
    tagx = struct.pack(">4sLL", b"TAGX", 12 + len(table), 1) + table
    body, places = b"", b""
    for name, control, numbers in entries:
        places += struct.pack(">H", 192 + len(body))
        body += bytes([len(name)]) + name.encode("ascii") + bytes([control]) + numbers
    main = indx(192 + len(tagx), 1, tagx + b"IDXT")
    return [main, indx(192 + len(body), len(entries), body + b"IDXT" + places)] + ([labels] if labels else [])


def contents(place: list[int], entries: list[tuple[int, list[int]]], labels: list[str]) -> list[bytes]:
    """A table of contents. ``place`` is the tag of a place, and how many numbers it has if more than one. The numbers of an
    entry are the place, the number of the label, the level, parent, first and last child, as its control byte says."""
    stored, starts = b"", []
    for label in labels:
        starts.append(len(stored))
        stored += number(len(label.encode())) + label.encode()
    each = place[1] if len(place) > 1 else 1
    tags = [(place[0], each, 0x01), (3, 1, 0x02), (4, 1, 0x04), (21, 1, 0x08), (22, 1, 0x10), (23, 1, 0x20)]
    return index(tags, [(f"{i:03X}", control, b"".join(map(number, [*values[:each], starts[values[each]], *values[each + 1:]])))
                        for i, (control, values) in enumerate(entries)], stored)


def page(title: str, body: str, encoding: str = "UTF-8") -> str:
    return (f'<?xml version="1.0" encoding="{encoding}"?><!DOCTYPE html><html xmlns="http://www.w3.org/1999/xhtml"><head>'
            f"<title>{title}</title>"
            '<link href="kindle:flow:0001?mime=text/css" rel="stylesheet" type="text/css"/></head>'
            f'<body aid="0">{body}</body></html>')


#: Per file its skeleton, with ``{}`` where the fragments go, and the fragments. The place of a fragment is counted with the
#: ones before it, so ``{}`` in one of them is where the next one goes.
FILES: list[tuple[str, list[bytes]]] = [
    (page("Drawings", "{}"), [
        '<p>A drawing with a picture, twice: '
        '<img src="kindle:flow:0002?mime=image/svg+xml" id="first"/> and '
        '<img src="kindle:flow:0002?mime=image/svg+xml" id="second"/>.</p>'
        '<p>One without a picture: <img src="kindle:flow:0003?mime=image/svg+xml"/> stays an image. '
        'A picture: <img src="kindle:embed:0001?mime=image/png"/>.</p>'.encode()]),
    (page("Fragments", "<div>{}</div><p>After them.</p>"), [
        "<p id=\"a\">The first – with “more” bytes than characters.</p><section>{}</section>".encode(),
        b'<p>The second is inside <a href="kindle:pos:fid:0001:off:0000000001">the first</a>, which is in '
        b'<a href="kindle:pos:fid:0001:off:0000000000" title="kindle:pos:fid:0004:off:0000000000">this file</a>.</p>{}',
        b"<p>The third.</p>"]),
    (page("Says it is in Windows-1252", "{}", "windows-1252"), ["<p>It is in UTF-8 – as all files.</p>".encode()]),
    (page("Damaged drawing", "{}"), [b'<p>Before <img src="kindle:flow:0004?mime=image/svg+xml"/> after</p>']),
    (page("Without fragments", ""), []),
    (page("Not well-formed", "{}"), [
        b'<p>A line<br>and a &nbsp; name XML doesn\'t know.<p>Damaged: \xed\xa0\x80 \xe2\x82 \xc0\xaf \xf5 \xe2\x82</p>'
        b'<a id="open"/><table><tr><td>cell</td></tr></table>'
        b'<p>In HTML: <img src="kindle:flow:0002?mime=image/svg+xml"/></p>']),
    (page("Well-formed, after one that isn't", "{}"), [
        b'<p>An anchor<a id="closed"/> closed in XML, open in HTML.</p><p>A <div>block</div> in a paragraph.</p>']),
]
FLOWS = [
    b"p { margin: 0 }",
    b'<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 9 9">'
    b'<title>Cover</title><image width="9" height="9" xlink:href="kindle:embed:0001?mime=image/png"/><text>Drawn text</text></svg>',
    b'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 9 9"><text>Never shown as text</text><path d="M0 0"/></svg>',
    b'<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><text>Drawn</text>'
    b'<image xlink:href="kindle:embed:0001?mime=image/png"/><broken></svg>',
]


def kf8() -> bytes:
    text, skeletons, fragments = b"", [], []
    for i, (skeleton, parts) in enumerate(FILES):
        start, file, stored, places = len(text), skeleton.encode(), b"", []
        for part in parts:
            at = file.index(b"{}")
            file = file[:at] + part + file[at + 2:]
            places.append((at, len(part.replace(b"{}", b""))))
            stored += part.replace(b"{}", b"")
        bare = skeleton.replace("{}", "").encode()
        # The first one says how many bytes of numbers follow instead of how many numbers.
        count, control = number(len(parts)), 0x0A if i else 0x0B
        numbers = (count * 2 if i else number(2) + count * 2) + (number(start) + number(len(bare))) * 2
        skeletons.append((f"SKEL{i:010d}", control, numbers))
        offset = 0
        for at, length in places:
            fragments.append((f"{start + at:010d}", 0x0F,
                              number(0) + number(i) + number(len(fragments)) + number(offset) + number(length)))
            offset += length
        text += bare + stored
    ends = [0, len(text)]
    for flow in FLOWS:
        text += flow
        ends.append(len(text))
    # The first record ends inside the three bytes of a dash, so that the next bytes are repeated after it.
    cut = text.index("–".encode()) + 1
    pieces = [text[:cut], text[cut:]]
    records = [pieces[0] + trailing(pieces[1], 2), pieces[1] + trailing(b"", 0)]
    skel = index([(1, 1, 0x03), (6, 2, 0x0C)], skeletons)
    label = b"P-//*[@aid='0']"
    frag = index([(2, 1, 1), (3, 1, 2), (4, 1, 4), (6, 2, 8)], fragments, number(len(label)) + label)
    fdst = struct.pack(">4sLL", b"FDST", 12, len(ends) - 1) + b"".join(struct.pack(">LL", *pair) for pair in zip(ends, ends[1:]))
    # Fragment 6 has an anchor after the place that is meant. The entry after it is on another level, and before it in the text.
    ncx = contents([6, 2], [(0x07, [0, 0, 0, 0]), (0x37, [6, 1, 1, 0, 2, 2]), (0x0F, [1, 1, 2, 1, 1])],
                   ["Drawings", "Not well-formed", "Fragments"])
    first = 1 + len(records)
    at_frag, at_fdst = first + len(skel), first + len(skel) + len(frag)
    header = header_record(title="Edge cases KF8", compression=1, text_length=len(text), text_records=len(records),
                           encoding=65001, version=8,
                           fields={108: at_fdst + 1, 192: at_fdst, 196: len(ends) - 1, 240: 0b11, 244: at_fdst + 2, 248: at_frag, 252: first})
    return palm_database("Edge_cases_KF8", [header, *records, *skel, *frag, fdst, PNG, *ncx])


if __name__ == "__main__":
    if len(sys.argv) > 1:  # a folder for what libmobi can read
        Path(sys.argv[1], "edge-cases-mobi6.mobi").write_bytes(mobi6(compressed=False))
        Path(sys.argv[1], "edge-cases-kf8.azw3").write_bytes(kf8())
        sys.exit()
    for name, book in {"edge-cases-mobi6.mobi": mobi6(), "edge-cases-mobi6-valid.mobi": mobi6(compressed=False, valid=True),
                       "edge-cases-kf8.azw3": kf8()}.items():
        (BOOKS / name).write_bytes(book)
        print(f"{BOOKS / name}: {len(book)} bytes")
