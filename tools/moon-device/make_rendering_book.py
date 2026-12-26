"""Make `TEST - Rendering rules.epub`: one chapter for each rule of Moon+'s renderer that is new in 11.0 and changes
offsets (docs/moon-sync/moon-format-reference.md, "The renderer").

    uv run python make_rendering_book.py            # writes the book that the backend's tests have

Each chapter has the rule many times, so that a wrong one moves everything after it by 10 characters or more, and then
some pages of numbered words. The number that a page starts with on the phone says which character that is, and the
`.po` which offset Moon+ gives it. The output is always the same, byte for byte.
"""

from __future__ import annotations

import struct
import sys
import zipfile
import zlib
from pathlib import Path

TARGET = Path(__file__).resolve().parents[2] / "backend/src/test/resources/moonsync/device/rendering-rules.epub"
TIMES = 10

CONTAINER = """<?xml version="1.0"?>
<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""


class Words:
    """Numbered words, no two the same."""

    def __init__(self) -> None:
        self.count = 0

    def next(self, count: int) -> str:
        words = [f"w{n}" for n in range(self.count + 1, self.count + count + 1)]
        self.count += count
        return " ".join(words)

    def pages(self) -> str:
        return "\n".join(f"<p>{self.next(60)}</p>" for _ in range(20))


def png(width: int, height: int) -> bytes:
    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    rows = b"".join(b"\0" + b"\x80" * width for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 0, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


def page(title: str, body: str) -> str:
    return f"""<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>{title}</title><link rel="stylesheet" type="text/css" href="main.css"/></head>
<body><h2>{title}</h2>
{body}
</body></html>
"""


def chapters(words: Words) -> dict[str, str]:
    """By title. 10.8 centred a title page, so it ended the line there; missed the `@import`, so its spans stayed in the
    line; and went by a picture's own width, so each had a line to itself."""
    def repeat(markup: str) -> str:
        return "\n".join(markup.format(a=words.next(2), b=words.next(2), c=words.next(2)) for _ in range(TIMES))

    title_page = repeat('<div>{a}<section epub:type="titlepage" style="color: gray">{b}</section>{c}</div>') + words.pages()
    imported = repeat("<p>{a}<span>{b}</span>{c}</p>") + words.pages()
    percent = repeat('<p>{a}<img src="wide.png" alt="" width="5%" class="styled"/>{b}</p>')
    em = repeat('<p>{a}<img src="wide.png" alt="" width="2em" class="styled"/>{b}</p>')
    height = repeat('<p>{a}<img src="wide.png" alt="" height="12pt" class="styled"/>{b}</p>')
    return {"Title page": title_page, "Imported styles": imported, "Width in percent": percent + words.pages(),
            "Width in em": em + words.pages(), "Height in pt": height + words.pages()}


def build(target: Path) -> None:
    titles = chapters(Words())
    names = [f"chapter{i}.xhtml" for i in range(1, len(titles) + 1)]
    manifest = "\n".join(f'<item id="c{i}" href="{name}" media-type="application/xhtml+xml"/>' for i, name in enumerate(names))
    spine = "\n".join(f'<itemref idref="c{i}"/>' for i in range(len(names)))
    points = "\n".join(f'<navPoint id="n{i}" playOrder="{i + 1}"><navLabel><text>{title}</text></navLabel><content src="{name}"/></navPoint>'
                       for i, (title, name) in enumerate(zip(titles, names)))
    files: dict[str, str | bytes] = {
        "mimetype": "application/epub+zip",
        "META-INF/container.xml": CONTAINER,
        "OEBPS/content.opf": f"""<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>TEST - Rendering rules</dc:title><dc:language>en</dc:language>
<dc:identifier id="id">grimmory-rendering-rules</dc:identifier></metadata>
<manifest>
<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
<item id="main" href="main.css" media-type="text/css"/>
<item id="base" href="base.css" media-type="text/css"/>
<item id="wide" href="wide.png" media-type="image/png"/>
{manifest}
</manifest>
<spine toc="ncx">
{spine}
</spine>
</package>
""",
        "OEBPS/toc.ncx": f"""<?xml version="1.0"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
<head/><docTitle><text>TEST - Rendering rules</text></docTitle>
<navMap>
{points}
</navMap>
</ncx>
""",
        "OEBPS/main.css": "@import url(base.css);\n.styled { margin: 0 }\n",
        "OEBPS/base.css": "span { display: block }\n",
        "OEBPS/wide.png": png(1200, 40),
        **{f"OEBPS/{name}": page(title, body) for name, (title, body) in zip(names, titles.items())},
    }
    with zipfile.ZipFile(target, "w") as book:
        for name, content in files.items():
            entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_STORED if name == "mimetype" else zipfile.ZIP_DEFLATED
            book.writestr(entry, content)


if __name__ == "__main__":
    build(Path(sys.argv[1]) if len(sys.argv) > 1 else TARGET)
