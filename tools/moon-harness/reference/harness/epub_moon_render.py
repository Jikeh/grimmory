"""Comparison ``epub-moon-render``: readsync's Moon+ split map and rendered text (``cfi_bridge/lib/moon_split.js``,
``moon_render.js``) against the Java library run with readsync's rules (``MoonRender.Rules.READSYNC``).

Per corpus EPUB, per spine file: readsync's split map (``describe_moon_split_map``), then for every chunk and every
render mode in ``MODES`` (the chunk's ``[n/N]`` options as readsync's progress path sets them): the rendered text's
length and digest (SHA-256 of its UTF-16LE code units), the rendered offsets of sampled plain offsets and the plain
offsets of sampled rendered offsets (``samples``: both sides use this rule). A spine file whose content can't be read
or split is ``{"spine": i, "error": ...}``; a book whose structure can't be parsed is ``{"error": ...}``.

Lengths and offsets are UTF-16 code units, as the bridge and Java count them. The chunk is cut out by those units too
(``utf16_slice``); readsync's connector slices with Python indices, which drifts after an astral character, so this
compares the rendering, not that slip.
"""

from __future__ import annotations

import hashlib
from collections.abc import Iterator
from typing import Any

from readsync.connectors.grimmory.cfi_bridge_client import CfiBridgeError
from readsync.connectors.grimmory.epub_content import EpubContentError

from harness.epub_books import book_cases, book_id, run_with_env
from harness.inputs import Case, Roots, error
from harness.readsync_env import ReadsyncEnv

NAME = "epub-moon-render"

#: Render modes compared, by name.
MODES: dict[str, dict[str, bool]] = {
    "trim": {"trimBlankSpace": True, "indentParagraph": False},
    "trim-indent": {"trimBlankSpace": True, "indentParagraph": True},
    "notrim": {"trimBlankSpace": False, "indentParagraph": False},
    "notrim-indent": {"trimBlankSpace": False, "indentParagraph": True},
}

SAMPLES = 16


def cases(roots: Roots) -> Iterator[Case]:
    return book_cases(roots)


def samples(length: int) -> list[int]:
    """Offsets to map in a range of ``length``: its ends, their neighbours, sixteenths, and one past the end."""
    picked = {0, 1, length - 1, length, length + 5, *(i * length // SAMPLES for i in range(1, SAMPLES))}
    return sorted(offset for offset in picked if offset >= 0)


def utf16_slice(text: str, start: int, end: int) -> str:
    """``text[start:end]`` in UTF-16 code units."""
    units = text.encode("utf-16-le", "surrogatepass")
    return units[2 * start:2 * end].decode("utf-16-le", "surrogatepass")


def digest(text: str) -> str:
    return hashlib.sha256(text.encode("utf-16-le", "surrogatepass")).hexdigest()


async def render_chunk(env: ReadsyncEnv, chunk_html: str, plain: int, options: dict[str, Any]) -> dict[str, Any]:
    rendered = await env.bridge.describe_moon_render_offsets(chunk_html, samples(plain), options, include_text=True)
    length = rendered["moonTextLength"]
    back = await env.bridge.describe_moon_source_offsets(chunk_html, samples(length), options)
    return {
        "length": length,
        "sha256": digest(rendered["text"]),
        "moonOffsets": rendered["moonOffsets"],
        "sourceOffsets": back["sourceOffsets"],
    }


async def spine_file(env: ReadsyncEnv, book: str, spine: int) -> dict[str, Any]:
    try:
        html = await env.epub.get_spine_content(book, spine)
        split = await env.bridge.describe_moon_split_map(html)
    except (EpubContentError, CfiBridgeError) as exc:
        return {"spine": spine, **error(exc)}
    split = {key: value for key, value in split.items() if key != "id"}  # the bridge echoes its request id
    count = len(split["chunks"])
    chunks = []
    for chunk in split["chunks"]:
        index = chunk["subIndex"]
        chunk_html = utf16_slice(html, chunk["rawStart"], chunk["rawEnd"])
        plain = chunk["renderedEnd"] - chunk["renderedStart"]
        modes = {}
        for name, mode in MODES.items():
            options = {**mode, "isFinalChunk": index == count - 1, "partIndex": index + 1, "partCount": count}
            modes[name] = await render_chunk(env, chunk_html, plain, options)
        chunks.append({"subIndex": index, "modes": modes})
    return {"spine": spine, "split": split, "chunks": chunks}


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    book = book_id(case_input)

    async def body(env: ReadsyncEnv) -> dict[str, Any]:
        length = await env.epub.get_spine_length(book)
        return {"files": [await spine_file(env, book, spine) for spine in range(length)]}

    return run_with_env(roots, body)
