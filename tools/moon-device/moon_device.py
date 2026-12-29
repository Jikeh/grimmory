"""Drive Moon+ Reader on a real Android device for Grimmory's Moon+ sync device checks.

Connects through adb (wireless debugging) and uiautomator2. Moon+ is a third-party app: we only
observe and operate its UI and app lifecycle, we never modify it.

Safety: Moon+ on the phone uploads to the real Drive sync folder, so every action and every Drive
fetch only touches books listed in test_books.txt, or in the list of copies that MOON_TEST_BOOKS
names for one run (see require_test_book), and in-reader actions also check that the reader in front
is the one `open` started for that book (see require_reader).

Every command prints one JSON object ({"ok": ..., "steps": [...captures...], ...}) and exits 0 on
success, 1 on failure (with "error" and a "failure_capture" path). See README.md for the full
interface; command names follow the Moon+ emulator actions (ticket 09) so ticket 15 can wrap them.

    smoke | dump [name] | ui [name] | position
    open <book> | close | force-stop | restart <book>
    read-to <book> <chapter title> [pages] [page of a PDF's chapter]
    turn <book> [pages] [next|prev]
    select <book> <x1> <y1> <x2> <y2>
    add-highlight <book> <x1> <y1> <x2> <y2> [note]
    edit-note <book> <x> <y> <note>
    delete-highlight <book> <x> <y> trash|note-popup
    delete-listed <book> <text>
    add-bookmark <book> [name]
    sync-up <book> | sync-down <book> normal|forced
    prompt <book> [timeout] | answer-prompt <book> ok|cancel [timeout]
    pause <book> | resume <book>
    fetch <book>

`serve-for <program> [args]` runs these commands for the backend's tests in Docker while that program runs, see serve().
"""

from __future__ import annotations

import datetime as dt
import hmac
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
import zlib
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
ADB = HERE / ".tools" / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
CAPTURES = HERE / "captures"
STATE_FILE = CAPTURES / "reader-state.json"
STYLE_FILE = CAPTURES / "highlight-style.json"
STYLE_VALID_FOR = 3600  # seconds; the user can change it on the phone
# Another list for one run, of copies made for it: see README.md, "Random places on the phone".
TEST_BOOKS_FILE = Path(os.environ.get("MOON_TEST_BOOKS") or HERE / "test_books.txt")
TEST_BOOK_PREFIX = "TEST - "
ENV_FILE = HERE / ".env"
MOON_PACKAGE = "com.flyersoft.moonreaderp"
READER = f"{MOON_PACKAGE}/.ActivityTxt"
MAIN_ACTIVITY = "com.flyersoft.moonreaderp.ActivityMain"
PHONE_TEST_DIR = "/storage/emulated/0/Books/MoonReader/TEST"
# Where Moon+ puts what it downloads from a catalog.
PHONE_DOWNLOAD_DIR = "/storage/emulated/0/eBooks/MoonReader"
MIME_TYPES = {
    ".epub": "application/epub+zip",
    ".mobi": "application/x-mobipocket-ebook",
    ".azw": "application/vnd.amazon.ebook",
    ".azw3": "application/vnd.amazon.ebook",
    ".pdf": "application/pdf",
}
ID = MOON_PACKAGE + ":id/"


def load_env() -> None:
    """Load KEY=VALUE lines from the ignored .env file (real environment variables win)."""
    if not ENV_FILE.exists():
        return
    for line in ENV_FILE.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.lstrip().startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            os.environ.setdefault(key.strip(), value.strip())


load_env()

# adbutils (used by uiautomator2) picks up this adb binary instead of looking on PATH.
if ADB.exists():
    os.environ.setdefault("ADBUTILS_ADB_PATH", str(ADB))

import uiautomator2 as u2  # noqa: E402  (must come after ADBUTILS_ADB_PATH is set)

# Reader-bar buttons, counted from the end of the bar (the bar is user-customisable and its icons
# have no ids or labels). The driver long-presses them and only proceeds if Moon+'s own menu titled
# "Sync from cloud" / "Sync to cloud" appears, so a moved button fails instead of pressing something else.
SYNC_DOWN_BUTTON = int(os.environ.get("MOON_SYNC_DOWN_BUTTON", "-3"))
SYNC_UP_BUTTON = int(os.environ.get("MOON_SYNC_UP_BUTTON", "-1"))
PAGE_TURN_TAP = (980, 2275)  # bottom-right, below the last text line: next page (clear of highlights; left of Samsung's edge-panel handle)
MENU_TAP = (540, 1170)  # page centre: toggles Moon+'s top/bottom bars


# --- safety --------------------------------------------------------------------------------------


class DriverError(Exception):
    """A step failed; the command reports it as {"ok": false, "error": ...} with a capture."""


class NotATestBook(DriverError):
    """Raised when an action targets a book that isn't on the test-book allowlist."""


class PhoneLocked(DriverError):
    """Raised when the screen is locked, since UI automation can't unlock it."""


def test_books() -> list[str]:
    lines = TEST_BOOKS_FILE.read_text(encoding="utf-8").splitlines()
    names = [line for line in lines if line.strip() and not line.lstrip().startswith("#")]
    if wrong := [name for name in names if not name.startswith(TEST_BOOK_PREFIX)]:
        raise NotATestBook(f"{TEST_BOOKS_FILE} has names that don't start with {TEST_BOOK_PREFIX!r}: {wrong}")
    return names


def require_test_book(filename: str) -> str:
    """Every action and Drive fetch must call this first: Moon+ on the phone uploads to the real
    sync folder, so touching only allowlisted test books is what keeps real reading data safe."""
    if filename not in test_books():
        raise NotATestBook(f"{filename!r} is not in {TEST_BOOKS_FILE.name}; refusing to touch it")
    return filename


# --- device --------------------------------------------------------------------------------------


@dataclass
class Node:
    cls: str
    rid: str
    text: str
    desc: str
    bounds: tuple[int, int, int, int]
    clickable: bool
    checked: bool = False

    @property
    def center(self) -> tuple[int, int]:
        x1, y1, x2, y2 = self.bounds
        return (x1 + x2) // 2, (y1 + y2) // 2


NODE_RE = re.compile(r"<node [^>]*>")
ATTR_RE = re.compile(r'([\w-]+)="([^"]*)"')


def parse_nodes(xml: str) -> list[Node]:
    nodes = []
    for m in NODE_RE.finditer(xml):
        a = dict(ATTR_RE.findall(m.group(0)))
        b = tuple(map(int, re.findall(r"\d+", a.get("bounds", "[0,0][0,0]"))))
        text = a.get("text", "").replace("&amp;", "&").replace("&quot;", '"').replace("&#10;", "\n")
        nodes.append(Node(a.get("class", ""), a.get("resource-id", ""), text, a.get("content-desc", ""),
                          b, a.get("clickable") == "true", a.get("checked") == "true"))
    return nodes


class Phone:
    """The connected phone. Input goes through `adb shell input` (uiautomator2's click RPC dropped
    connections on Android 17); screenshots, UI dumps and set_text go through uiautomator2."""

    def __init__(self, serial: str | None = None):
        serial = serial or os.environ.get("MOON_DEVICE_SERIAL") or None
        self.d = u2.connect(serial)
        self.steps: list[str] = []

    # adb / input
    def sh(self, *args: str) -> str:
        return self.d.shell([str(a) for a in args]).output

    def tap(self, x: int, y: int) -> None:
        self.sh("input", "tap", x, y)

    def long_press(self, x: int, y: int, ms: int = 1000) -> None:
        self.sh("input", "swipe", x, y, x, y, ms)

    def drag(self, x1: int, y1: int, x2: int, y2: int, ms: int = 800) -> None:
        self.sh("input", "swipe", x1, y1, x2, y2, ms)

    def drag_exactly(self, x1: int, y1: int, x2: int, y2: int) -> None:
        """Lets go exactly at (x2, y2). The last move of a swipe can be some pixels before it, which is a character less in a selection."""
        for action, x, y in (("DOWN", x1, y1), ("MOVE", (x1 + x2) // 2, (y1 + y2) // 2), ("MOVE", x2, y2), ("MOVE", x2, y2), ("UP", x2, y2)):
            self.sh("input", "motionevent", action, x, y)

    def back(self) -> None:
        self.sh("input", "keyevent", "KEYCODE_BACK")

    # observation
    def _retry(self, fn):
        for attempt in range(3):
            try:
                return fn()
            except Exception:  # uiautomator2's RPC occasionally drops; it restarts its server
                if attempt == 2:
                    raise
                time.sleep(1.5)

    def nodes(self) -> list[Node]:
        return parse_nodes(self._retry(self.d.dump_hierarchy))

    def find(self, rid: str | None = None, text: str | None = None, contains: str | None = None,
             nodes: list[Node] | None = None) -> Node | None:
        for n in nodes if nodes is not None else self.nodes():
            if rid and n.rid != (rid if ":" in rid else ID + rid):
                continue
            if text is not None and n.text != text:
                continue
            if contains is not None and contains not in n.text:
                continue
            return n
        return None

    def wait_node(self, timeout: float = 8.0, **kw) -> Node | None:
        deadline = time.monotonic() + timeout
        while True:
            node = self.find(**kw)
            if node is not None or time.monotonic() >= deadline:
                return node
            time.sleep(0.5)

    def tap_node(self, what: str, timeout: float = 8.0, **kw) -> Node:
        """Tap a widget once it has stopped moving (dialogs slide in; tapping mid-animation hits
        whatever ends up under the old coordinates)."""
        n = self.wait_node(timeout, **kw)
        for _ in range(10):
            if n is None:
                break
            time.sleep(0.4)
            again = self.find(**kw)
            if again is not None and again.bounds == n.bounds:
                break
            n = again
        if n is None:
            raise DriverError(f"{what} not found on screen ({kw})")
        self.tap(*n.center)
        return n

    def capture(self, name: str) -> Path:
        """Save a screenshot and the UI hierarchy under captures/<timestamp>-<name>.*"""
        CAPTURES.mkdir(exist_ok=True)
        stem = CAPTURES / f"{dt.datetime.now():%Y%m%d-%H%M%S-%f}"[:-3]
        stem = stem.with_name(f"{stem.name}-{name}")
        self._retry(lambda: self.d.screenshot(str(stem.with_suffix(".png"))))
        stem.with_suffix(".xml").write_text(self._retry(self.d.dump_hierarchy), encoding="utf-8")
        return stem

    def step(self, name: str, settle: float = 1.0) -> None:
        """Let the UI settle, then record a capture for this step."""
        time.sleep(settle)
        self.steps.append(str(self.capture(name)))

    # app state
    def foreground(self) -> str:
        """The resumed activity as "package/.Activity", read from dumpsys: uiautomator2's app_current()
        reports the wrong app on Android 17."""
        for line in self.sh("dumpsys", "activity", "activities").splitlines():
            if "topResumedActivity=" in line:
                for p in line.split():
                    if "/" in p:
                        return p.rstrip("}")
        return ""

    def reader_token(self) -> str | None:
        """Identity of the resumed reader activity instance (its ActivityRecord hash), or None."""
        for line in self.sh("dumpsys", "activity", "activities").splitlines():
            if "topResumedActivity=" in line and READER in line:
                m = re.search(r"ActivityRecord\{(\w+)", line)
                return m.group(1) if m else None
        return None

    def open_readers(self) -> set[str]:
        """The identities (as reader_token) of every reader that is open, also behind other apps."""
        dump = self.sh("dumpsys", "activity", "activities")
        # Behind "source=" is what turned the screen, also hours after it was closed (Android's RotationHistory).
        # One without a task ("t-1") is closed: Android still names it as the one that was paused last.
        return set(re.findall(rf"(?<!source=)ActivityRecord\{{(\w+) \S+ {re.escape(READER)}\b(?! t-1\b)", dump))

    def in_reader(self) -> bool:
        return self.foreground() == READER

    def ensure_awake(self) -> None:
        """Wake the screen; refuse to continue on a locked phone (UI automation needs it unlocked)."""
        self.sh("input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.5)
        if "isKeyguardShowing=true" in self.sh("dumpsys", "window", "policy").replace(" ", ""):
            raise PhoneLocked("the phone is locked; unlock it (and keep it unlocked) for device runs")

    def moon_version(self) -> str | None:
        # Read through adb rather than uiautomator2's app/device info RPCs, which fail on Android 17.
        for line in self.sh("dumpsys", "package", MOON_PACKAGE).splitlines():
            if line.strip().startswith("versionName="):
                return line.strip().split("=", 1)[1]
        return None


def wait_for(predicate, timeout: float = 15.0, interval: float = 0.5) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(interval)
    return False


# --- reader state (which test book the reader in front was opened for) ---------------------------


def save_reader_state(book: str, token: str | None) -> None:
    CAPTURES.mkdir(exist_ok=True)
    STATE_FILE.write_text(json.dumps({"book": book, "token": token}), encoding="utf-8")


def require_reader(p: Phone, book: str) -> None:
    """In-reader actions only run in the reader instance that `open` started for this test book."""
    require_test_book(book)
    p.ensure_awake()
    state = json.loads(STATE_FILE.read_text(encoding="utf-8")) if STATE_FILE.exists() else {}
    token = p.reader_token()
    if token is None:
        raise DriverError("Moon+'s reader is not in front; run `open <book>` first")
    if state.get("book") != book or state.get("token") != token:
        raise DriverError(f"the reader in front was not opened by `open {book!r}`; run `open` first")


def require_no_other_reader(p: Phone) -> None:
    """Never leave a reader that someone else opened, or bring it to the front, be it to open a test book or by stopping
    Moon+: the book in it is the user's, and Moon+ would upload its files, or lose note changes that it hasn't uploaded yet."""
    state = json.loads(STATE_FILE.read_text(encoding="utf-8")) if STATE_FILE.exists() else {}
    ours = {state.get("token")} if state.get("book") in test_books() else set()
    if p.open_readers() - ours:
        raise DriverError("another book is open in Moon+'s reader, maybe behind another app; close it on the phone first")


# --- reader UI helpers ---------------------------------------------------------------------------


def status(p: Phone, nodes: list[Node] | None = None) -> dict:
    """Moon+'s reader status line: "Chapter 2 (1/3)" and "0.7%"."""
    nodes = nodes if nodes is not None else p.nodes()
    middle = p.find(rid="statusMiddle", nodes=nodes)
    right = p.find(rid="statusRight", nodes=nodes)
    result: dict = {"status": middle.text if middle else None, "percent": right.text if right else None}
    m = re.match(r"(.*) \((\d+)/(\d+)\)$", middle.text) if middle else None
    if m:
        result.update(chapter=m.group(1), page=int(m.group(2)), pages=int(m.group(3)))
    return result


def dismiss_popups(p: Phone) -> None:
    """Back out of any selection bar, dialog or dictionary until the plain page shows."""
    for _ in range(4):
        nodes = p.nodes()
        if p.in_reader() and not any(p.find(rid=r, nodes=nodes) for r in ("HighlightBar", "buttonsLay", "noteEt", "bmListView01", "chListView01")) \
                and not p.find(rid="android:id/button1", nodes=nodes) and not p.find(text="Exit", nodes=nodes):
            return
        only_bars = p.in_reader() and p.find(rid="buttonsLay", nodes=nodes) and not any(
            p.find(rid=r, nodes=nodes) for r in ("noteEt", "bmListView01", "chListView01", "android:id/button1"))
        if only_bars:
            p.tap(*MENU_TAP)  # hides them; Back can leave the book instead, right after a jump for one
        else:
            p.back()
        time.sleep(1)
    # In web view mode the bars stay. A tap for the plain page would hit them, or whatever app is behind Moon+ by now.
    raise DriverError("could not get back to the plain page of Moon+'s reader")


def turn_page(p: Phone, x: int) -> None:
    if not p.in_reader():
        raise DriverError("Moon+'s reader is not in front any more")
    p.tap(x, PAGE_TURN_TAP[1])
    time.sleep(0.8)


def show_bars(p: Phone) -> list[Node]:
    nodes = p.nodes()
    if not p.find(rid="buttonsLay", nodes=nodes):
        p.tap(*MENU_TAP)
        if not p.wait_node(5, rid="buttonsLay"):
            raise DriverError("Moon+'s reader bars did not appear")
        nodes = p.nodes()
    return nodes


def open_more_operation(p: Phone, item: str) -> None:
    show_bars(p)
    p.tap_node("reader menu button", rid="menuB")
    p.tap_node("'More Operations...' menu item", text="More Operations...")
    p.tap_node(f"'{item}' menu item", text=item)


def bar_button(p: Phone, index: int, menu_title: str) -> Node:
    """Long-press a reader-bar button and return the matching item of the menu Moon+ shows, or fail."""
    nodes = show_bars(p)
    lay = p.find(rid="buttonsLay", nodes=nodes)
    x1, y1, x2, y2 = lay.bounds
    buttons = [n for n in nodes if n.cls.endswith("ImageView") and not n.rid and n.clickable
               and x1 <= n.bounds[0] and n.bounds[2] <= x2 and y1 <= n.bounds[1] and n.bounds[3] <= y2]
    if not buttons:
        raise DriverError("no reader-bar buttons found")
    button = buttons[index]
    p.long_press(*button.center, 800)
    item = None
    if p.wait_node(5, rid="textView1", text=menu_title):
        item = next((n for n in p.nodes() if n.text == menu_title and n.clickable), None)
    if item is None:
        p.step("bar-button-wrong")
        dismiss_popups(p)
        raise DriverError(f"reader-bar button {index} did not open the {menu_title!r} menu; set "
                          f"MOON_SYNC_DOWN_BUTTON / MOON_SYNC_UP_BUTTON to its position from the end")
    return item


def select(p: Phone, x1: int, y1: int, x2: int, y2: int) -> None:
    """Long-press the word at (x1, y1), then drag the end handle so the selection ends at (x2, y2)."""
    p.long_press(x1, y1)
    time.sleep(1.5)
    if not p.wait_node(3, rid="hb1"):
        # A dictionary app set to open on selection covers Moon+'s bar; Back closes it, the selection stays.
        if not p.in_reader():
            p.step("select-dictionary")
            p.back()
        if not p.wait_node(5, rid="hb1"):
            raise DriverError(f"no text selection at ({x1}, {y1})")
    dot2 = p.find(rid="dot2")
    if (x2, y2) != (x1, y1) and dot2:
        hx, hy = dot2.center
        # The handle hangs below the selected line; keep that offset when moving it to the end line.
        p.drag_exactly(hx, hy, x2, y2 + (hy - y1))
        if not p.wait_node(5, rid="hb1"):
            raise DriverError("selection bar disappeared after moving the end handle")


def tap_highlight(p: Phone, x: int, y: int) -> None:
    p.tap(x, y)
    if not p.wait_node(5, rid="penIv"):
        raise DriverError(f"no highlight at ({x}, {y}) (tapping it did not show the trash-bin bar)")


def save_highlight_style(nodes: list[Node]) -> None:
    """From the highlight-style dialog: whether Moon+ would keep the next color that a highlight gets as its new default. It
    does for the other styles, and with "last highlight as text selection" on (Moon+ 10.8, ActivityTxt.doHighlight2)."""
    checked = {n.rid for n in nodes if n.checked}
    keeps = ID + "radioButton1" not in checked or ID + "styleCb" in checked
    STYLE_FILE.write_text(json.dumps({"keeps_color": keeps, "seen": time.time()}), encoding="utf-8")


def require_color_is_not_kept() -> None:
    style = json.loads(STYLE_FILE.read_text(encoding="utf-8")) if STYLE_FILE.exists() else {}
    if style.get("keeps_color") is not False or time.time() - style.get("seen", 0) > STYLE_VALID_FOR:
        raise DriverError("a new color might become Moon+'s default, which is the user's to choose; the driver only knows that it "
                          "doesn't within an hour of `add-highlight`, with the style Highlight and without \"last highlight as text selection\"")


def set_note_text(p: Phone, note: str) -> None:
    if not p.wait_node(5, rid="noteEt"):
        raise DriverError("note editor did not open")
    field = p.d(resourceId=ID + "noteEt")
    p._retry(lambda: field.set_text(note))
    if p._retry(field.get_text) != note:
        raise DriverError("note text did not stick in the editor")


# --- Drive (read-only) ---------------------------------------------------------------------------


def drive_session():
    from google.auth.transport.requests import AuthorizedSession
    from google.oauth2 import service_account

    key = os.environ.get("MOON_DRIVE_SA_JSON")
    if not key or not os.environ.get("MOON_DRIVE_FOLDER_ID"):
        raise DriverError("MOON_DRIVE_SA_JSON and MOON_DRIVE_FOLDER_ID must be set (see .env)")
    creds = service_account.Credentials.from_service_account_file(
        key, scopes=["https://www.googleapis.com/auth/drive.readonly"]
    )
    return AuthorizedSession(creds)


def drive_get(session, name: str) -> dict | None:
    folder = os.environ["MOON_DRIVE_FOLDER_ID"]
    escaped = name.replace("\\", "\\\\").replace("'", "\\'")
    resp = session.get(
        "https://www.googleapis.com/drive/v3/files",
        params={
            "q": f"name = '{escaped}' and '{folder}' in parents and trashed = false",
            "fields": "files(id,name,modifiedTime,md5Checksum)",
            "supportsAllDrives": "true",
            "includeItemsFromAllDrives": "true",
        },
        timeout=30,
    )
    resp.raise_for_status()
    files = resp.json().get("files", [])
    if not files:
        return None
    meta = files[0]
    data = session.get(
        f"https://www.googleapis.com/drive/v3/files/{meta['id']}",
        params={"alt": "media", "supportsAllDrives": "true"},
        timeout=60,
    )
    data.raise_for_status()
    return {"meta": meta, "bytes": data.content}


# --- commands ------------------------------------------------------------------------------------
# Each command takes the Phone (or None for Drive-only commands) and returns a result dict.


def cmd_smoke(p: Phone) -> dict:
    require_no_other_reader(p)
    version = p.moon_version()
    if not version:
        raise DriverError(f"Moon+ ({MOON_PACKAGE}) is not installed")
    p.ensure_awake()
    p.d.app_start(MOON_PACKAGE, wait=True)
    p.step("smoke-moon-open", 2)
    width, height = p.d.window_size()
    return {"device": p.d.serial, "android": p.sh("getprop", "ro.build.version.release").strip(),
            "screen": [width, height], "moon_version": version}


def cmd_dump(p: Phone, name: str = "dump") -> dict:
    p.step(name, 0)
    return {}


def cmd_ui(p: Phone, name: str = "ui") -> dict:
    """Capture the screen and list its widgets compactly (Moon+ ids without the package prefix):
    the quickest way to find what to tap when exploring a new Moon+ screen."""
    p.step(name, 0)
    xml = Path(p.steps[-1]).with_suffix(".xml").read_text(encoding="utf-8")
    skip = ("com.android.systemui", "com.samsung.", "com.sec.android.")
    widgets = []
    for m in NODE_RE.finditer(xml):
        a = dict(ATTR_RE.findall(m.group(0)))
        if a.get("package", "").startswith(skip):
            continue
        if not (a.get("resource-id") or a.get("text") or a.get("content-desc") or a.get("clickable") == "true"):
            continue
        widgets.append(" | ".join([a.get("class", "").rsplit(".", 1)[-1], a.get("resource-id", "").replace(ID, ""),
                                   a.get("text", "")[:60], a.get("content-desc", "")[:40], a.get("bounds", ""),
                                   "clk" if a.get("clickable") == "true" else ""]))
    return {"foreground": p.foreground(), "widgets": widgets}


def cmd_position(p: Phone) -> dict:
    """Report the reader's current position from its status line (chapter, page within it, percent)."""
    if not p.in_reader():
        raise DriverError("Moon+'s reader is not in front")
    p.step("position", 0)
    return status(p)


def cmd_open(p: Phone, book: str) -> dict:
    """Open a test book. Moon+ downloads the cloud position/notes on open (normal sync down) and,
    in 10.8, clears its in-memory deleted-notes list."""
    require_test_book(book)
    p.ensure_awake()
    paths = [f"{folder}/{book}" for folder in (PHONE_TEST_DIR, PHONE_DOWNLOAD_DIR)]
    path = next((each for each in paths if p.d.shell(["ls", each]).exit_code == 0), None)
    if path is None:
        raise DriverError(f"not on the phone: {' or '.join(paths)}")
    require_no_other_reader(p)
    if p.in_reader():
        cmd_close(p)
    mime = MIME_TYPES.get(Path(book).suffix.lower(), "*/*")
    # The reader activity isn't exported; Moon+'s exported "open file" entry point is ActivityMain
    # (VIEW, file:// and content:// schemes — see the 10.8 manifest), which then opens the reader.
    for _ in range(2):
        p.sh("am", "start", "-a", "android.intent.action.VIEW", "-t", mime, "-d", f"file://{path}",
             "-n", f"{MOON_PACKAGE}/{MAIN_ACTIVITY}")
        if wait_for(p.in_reader):
            break
        # Stopped while a book was open, Moon+ starts on its shelf once, in case the book was to blame
        # (ActivityMain, forceRebootToMain). The shelf ignores the request, so leave it first.
        if p.foreground().startswith(f"{MOON_PACKAGE}/"):
            p.back()
            time.sleep(2)
    else:
        raise DriverError("Moon+ reader did not open")
    save_reader_state(book, p.reader_token())
    p.step("open", 2.5)  # let the page render and Moon+'s on-open sync start
    return {"book": book, **status(p)}


def cmd_close(p: Phone) -> dict:
    """Leave the reader. Moon+ uploads the position (and notes, if they changed) on pause."""
    require_no_other_reader(p)
    p.ensure_awake()
    for _ in range(5):
        if not p.in_reader():
            break
        # After a jump (chapter list, prompt), Back first offers "return to <previous place>" / "Exit".
        exit_item = p.find(text="Exit")
        if exit_item and exit_item.clickable:
            p.tap(*exit_item.center)
        else:
            p.back()
        time.sleep(1.5)
    p.step("close", 0)
    if p.in_reader():
        raise DriverError("still in the reader")
    return {"activity": p.foreground()}


def cmd_force_stop(p: Phone) -> dict:
    """Force-stop Moon+ (clears its in-memory state, e.g. the deleted-notes list)."""
    require_no_other_reader(p)
    p.sh("am", "force-stop", MOON_PACKAGE)
    return {"stopped": MOON_PACKAGE}


def cmd_restart(p: Phone, book: str) -> dict:
    """Restart the app: force-stop Moon+, then open the test book again."""
    require_test_book(book)
    cmd_force_stop(p)
    time.sleep(1)
    return cmd_open(p, book)


def chapter_entry(nodes: list[Node], chapter: str) -> Node | None:
    return next((n for n in nodes if n.rid == ID + "chapter_list_tv" and n.text.rstrip(" √") == chapter), None)


def find_by_page(p: Phone, chapter: str, page: int) -> Node | None:
    """Find a chapter in a PDF's list, which can have hundreds of entries, by the page numbers it shows."""
    for _ in range(40):
        nodes = p.nodes()
        entry = chapter_entry(nodes, chapter)
        listed = [int(n.text) for n in nodes if n.rid == ID + "chapter_list_pageno" and n.text.isdigit()]
        if entry or not listed:
            return entry
        x1, y1, x2, y2 = p.find(rid="chListView01", nodes=nodes).bounds
        x, middle = (x1 + x2) // 2, (y1 + y2) // 2
        back = page < listed[0] or page == listed[0] and page < listed[-1]
        # A quick swipe goes on scrolling and can pass the entry; a slow one over half the list can't.
        near = min(abs(page - listed[0]), abs(page - listed[-1])) <= 40
        ends = (y1 + 150, middle if near else y2 - 150) if back else (y2 - 150, middle if near else y1 + 150)
        p.drag(x, ends[0], x, ends[1], 1200 if near else 300)
        time.sleep(0.6)
    return None


def cmd_read_to(p: Phone, book: str, chapter: str, pages: str = "0", page: str = "") -> dict:
    """Go to the start of a chapter (by its title in Moon+'s chapter list), then turn `pages` pages. Of a PDF, give its `page`, too."""
    require_reader(p, book)
    dismiss_popups(p)
    open_more_operation(p, "Chapters in book")
    if not p.wait_node(8, rid="chListView01"):
        raise DriverError("chapter list did not open")
    p.step("chapters", 0.5)
    # The list opens at the current chapter; scroll to the top first so earlier chapters are found too.
    first = None
    for _ in range(0 if page else 30):
        nodes = p.nodes()
        titles = [n.text for n in nodes if n.rid == ID + "chapter_list_tv"]
        if titles and titles[0] == first:
            break
        first = titles[0] if titles else None
        x1, y1, x2, y2 = p.find(rid="chListView01", nodes=nodes).bounds
        p.drag((x1 + x2) // 2, y1 + 150, (x1 + x2) // 2, y2 - 150, 300)
        time.sleep(0.6)
    entry = find_by_page(p, chapter, int(page)) if page else None
    for _ in range(0 if page else 30):
        nodes = p.nodes()
        entry = chapter_entry(nodes, chapter)
        if entry:
            break
        listing = p.find(rid="chListView01", nodes=nodes)
        x1, y1, x2, y2 = listing.bounds
        p.drag((x1 + x2) // 2, y2 - 150, (x1 + x2) // 2, y1 + 150, 400)
        time.sleep(0.8)
    if entry is None:
        raise DriverError(f"chapter {chapter!r} not in the chapter list")
    p.tap(*entry.center)
    time.sleep(2)
    for _ in range(int(pages)):
        turn_page(p, PAGE_TURN_TAP[0])
    p.step("read-to", 1)
    pos = status(p)
    # PDF: the status line is the bare title, and a page after the chapter's first can have an entry of its own.
    moved_on = int(pages) > 0 and book.lower().endswith(".pdf")
    if (pos.get("chapter") or pos.get("status")) != chapter and not moved_on:
        raise DriverError(f"expected chapter {chapter!r}, the status line says {pos.get('status')!r}")
    return {"book": book, **pos}


def cmd_turn(p: Phone, book: str, pages: str = "1", direction: str = "next") -> dict:
    """Turn `pages` pages forward (next) or back (prev) from the current page; reports the new position."""
    if direction not in ("next", "prev"):
        raise DriverError("direction must be 'next' or 'prev'")
    require_reader(p, book)
    dismiss_popups(p)
    x = PAGE_TURN_TAP[0] if direction == "next" else 1080 - PAGE_TURN_TAP[0]
    for _ in range(int(pages)):
        turn_page(p, x)
    p.step("turn", 1)
    return {"book": book, **status(p)}


def cmd_select(p: Phone, book: str, x1: str, y1: str, x2: str, y2: str) -> dict:
    """Select text from the word at (x1, y1) to the character before (x2, y2); leaves Moon+'s bar open."""
    require_reader(p, book)
    dismiss_popups(p)
    select(p, int(x1), int(y1), int(x2), int(y2))
    p.step("select", 0.5)
    return {"book": book}


def cmd_add_highlight(p: Phone, book: str, x1: str, y1: str, x2: str, y2: str, note: str = "") -> dict:
    """Select, highlight with Moon+'s current highlight style, and optionally add a note."""
    require_reader(p, book)
    dismiss_popups(p)
    select(p, int(x1), int(y1), int(x2), int(y2))
    p.step("select", 0.5)
    p.tap_node("Highlight button", rid="hb1")
    # Moon+'s highlight-style dialog; OK applies the style already chosen there (never changed here).
    if not p.wait_node(5, rid="radioButton1"):
        raise DriverError("highlight style dialog did not open")
    save_highlight_style(p.nodes())
    p.tap_node("Highlight dialog OK", rid="okB")
    if not wait_for(lambda: p.find(rid="radioButton1") is None and p.find(rid="hb1") is None, 5):
        raise DriverError("highlight style dialog or selection bar did not close")
    p.step("highlighted")
    if note:
        p.tap(int(x1), int(y1))
        if not p.wait_node(5, rid="hb2"):
            raise DriverError("tapping the new highlight did not show Moon+'s bar")
        p.tap_node("Note button", rid="hb2")
        set_note_text(p, note)
        p.step("note-typed", 0.3)
        p.tap_node("note OK", rid="okB")
        p.step("note-saved")
    dismiss_popups(p)
    return {"book": book, "note": note or None}


def cmd_edit_note(p: Phone, book: str, x: str, y: str, note: str) -> dict:
    """Add or replace the note of the highlight at (x, y)."""
    require_reader(p, book)
    dismiss_popups(p)
    tap_highlight(p, int(x), int(y))
    p.tap_node("Note button", rid="hb2")
    old = p._retry(p.d(resourceId=ID + "noteEt").get_text) if p.wait_node(5, rid="noteEt") else None
    set_note_text(p, note)
    p.step("note-typed", 0.3)
    p.tap_node("note OK", rid="okB")
    p.step("note-saved")
    dismiss_popups(p)
    return {"book": book, "old_note": old, "note": note}


def cmd_change_color(p: Phone, book: str, x: str, y: str, preset: str = "2") -> dict:
    """Give the highlight at (x, y) one of the five colors in the lower row of Moon+'s color bar."""
    if preset not in ("1", "2", "3", "4", "5"):
        raise DriverError("preset must be 1 to 5")
    require_reader(p, book)
    require_color_is_not_kept()
    dismiss_popups(p)
    tap_highlight(p, int(x), int(y))
    p.step("highlight-tapped", 0.5)
    # Moon+ draws the bar itself: two rows of five, and only the upper one can change the style.
    bar = p.wait_node(5, rid="colorTemplate")
    if bar is None:
        raise DriverError("Moon+'s color bar isn't shown (its setting \"show highlight template\" is off)")
    x1, y1, x2, y2 = bar.bounds
    p.tap(x1 + (x2 - x1) * (2 * int(preset) - 1) // 10, y1 + (y2 - y1) * 3 // 4)
    if not wait_for(lambda: p.find(rid="penIv") is None, 5):
        raise DriverError("the highlight's bar did not close after choosing a color")
    p.step("color-changed")
    dismiss_popups(p)
    return {"book": book, "preset": int(preset)}


def cmd_delete_highlight(p: Phone, book: str, x: str, y: str, via: str = "trash") -> dict:
    """Delete the highlight at (x, y) via the trash-bin icon or the note popup's Delete button."""
    if via not in ("trash", "note-popup"):
        raise DriverError("via must be 'trash' or 'note-popup'")
    require_reader(p, book)
    dismiss_popups(p)
    tap_highlight(p, int(x), int(y))
    p.step("highlight-tapped", 0.3)
    if via == "trash":
        p.tap_node("trash-bin icon", rid="penIv")
    else:
        p.tap_node("Note button", rid="hb2")
        p.wait_node(5, rid="noteEt")
        p.step("note-popup", 0.3)
        p.tap_node("note popup Delete button", rid="thirdB")
    p.step("deleted")
    dismiss_popups(p)
    return {"book": book, "via": via}


def cmd_add_bookmark(p: Phone, book: str, name: str = "") -> dict:
    """Add a bookmark at the current page (Bookmarks → ADD NEW BOOKMARK), optionally renamed."""
    require_reader(p, book)
    dismiss_popups(p)
    open_more_operation(p, "Bookmarks")
    p.tap_node("ADD NEW BOOKMARK", rid="bmAddButton")
    if not p.wait_node(5, rid="noteEt"):
        raise DriverError("Add bookmark dialog did not open")
    default = p._retry(p.d(resourceId=ID + "noteEt").get_text)
    if name:
        set_note_text(p, name)
    p.step("bookmark-dialog", 0.3)
    p.tap_node("Add bookmark OK", rid="android:id/button1")
    p.step("bookmarked")
    dismiss_popups(p)
    return {"book": book, "name": name or default}


def cmd_delete_listed(p: Phone, book: str, text: str) -> dict:
    """Delete every entry of the reader's Bookmarks panel (highlights, notes and bookmarks of this book)
    whose listed text contains `text`, via its ⋮ menu → Delete (Moon+ deletes without asking)."""
    require_reader(p, book)
    dismiss_popups(p)
    if not text.strip():
        raise DriverError("text must not be empty")
    open_more_operation(p, "Bookmarks")
    if not p.wait_node(8, rid="bmListView01"):
        raise DriverError("Bookmarks panel did not open")
    p.step("bookmarks-panel", 0.5)
    deleted = []
    for _ in range(50):
        nodes = p.nodes()
        rows = [n for n in nodes if n.rid == ID + "tv1" and text in n.text]
        if not rows:
            break
        row = rows[0]
        # The row's ⋮ button shares the row's vertical band (it sits beside the time line above the text).
        menu = next((n for n in nodes if n.rid == ID + "overflow1" and n.bounds[1] <= row.bounds[1] <= n.bounds[3] + 40
                     and n.bounds[1] < row.bounds[3]), None)
        if menu is None:
            raise DriverError(f"no ⋮ button for {row.text!r}")
        p.tap(*menu.center)
        p.tap_node("Delete menu item", text="Delete")
        time.sleep(1.2)
        deleted.append(row.text)
    p.step("deleted-listed", 0.5)
    dismiss_popups(p)
    return {"book": book, "deleted": deleted}


def wait_prompt(p: Phone, timeout: float) -> Node | None:
    return p.wait_node(timeout, rid="android:id/message", contains="new reading position")


def cmd_sync_up(p: Phone, book: str) -> dict:
    """Reader-bar "Sync to cloud": upload the position now (Moon+ also uploads on close)."""
    require_reader(p, book)
    dismiss_popups(p)
    item = bar_button(p, SYNC_UP_BUTTON, "Sync to cloud")
    p.tap(*item.center)
    p.step("sync-up", 3)
    dismiss_popups(p)
    return {"book": book}


def cmd_sync_down(p: Phone, book: str, mode: str = "forced") -> dict:
    """Download the cloud position. forced: reader-bar "Sync from cloud" (prompts even for a .po
    with this phone's own device id); normal: close and reopen the book (Moon+'s on-open sync).
    Reports whether Moon+'s jump prompt is showing; answer it with answer-prompt."""
    if mode not in ("forced", "normal"):
        raise DriverError("mode must be 'forced' or 'normal'")
    require_reader(p, book)
    dismiss_popups(p)
    if mode == "normal":
        cmd_close(p)
        cmd_open(p, book)
    else:
        item = bar_button(p, SYNC_DOWN_BUTTON, "Sync from cloud")
        p.tap(*item.center)
    prompt = wait_prompt(p, 8)
    p.step("sync-down", 0.3)
    return {"book": book, "mode": mode, "prompt": prompt.text if prompt else None, **status(p)}


def cmd_prompt(p: Phone, book: str, timeout: str = "12") -> dict:
    """Report whether Moon+'s jump prompt shows, or comes up within `timeout` seconds (it follows the download
    that opening the book or coming back to it starts). Leaves it open."""
    require_reader(p, book)
    prompt = wait_prompt(p, float(timeout))
    p.step("prompt-shown" if prompt else "no-prompt", 0)
    return {"book": book, "prompt": prompt.text if prompt else None}


def cmd_pause(p: Phone, book: str) -> dict:
    """Leave Moon+ for the home screen with the book open: Moon+ uploads as on closing it."""
    require_reader(p, book)
    p.sh("input", "keyevent", "KEYCODE_HOME")
    if not wait_for(lambda: not p.in_reader()):
        raise DriverError("Moon+'s reader is still in front")
    p.step("pause", 0.5)
    return {"book": book}


def cmd_resume(p: Phone, book: str) -> dict:
    """Come back to the book that `pause` left: Moon+ downloads as on opening it."""
    require_test_book(book)
    require_no_other_reader(p)
    p.ensure_awake()
    # As from the list of recent apps. Moon+'s icon starts another reader instead, which is opening the book.
    task = re.search(rf"{re.escape(READER)} t(\d+)", p.sh("dumpsys", "activity", "activities"))  # the only one: ours
    if task is None:
        raise DriverError("Moon+'s reader isn't open any more")
    p.sh("am", "task", "focus", task.group(1))
    if not wait_for(p.in_reader):
        raise DriverError("Moon+ did not come back to the reader")
    require_reader(p, book)
    p.step("resume", 0.5)
    return {"book": book}


def cmd_answer_prompt(p: Phone, book: str, answer: str, timeout: str = "10") -> dict:
    """Answer Moon+'s jump prompt ("There is a new reading position in your Google Drive, sync with it?")."""
    if answer not in ("ok", "cancel"):
        raise DriverError("answer must be 'ok' or 'cancel'")
    require_reader(p, book)
    prompt = wait_prompt(p, float(timeout))
    if prompt is None:
        raise DriverError("Moon+'s jump prompt is not showing")
    p.step("prompt", 0)
    p.tap_node(f"prompt {answer}", rid="android:id/button1" if answer == "ok" else "android:id/button2")
    p.step("prompt-answered", 2)
    dismiss_popups(p)
    return {"book": book, "answer": answer, "prompt": prompt.text, **status(p)}


def cmd_fetch(_: Phone | None, book: str) -> dict:
    """Read <book>.po / <book>.an from the Moon+ Drive sync folder (read-only; .an decompressed)."""
    require_test_book(book)
    session = drive_session()
    CAPTURES.mkdir(exist_ok=True)
    stamp = f"{dt.datetime.now():%Y%m%d-%H%M%S}"
    result: dict = {"book": book}
    for ext in ("po", "an"):
        got = drive_get(session, f"{book}.{ext}")
        if got is None:
            result[ext] = None
            continue
        raw = got["bytes"]
        (CAPTURES / f"{stamp}-{book}.{ext}").write_bytes(raw)
        text = zlib.decompress(raw).decode("utf-8") if ext == "an" else raw.decode("utf-8")
        result[ext] = {"modifiedTime": got["meta"]["modifiedTime"], "md5": got["meta"].get("md5Checksum"),
                       "text": text}
    return result


COMMANDS = {
    "smoke": cmd_smoke, "dump": cmd_dump, "ui": cmd_ui, "position": cmd_position,
    "open": cmd_open, "close": cmd_close, "force-stop": cmd_force_stop, "restart": cmd_restart,
    "read-to": cmd_read_to, "turn": cmd_turn, "select": cmd_select, "add-highlight": cmd_add_highlight,
    "edit-note": cmd_edit_note, "change-color": cmd_change_color, "delete-highlight": cmd_delete_highlight,
    "delete-listed": cmd_delete_listed, "add-bookmark": cmd_add_bookmark,
    "sync-up": cmd_sync_up, "sync-down": cmd_sync_down, "prompt": cmd_prompt, "answer-prompt": cmd_answer_prompt,
    "pause": cmd_pause, "resume": cmd_resume,
    "fetch": cmd_fetch,
}
NO_PHONE = {"fetch"}
BOOK_COMMANDS = {"open", "restart", "read-to", "turn", "select", "add-highlight", "edit-note", "change-color",
                 "delete-highlight",
                 "delete-listed", "add-bookmark", "sync-up", "sync-down", "prompt", "answer-prompt", "pause", "resume", "fetch"}


def run(command: str, args: list[str]) -> dict:
    """Run one command; never raises. Failures carry the error and a capture of the screen."""
    if command not in COMMANDS:
        return {"ok": False, "error": f"unknown command {command!r}; use one of {sorted(COMMANDS)}"}
    p = None
    try:
        if command in BOOK_COMMANDS:
            # Refuse before touching the phone or Drive (each command checks again itself).
            require_test_book(args[0] if args else "")
        p = None if command in NO_PHONE else Phone()
        result = COMMANDS[command](p, *args)
        return {"ok": True, "command": command, **result, "steps": p.steps if p else []}
    except TypeError as e:
        if "positional argument" not in str(e):
            raise
        return {"ok": False, "command": command, "error": f"bad arguments: {e}"}
    except Exception as e:  # noqa: BLE001 — every failure becomes a JSON result with a capture
        result = {"ok": False, "command": command, "error": f"{type(e).__name__}: {e}",
                  "steps": p.steps if p else []}
        if p is not None and not isinstance(e, NotATestBook):
            try:
                result["failure_capture"] = str(p.capture(f"FAIL-{command}"))
            except Exception as capture_error:  # noqa: BLE001
                result["failure_capture_error"] = str(capture_error)
        return result


def serve(token: str) -> HTTPServer:
    """A server for the backend's tests, which run in Docker, where neither adb nor the phone's pairing is. They POST
    {"command": ..., "args": [...]} and get the command's JSON result. It only listens on this computer, and only runs a
    command that comes with the token, since every program here could reach it."""

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self) -> None:
            if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), f"Bearer {token}".encode()):
                self.answer(403, {"ok": False, "error": "wrong token"})
                return
            request = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))))
            self.answer(200, run(request["command"], [str(arg) for arg in request["args"]]))

        def answer(self, code: int, result: dict) -> None:
            body = json.dumps(result, ensure_ascii=False).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_: object) -> None:
            pass  # each command's captures tell more

    return HTTPServer(("127.0.0.1", 0), Handler)


def serve_for(program: list[str]) -> int:
    """Run a program that finds the server in MOON_PHONE_DRIVER and MOON_PHONE_TOKEN, and stop with it."""
    token = secrets.token_urlsafe(32)
    server = serve(token)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    environment = os.environ | {"MOON_PHONE_DRIVER": f"http://host.docker.internal:{server.server_port}/", "MOON_PHONE_TOKEN": token}
    return subprocess.run([shutil.which(program[0]) or program[0], *program[1:]], env=environment, check=False).returncode


def main(argv: list[str]) -> int:
    command, *args = argv or ["smoke"]
    if command == "serve-for":
        return serve_for(args)
    result = run(command, args)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if result.get("ok") else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
