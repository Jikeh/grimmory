"""Comparison ``pdf-po-push``: Moon+'s position in a PDF, brought to Grimmory and sent back from there
(``GrimmoryConnector.write_progress``, then ``interops/moon_grimmory_progress.adapt_progress_diff_for_write``).

Cases are every ``.po`` a phone wrote in a PDF (device fixtures), and in made-up PDFs of ``LENGTHS`` pages the first page,
the last one and those in between at sixths, as Moon+ writes them. ``page`` and ``percent`` are those of the ``.po`` that is
sent; ``grimmoryPage`` is the page that Grimmory was given on the way.
"""

from __future__ import annotations

import asyncio
import json
from collections.abc import Iterator
from datetime import UTC, datetime
from typing import Any

from readsync.connectors.gdrive_moon.po_parser import parse_po
from readsync.connectors.grimmory.connector import GrimmoryConnector
from readsync.core import diff
from readsync.core.models import BookIdentity, ProgressRecord
from readsync.interops.moon_grimmory_progress import adapt_progress_diff_for_write

from harness.inputs import Case, Roots, files

NAME = "pdf-po-push"

DEVICE = "1738611943423"
LENGTHS = [1, 10, 338, 1200]
PARTS = 6


class LatestPo:
    """Moon+'s side, as far as readsync asks it when the book has no ``.po`` of its own."""

    async def get_latest_po_device_id(self) -> str:
        return DEVICE


def cases(roots: Roots) -> Iterator[Case]:
    for path in files(roots, "samples", ".json"):
        ref = roots.ref("samples", path)
        captures = json.loads(path.read_text(encoding="utf-8")).get("captures") if ref.startswith("samples/device/") else None
        positions = [c for c in captures or [] if c.get("kind") == "po" and c.get("parsed", {}).get("format") == "pdf"]
        # The page that is 100% is the last one.
        pages = next((c["parsed"]["page"] + 1 for c in positions if c["parsed"]["percent"] == "100"), None)
        for capture in positions if pages else []:
            yield Case(f"{ref}#{capture['id']}", {"text": capture["raw"], "pages": pages})
    for pages in LENGTHS:
        for page in sorted({i * (pages - 1) // PARTS for i in range(PARTS + 1)}):
            yield Case(f"{pages} pages, {page}", {"text": f"{DEVICE}*{page}:{moon_percent(page, pages)}%", "pages": pages})


def moon_percent(page: int, pages: int) -> str:
    """As Moon+ cuts it (``T.getPercentStr``)."""
    tenths = (page + 1) * 1000 // pages
    return "100" if tenths == 1000 else f"{tenths // 10}.{tenths % 10}"


async def to_grimmory(record: ProgressRecord) -> dict[str, Any]:
    """The progress that readsync writes, as Grimmory gives it back."""
    connector = GrimmoryConnector.__new__(GrimmoryConnector)  # without its constructor, which wants a server and a login
    connector._percent_scale = "0_100"
    written: dict[str, Any] = {}

    async def put(_: BookIdentity, body: dict[str, Any]) -> None:
        written.update(body)

    connector._put_progress = put  # type: ignore[method-assign]
    await connector.write_progress(BookIdentity(connector_name="g", connector_type="grimmory", native_id="1"), record)
    return written


async def there_and_back(po: str) -> dict[str, Any]:
    now = datetime.now(UTC)
    raw = await to_grimmory(ProgressRecord(percent=parse_po(po).percent, position=po, position_origin="gdrive_moon", updated_at=now,
                                           source_connector="m", source_connector_type="gdrive_moon"))
    record = ProgressRecord(percent=raw["pdfProgress"]["percentage"], updated_at=now, source_connector="g",
                            source_connector_type="grimmory", raw=raw)
    result = await adapt_progress_diff_for_write(
        source_connector_type="grimmory",
        source_connector=None,  # type: ignore[arg-type]  # only asked about EPUBs
        source_book=BookIdentity(connector_name="g", connector_type="grimmory", native_id="1"),
        source_record=record,
        target_connector_type="gdrive_moon",
        target_connector=LatestPo(),
        target_record=None,
        diff_result=diff.ProgressDiffResult(diff.Action.UPDATE, record, []),
        exact_reverse_progress=True,
    )
    sent = parse_po(result.record_to_write.position)
    return {"device": sent.device_id, "page": sent.page, "percent": sent.percent, "grimmoryPage": raw["pdfProgress"]["page"]}


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    return asyncio.run(there_and_back(case_input["text"]))
