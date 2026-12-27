"""Comparison ``epub-highlights``: the CFI range that readsync gives a highlight of Moon+'s
(``interops/epub_cfi_util.resolve_moon_coordinates_to_grimmory_cfi``) against Grimmory's. Notes have no part in it.

Per corpus EPUB, per spine file, at ``samples`` of its plain text: a passage, brought to Moon+'s coordinates by each side
itself, as they don't count the same there (see ``epub-po-push``), and from there back to a CFI. ``cfi`` is ``null`` where
readsync can't give the passage a place in Moon+, or not get it back. A spine file whose content can't be read or split is
``{"spine": i, "error": ...}``; a book whose structure can't be parsed is ``{"error": ...}``.
"""

from __future__ import annotations

from collections.abc import Iterator
from typing import Any

from readsync.connectors.grimmory.cfi_bridge_client import CfiBridgeError
from readsync.connectors.grimmory.connector import GrimmoryConnector
from readsync.connectors.grimmory.epub_content import EpubContentError
from readsync.core.models import BookIdentity
from readsync.interops.epub_cfi_util import (
    resolve_grimmory_cfi_to_moon_coordinates,
    resolve_moon_coordinates_to_grimmory_cfi,
)
from readsync.interops.moon_render_mode import DEFAULT_RENDER_MODE

from harness.epub_books import book_cases, book_id, run_with_env
from harness.epub_po_push import grimmory
from harness.inputs import Case, Roots, error
from harness.readsync_env import ReadsyncEnv

NAME = "epub-highlights"

PARTS = 12
#: In characters: about a line of a book.
LONGEST = 60


def cases(roots: Roots) -> Iterator[Case]:
    return book_cases(roots)


def samples(length: int) -> list[tuple[int, int]]:
    """Where a passage starts and ends (the offset after it) at every twelfth of a text of ``length``."""
    starts = sorted({i * length // PARTS for i in range(PARTS)})
    return [(start, min(start + LONGEST, length)) for start in starts if start < length]


async def there_and_back(connector: GrimmoryConnector, book: str, cfi: str) -> str | None:
    identity = BookIdentity(connector_name="g", connector_type="grimmory", native_id=book)
    in_moon = await resolve_grimmory_cfi_to_moon_coordinates(connector, identity, cfi, DEFAULT_RENDER_MODE)
    if in_moon is None:
        return None
    return await resolve_moon_coordinates_to_grimmory_cfi(connector, identity, *in_moon, DEFAULT_RENDER_MODE)


async def spine_file(env: ReadsyncEnv, connector: GrimmoryConnector, book: str, spine: int) -> dict[str, Any]:
    try:
        html = await connector.get_epub_spine_content(book, spine)
        length = (await connector.get_epub_moon_split_map(book, spine))["renderedLength"]
    except (EpubContentError, CfiBridgeError) as exc:
        return {"spine": spine, **error(exc)}
    highlights = []
    for start, end in samples(length):
        cfi = await env.bridge.generate_range_cfi(html, spine, start, end)
        highlights.append({"offset": start, "end": end, "cfi": await there_and_back(connector, book, cfi)})
    return {"spine": spine, "length": length, "highlights": highlights}


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    book = book_id(case_input)

    async def body(env: ReadsyncEnv) -> dict[str, Any]:
        connector = grimmory(env)
        length = await env.epub.get_spine_length(book)
        return {"files": [await spine_file(env, connector, book, spine) for spine in range(length)]}

    return run_with_env(roots, body)
