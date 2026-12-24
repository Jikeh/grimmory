"""Comparison ``epub-po-push``: the ``.po`` readsync writes for a place in Grimmory's reader
(``interops/moon_grimmory_progress.adapt_progress_diff_for_write``) against the one Grimmory pushes.

Per corpus EPUB, per spine file, at ``samples`` of its plain text: the ``.po`` for a page of the reader that ends there,
as readsync sends the phone to a page's end. Grimmory sends it to a page's top, so the Java side gives its ``.po`` for a
page that starts there: the same character. ``po`` is ``null`` where readsync has no exact place and writes a percentage
alone. A spine file whose content can't be read or split is ``{"spine": i, "error": ...}``; a book whose structure can't
be parsed is ``{"error": ...}``.

``DEVICE`` and ``PERCENT`` are given, so only the place is compared. No highlights are given either: both sides render in
the default mode.
"""

from __future__ import annotations

from collections.abc import Iterator
from datetime import UTC, datetime
from typing import Any

from readsync.connectors.grimmory.cfi_bridge_client import CfiBridgeError
from readsync.connectors.grimmory.connector import GrimmoryConnector
from readsync.connectors.grimmory.epub_content import EpubContentError
from readsync.core import diff
from readsync.core.models import BookIdentity, ProgressRecord
from readsync.interops.moon_grimmory_progress import adapt_progress_diff_for_write

from harness.epub_books import book_cases, book_id, run_with_env
from harness.inputs import Case, Roots, error
from harness.readsync_env import ReadsyncEnv

NAME = "epub-po-push"

DEVICE = "1738611943423"
#: One that readsync rounds and Moon+ cuts off to the same text.
PERCENT = 12.34
PARTS = 6


class LatestPo:
    """Moon+'s side, as far as readsync asks it when the book has no ``.po`` of its own."""

    async def get_latest_po_device_id(self) -> str:
        return DEVICE


def cases(roots: Roots) -> Iterator[Case]:
    return book_cases(roots)


def samples(length: int) -> list[int]:
    """The ends of a text of ``length`` and its sixths."""
    return sorted({i * length // PARTS for i in range(PARTS + 1)})


def grimmory(env: ReadsyncEnv) -> GrimmoryConnector:
    """readsync's connector on the corpus; without its constructor, which wants a server and a login."""
    connector = GrimmoryConnector.__new__(GrimmoryConnector)
    connector._client = env.client  # type: ignore[assignment]
    connector._epub_content = env.epub
    connector._cfi_bridge = env.bridge
    connector._epub_ncx = None
    connector._moon_split_maps = {}
    return connector


async def pushed(connector: GrimmoryConnector, book: str, cfi: str) -> str | None:
    record = ProgressRecord(
        percent=PERCENT, updated_at=datetime.now(UTC), source_connector="g", source_connector_type="grimmory",
        raw={"epubProgress": {"cfi": cfi}},
    )
    result = await adapt_progress_diff_for_write(
        source_connector_type="grimmory",
        source_connector=connector,
        source_book=BookIdentity(connector_name="g", connector_type="grimmory", native_id=book),
        source_record=record,
        target_connector_type="gdrive_moon",
        target_connector=LatestPo(),
        target_record=None,
        diff_result=diff.ProgressDiffResult(diff.Action.UPDATE, record, []),
        exact_reverse_progress=True,
    )
    return result.record_to_write.position if result.record_to_write else None


async def spine_file(env: ReadsyncEnv, connector: GrimmoryConnector, book: str, spine: int) -> dict[str, Any]:
    try:
        html = await connector.get_epub_spine_content(book, spine)
        length = (await connector.get_epub_moon_split_map(book, spine))["renderedLength"]
    except (EpubContentError, CfiBridgeError) as exc:
        return {"spine": spine, **error(exc)}
    places = []
    for offset in samples(length):
        try:
            cfi = await (env.bridge.generate_range_cfi(html, spine, 0, offset) if offset
                         else env.bridge.generate_point_cfi(html, spine, 0))
        except CfiBridgeError:
            places.append({"offset": offset, "po": None})  # a file without text
            continue
        places.append({"offset": offset, "po": await pushed(connector, book, cfi)})
    return {"spine": spine, "length": length, "places": places}


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    book = book_id(case_input)

    async def body(env: ReadsyncEnv) -> dict[str, Any]:
        connector = grimmory(env)
        length = await env.epub.get_spine_length(book)
        return {"files": [await spine_file(env, connector, book, spine) for spine in range(length)]}

    return run_with_env(roots, body)
