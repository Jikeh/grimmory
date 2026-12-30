"""Make spare files for Moon+ to upload: `just device make-spares <folder> [count]`.

Grimmory turns one into the position file of each book that is started there, and one into each highlight file that it
makes. Why Moon+ has to upload them, and what to do with them: docs/moon-sync/switches-guide.md, "Spare files". GoogleDriveMoonStore finds them by the names used here.
"""

import datetime as dt
import sys
from pathlib import Path

FOLDER = "Grimmory spares"
PER_FOLDER = 100  # Moon+ lists a folder again before each file that it uploads there, so big folders are slow


def make_spares(target: Path, count: int, batch: str) -> Path:
    """The batch is in every name: Moon+ remembers for some minutes what it uploaded under a name, and would skip it."""
    if count < 1:
        raise ValueError("count must be at least 1")
    if not target.is_absolute():
        raise ValueError("give the folder's full path: `just` runs this in tools/moon-device")
    folder = target / FOLDER
    if folder.exists():
        raise FileExistsError(f"{folder} is there already; choose another folder, or delete it if you uploaded it")
    for number in range(1, count + 1):
        part = folder / f"{batch}-{(number - 1) // PER_FOLDER + 1:02}"
        part.mkdir(parents=True, exist_ok=True)
        # Not empty, as Moon+ doesn't take an empty file for one.
        (part / f"grimmory-spare-{batch}-{number:04}.po").write_text("spare", encoding="utf-8")
    return folder


if __name__ == "__main__":
    made = int(sys.argv[2]) if len(sys.argv) > 2 else 1000
    print(f"{made} spare files in {make_spares(Path(sys.argv[1]).expanduser(), made, f'{dt.datetime.now():%Y%m%d%H%M}')}")
