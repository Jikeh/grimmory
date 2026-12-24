"""Comparison ``mobi-sections``: the sections Grimmory's reader makes of a MOBI-family book.

The one comparison whose reference isn't readsync: it runs Grimmory's own copy of foliate (``mobi.js``, mounted at
``GRIMMORY_FOLIATE``) in Node, on readsync's jsdom. ``foliate_mobi.mjs`` defines the output. readsync has the same file
vendored for its MOBI CFIs, but it could fall behind the one the reader runs.
"""

from __future__ import annotations

import json
import os
import subprocess
from collections.abc import Iterator
from pathlib import Path
from typing import Any

from harness.epub_books import BRIDGE
from harness.inputs import Case, Roots, files

NAME = "mobi-sections"

SCRIPT = Path(__file__).with_name("foliate_mobi.mjs")
#: The MOBI types Grimmory knows.
SUFFIXES = (".mobi", ".azw", ".azw3")


def cases(roots: Roots) -> Iterator[Case]:
    for suffix in SUFFIXES:
        for path in files(roots, "corpus", suffix):
            ref = roots.ref("corpus", path)
            yield Case(ref, {"file": ref})


def run(case_input: dict[str, Any], roots: Roots) -> dict[str, Any]:
    # The script writes a book's or section's failure itself; if it fails, that is a harness bug, not an output.
    result = subprocess.run(
        ["node", str(SCRIPT), str(roots.resolve(case_input["file"]))],
        stdout=subprocess.PIPE, text=True, encoding="utf-8", check=True,
        env={**os.environ, "READSYNC_CFI_BRIDGE": str(BRIDGE)},
    )
    return json.loads(result.stdout)
