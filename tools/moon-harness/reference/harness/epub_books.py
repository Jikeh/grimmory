"""Shared plumbing for the comparisons that read corpus EPUBs through readsync's own content cache and bridge."""

from __future__ import annotations

import asyncio
import json
import os
import subprocess
from collections.abc import Awaitable, Callable, Iterator
from pathlib import Path
from typing import Any, TypeVar

import readsync.connectors.grimmory.cfi_bridge_client as cfi_bridge_client

from harness.inputs import Case, Roots, error, files
from harness.readsync_env import ReadsyncEnv

T = TypeVar("T")

BRIDGE = Path(cfi_bridge_client.__file__).with_name("cfi_bridge")


def book_cases(roots: Roots) -> Iterator[Case]:
    """One case per corpus EPUB: ``{"file": "corpus/<path>"}``."""
    for path in files(roots, "corpus", ".epub"):
        ref = roots.ref("corpus", path)
        yield Case(ref, {"file": ref})


def book_id(case_input: dict[str, Any]) -> str:
    """The fake Grimmory client's book id: the file's path under the corpus."""
    root, _, relative = str(case_input["file"]).partition("/")
    if root != "corpus" or not relative:
        raise ValueError(f"EPUB comparisons read corpus files, got {case_input['file']!r}")
    return relative


def run_with_env(roots: Roots, body: Callable[[ReadsyncEnv], Awaitable[dict[str, Any]]]) -> dict[str, Any]:
    """Runs ``body`` against a fresh ``ReadsyncEnv`` (its own bridge process), closing it afterwards."""

    async def main() -> dict[str, Any]:
        env = ReadsyncEnv(roots.corpus)
        try:
            return await body(env)
        finally:
            await env.aclose()

    try:
        return asyncio.run(main())
    except Exception as exc:  # noqa: BLE001 -- a failure is an output to compare
        return error(exc)


def run_bridge_script(script: Path, htmls: list[str | None]) -> list[Any]:
    """Runs one of the harness's Node scripts, with readsync's bridge and its jsdom, over the given documents."""
    result = subprocess.run(
        ["node", str(script)],
        input=json.dumps(htmls), capture_output=True, text=True, encoding="utf-8", check=True,
        env={**os.environ, "READSYNC_CFI_BRIDGE": str(BRIDGE)},
    )
    return json.loads(result.stdout)


async def or_none(call: Awaitable[T], *errors: type[BaseException]) -> T | None:
    """``await call``, or ``None`` when it raises one of ``errors`` (a per-item failure, not a failed case)."""
    try:
        return await call
    except errors:
        return None
