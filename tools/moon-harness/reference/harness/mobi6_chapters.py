"""Comparison ``mobi6-chapters``: where the chapters of a MOBI6 book start in Grimmory's reader.

readsync's whole way from a Moon+ chapter to a CFI: ``mobi6_chapter_fileposes`` for the place in the book's text, and the
bridge's ``generateMobiCfi`` for the CFI, which ``mobi6_chapters.mjs`` follows to its text. readsync only resolves
plain MOBI6 books with a table of contents; for others both sides give an error.
"""

from __future__ import annotations

import json
import os
import struct
import subprocess
from collections.abc import Iterator
from pathlib import Path
from typing import Any

from readsync.interops.moon_mobi_util import MobiFormatError, mobi6_chapter_fileposes

from harness import mobi_sections
from harness.epub_books import BRIDGE
from harness.inputs import Case, Roots, error, read_bytes

NAME = "mobi6-chapters"

SCRIPT = Path(__file__).with_name("mobi6_chapters.mjs")
#: Chapters whose text is looked up, spread evenly over the book: each takes readsync another reading of the whole book.
SAMPLES = 12


def cases(roots: Roots) -> Iterator[Case]:
    return mobi_sections.cases(roots)


def samples(places: list[int]) -> list[int]:
    """At most ``SAMPLES`` of the places in the order of the text, with the first and the last."""
    if len(places) <= SAMPLES:
        return places
    return [places[i * (len(places) - 1) // (SAMPLES - 1)] for i in range(SAMPLES)]


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    """``order``: the chapters' places as readsync numbers them. ``chapters``: the sampled ones, with where they lead."""
    try:
        order = mobi6_chapter_fileposes(read_bytes(case_input, roots))
    except (MobiFormatError, struct.error, IndexError, UnicodeError) as exc:  # what readsync's own caller catches
        return error(exc)
    if order is None:
        return error(ValueError("readsync has no chapters for this book"))
    sampled = samples(sorted({place for place in order if place is not None}))
    # If the script fails, that is a harness bug, not an output.
    result = subprocess.run(
        ["node", str(SCRIPT), str(roots.resolve(case_input["file"]))],
        input=json.dumps(sampled), stdout=subprocess.PIPE, text=True, encoding="utf-8", check=True,
        env={**os.environ, "READSYNC_CFI_BRIDGE": str(BRIDGE)},
    )
    found = json.loads(result.stdout)
    if isinstance(found, dict):
        return found
    return {"order": order, "chapters": [{"filepos": place, **each} for place, each in zip(sampled, found, strict=True)]}
