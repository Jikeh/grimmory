"""Comparison ``epub-cfi``: readsync's CFIs (``cfi_bridge/lib/cfi.js``) against the Java library's, both ways.

Per corpus EPUB: for every spine file, ``cfi_samples.js``'s output (it defines the samples and the shape): point CFIs at
sampled plain-text offsets, range CFIs between neighbouring ones, and the offsets each resolves back to. ``null`` for a
file whose content can't be read. A book whose structure can't be parsed is ``{"error": ...}``.

Both sides count in the tree an HTML parser builds. Grimmory's reader has another tree of many files, which the Java
library uses for real CFIs; that is checked against the reader instead (``tools/reader-cfi``).
"""

from __future__ import annotations

from collections.abc import Iterator
from pathlib import Path
from typing import Any

from readsync.connectors.grimmory.epub_content import EpubContentError

from harness.epub_books import book_cases, book_id, or_none, run_bridge_script, run_with_env
from harness.inputs import Case, Roots
from harness.readsync_env import ReadsyncEnv

NAME = "epub-cfi"

SCRIPT = Path(__file__).with_name("cfi_samples.js")


def cases(roots: Roots) -> Iterator[Case]:
    return book_cases(roots)


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    book = book_id(case_input)

    async def body(env: ReadsyncEnv) -> dict[str, Any]:
        length = await env.epub.get_spine_length(book)
        htmls = [await or_none(env.epub.get_spine_content(book, i), EpubContentError) for i in range(length)]
        return {"files": run_bridge_script(SCRIPT, htmls)}

    return run_with_env(roots, body)
