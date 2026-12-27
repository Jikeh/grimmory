"""Comparison ``epub-an-push``: what readsync adds to Moon+'s ``.an`` for a highlight of Grimmory's
(``interops/moon_grimmory_annotations.adapt_annotation_records_for_moon_write``, then
``GDriveMoonConnector.write_annotations``) against what Grimmory adds.

Per corpus EPUB, per spine file, the passages of ``epub-highlights``: each is highlighted in Grimmory and written into ``AN``,
a file with one highlight. ``record`` has the lines of the new record but for its last four, the text and the style; it is
``null`` where readsync has no place for the passage and leaves the highlight out. ``kept`` says whether the rest of the file
came out as it was. A spine file whose content can't be read or split is ``{"spine": i, "error": ...}``; a book whose
structure can't be parsed is ``{"error": ...}``.

readsync writes no notes. The text is whatever Grimmory has, so ``TEXT`` stands for it, and it isn't compared.
"""

from __future__ import annotations

import zlib
from collections.abc import Iterator
from datetime import UTC, datetime
from types import SimpleNamespace
from typing import Any

from readsync.connectors.gdrive_moon.connector import GDriveMoonConnector
from readsync.connectors.grimmory.cfi_bridge_client import CfiBridgeError
from readsync.connectors.grimmory.connector import GrimmoryConnector
from readsync.connectors.grimmory.epub_content import EpubContentError
from readsync.core.models import AnnotationRecord, BookIdentity
from readsync.interops.moon_grimmory_annotations import adapt_annotation_records_for_moon_write

from harness.epub_books import book_cases, book_id, run_with_env
from harness.epub_highlights import samples
from harness.epub_po_push import grimmory
from harness.inputs import Case, Roots, error
from harness.readsync_env import ReadsyncEnv

NAME = "epub-an-push"

#: Moon+'s highlight in it is in a chapter that no book has.
AN = "\n".join((
    "1000", "indent:true", "trim:true",
    "#", "7", "A Book", "/sdcard/Books/a.epub", "/sdcard/books/a.epub", "99999", "0", "1", "4", "1996532479", "1700000000000", "", "", "Moon", "0", "0", "0",
))
COLOR = "#FACC15"
CHANGED = datetime(2026, 12, 24, 10, 0, tzinfo=UTC)
TEXT = "a passage"

MOON = BookIdentity(connector_name="m", connector_type="gdrive_moon", native_id="a.epub")


class MoonFolder(GDriveMoonConnector):
    """readsync's connector on one ``.an`` in memory; without its constructor, which wants Google's credentials."""

    def __init__(self) -> None:
        self.content = zlib.compress(AN.encode("utf-8"))
        self._drive = self  # type: ignore[assignment]
        self._log = SimpleNamespace(warning=lambda *_, **__: None, info=lambda *_, **__: None)  # type: ignore[assignment]
        self._content_cache = {}

    async def _get_file(self, native_id: str, ext: str) -> Any:
        return SimpleNamespace(id=native_id, name=f"{native_id}.{ext}")

    async def _get_content(self, file_id: str) -> bytes:
        return self.content

    async def upload(self, file_id: str, content: bytes) -> None:
        self.content = content


def cases(roots: Roots) -> Iterator[Case]:
    return book_cases(roots)


async def written(record: AnnotationRecord) -> tuple[list[str], bool]:
    folder = MoonFolder()
    await folder.write_annotations(MOON, [record])
    text = zlib.decompress(folder.content).decode("utf-8")
    return text.removeprefix(AN + "\n#\n").split("\n")[:12], text.startswith(AN + "\n#\n")


async def spine_file(env: ReadsyncEnv, connector: GrimmoryConnector, book: str, spine: int) -> dict[str, Any]:
    try:
        html = await connector.get_epub_spine_content(book, spine)
        length = (await connector.get_epub_moon_split_map(book, spine))["renderedLength"]
    except (EpubContentError, CfiBridgeError) as exc:
        return {"spine": spine, **error(exc)}
    passages = samples(length)
    records = [
        AnnotationRecord(
            identity_key=str(i), text=TEXT, color=COLOR, created_at=CHANGED, updated_at=CHANGED, source_connector="g",
            source_connector_type="grimmory", raw={"cfi": await env.bridge.generate_range_cfi(html, spine, start, end)},
        )
        for i, (start, end) in enumerate(passages)
    ]
    placed = {record.identity_key: record for record in await adapt_annotation_records_for_moon_write(
        source_connector_type="grimmory",
        source_connector=connector,
        source_book=BookIdentity(connector_name="g", connector_type="grimmory", native_id=book),
        target_connector_type="gdrive_moon",
        target_connector=None,
        target_book=None,
        records=records,
    )}
    highlights = []
    for i, (start, end) in enumerate(passages):
        lines, kept = await written(placed[str(i)]) if str(i) in placed else (None, True)
        highlights.append({"offset": start, "end": end, "record": lines, "kept": kept})
    return {"spine": spine, "length": length, "highlights": highlights}


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    book = book_id(case_input)

    async def body(env: ReadsyncEnv) -> dict[str, Any]:
        connector = grimmory(env)
        length = await env.epub.get_spine_length(book)
        return {"files": [await spine_file(env, connector, book, spine) for spine in range(length)]}

    return run_with_env(roots, body)
