"""Offline checks of the test-book guard and of the bridge for the backend's tests (no phone or Drive needed):
`uv run python -m unittest`."""

import json
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

import moon_device as md

REAL_BOOK = "Some Real Book.epub"
ARGS = {
    "open": [REAL_BOOK], "restart": [REAL_BOOK], "read-to": [REAL_BOOK, "Chapter 1"],
    "turn": [REAL_BOOK, "1"],
    "select": [REAL_BOOK, "1", "2", "3", "4"], "add-highlight": [REAL_BOOK, "1", "2", "3", "4", "n"],
    "edit-note": [REAL_BOOK, "1", "2", "n"], "change-color": [REAL_BOOK, "1", "2"],
    "delete-highlight": [REAL_BOOK, "1", "2", "trash"],
    "delete-listed": [REAL_BOOK, "x"],
    "add-bookmark": [REAL_BOOK], "sync-up": [REAL_BOOK], "sync-down": [REAL_BOOK, "forced"],
    "prompt": [REAL_BOOK], "answer-prompt": [REAL_BOOK, "ok"], "pause": [REAL_BOOK], "resume": [REAL_BOOK],
    "fetch": [REAL_BOOK],
}


class TestBookGuard(unittest.TestCase):
    def test_every_book_command_is_covered(self):
        self.assertEqual(set(ARGS), md.BOOK_COMMANDS)

    def test_refuses_books_not_on_the_allowlist_before_connecting(self):
        with mock.patch.object(md, "Phone", side_effect=AssertionError("must not connect")), \
                mock.patch.object(md, "drive_session", side_effect=AssertionError("must not reach Drive")):
            for command, args in ARGS.items():
                with self.subTest(command=command):
                    result = md.run(command, args)
                    self.assertFalse(result["ok"])
                    self.assertIn("NotATestBook", result["error"])

    def test_allowlisted_names_must_match_exactly(self):
        md.require_test_book("TEST - Pride Prejudice.epub")
        for near_miss in ("TEST - Pride  Prejudice.epub", "test - pride prejudice.epub", "", "TEST - "):
            with self.subTest(name=near_miss), self.assertRaises(md.NotATestBook):
                md.require_test_book(near_miss)

    def test_another_list_cannot_have_real_books(self):
        with tempfile.TemporaryDirectory() as folder:
            other = Path(folder) / "books.txt"
            other.write_text(f"TEST - A copy.epub\n{REAL_BOOK}\n", encoding="utf-8")
            with mock.patch.object(md, "TEST_BOOKS_FILE", other):
                for name in (REAL_BOOK, "TEST - A copy.epub"):
                    with self.subTest(name=name), self.assertRaises(md.NotATestBook):
                        md.require_test_book(name)
                other.write_text("TEST - A copy.epub\n", encoding="utf-8")
                self.assertEqual(md.require_test_book("TEST - A copy.epub"), "TEST - A copy.epub")

    def test_every_allowlisted_book_is_marked_as_a_test_book(self):
        for book in md.test_books():
            self.assertTrue(book.startswith("TEST - "), book)


class TestColorsAreNotKept(unittest.TestCase):
    """Moon+ makes the color of a highlight its default with some settings, which are the user's."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        patch = mock.patch.object(md, "STYLE_FILE", Path(folder.name) / "highlight-style.json")
        patch.start()
        self.addCleanup(patch.stop)

    @staticmethod
    def dialog(*checked):
        return md.parse_nodes("".join(f'<node resource-id="{md.ID}{rid}" checked="{str(rid in checked).lower()}" bounds="[0,0][1,1]" />'
                                      for rid in ("radioButton1", "radioButton2", "styleCb")))

    def test_only_changes_a_color_that_moon_forgets(self):
        phone = mock.Mock()
        with mock.patch.object(md, "require_reader"):
            for checked in (None, ("radioButton2",), ("radioButton1", "styleCb")):
                if checked:
                    md.save_highlight_style(self.dialog(*checked))
                with self.subTest(checked=checked), self.assertRaisesRegex(md.DriverError, "default"):
                    md.cmd_change_color(phone, "TEST - ULYSSES.epub", "1", "2")
        phone.tap.assert_not_called()
        md.save_highlight_style(self.dialog("radioButton1"))
        md.require_color_is_not_kept()
        with mock.patch.object(md.time, "time", return_value=md.time.time() + 3601), self.assertRaisesRegex(md.DriverError, "default"):
            md.require_color_is_not_kept()

    def test_taps_the_lower_row(self):
        phone = mock.Mock()
        phone.wait_node.return_value = md.Node("", "", "", "", (0, 100, 1000, 300), True)
        phone.find.return_value = None
        md.save_highlight_style(self.dialog("radioButton1"))
        with mock.patch.object(md, "require_reader"), mock.patch.object(md, "dismiss_popups"):
            md.cmd_change_color(phone, "TEST - ULYSSES.epub", "7", "8", "5")
        self.assertEqual(phone.tap.call_args_list, [mock.call(7, 8), mock.call(900, 250)])


class TestTapsStayInMoon(unittest.TestCase):
    def test_does_not_tap_when_back_left_the_reader(self):
        phone = mock.Mock()
        phone.nodes.return_value = []
        phone.in_reader.return_value = False  # another app is in front
        with mock.patch.object(md, "require_reader"), mock.patch.object(md.time, "sleep"), \
                self.assertRaisesRegex(md.DriverError, "plain page"):
            md.cmd_turn(phone, "TEST - ULYSSES.epub")
        phone.tap.assert_not_called()

    def test_stops_turning_pages_when_another_app_comes_to_the_front(self):
        phone = mock.Mock()
        phone.in_reader.side_effect = [True, False]
        with mock.patch.object(md, "require_reader"), mock.patch.object(md, "dismiss_popups"), \
                mock.patch.object(md.time, "sleep"), self.assertRaisesRegex(md.DriverError, "not in front any more"):
            md.cmd_turn(phone, "TEST - ULYSSES.epub", "3")
        phone.tap.assert_called_once()

    def test_hides_the_bars_without_leaving_the_book(self):
        phone = mock.Mock()
        phone.in_reader.return_value = True
        bars = [True, False]  # the tap hides them
        phone.nodes.side_effect = lambda: ["bars"] if bars.pop(0) else []
        phone.find.side_effect = lambda rid=None, nodes=None, **_: "bars" in nodes and rid == "buttonsLay"
        with mock.patch.object(md.time, "sleep"):
            md.dismiss_popups(phone)
        phone.tap.assert_called_once_with(*md.MENU_TAP)
        phone.back.assert_not_called()


class TestOtherReaders(unittest.TestCase):
    def phone(self, *readers: str, in_front: str = "u0 com.sec.android.app.launcher/.Launcher t1") -> md.Phone:
        phone = md.Phone.__new__(md.Phone)
        dump = "".join(f"    * Hist  #0: ActivityRecord{{{token} u0 {md.READER} t5073}}\n" for token in readers)
        phone.commands = []

        def sh(*args: str) -> str:
            phone.commands.append(args)
            return f"{dump}    topResumedActivity=ActivityRecord{{99 {in_front}}}\n" if args[0] == "dumpsys" else ""

        phone.sh = sh
        return phone

    def setUp(self):
        state = mock.Mock()
        state.read_text.return_value = json.dumps({"book": "TEST - ULYSSES.epub", "token": "77"})
        patch = mock.patch.object(md, "STATE_FILE", state)
        patch.start()
        self.addCleanup(patch.stop)

    def test_leaves_a_book_alone_that_the_user_has_open(self):
        book = "TEST - ULYSSES.epub"
        for phone in (self.phone("88"), self.phone("88", in_front=f"u0 {md.READER} t5073"), self.phone("77", "88")):
            for command in (md.cmd_smoke, md.cmd_force_stop, md.cmd_close, lambda p: md.cmd_restart(p, book), lambda p: md.cmd_resume(p, book)):
                with self.assertRaisesRegex(md.DriverError, "another book is open"):
                    command(phone)
            self.assertEqual({args[0] for args in phone.commands}, {"dumpsys"})

    def test_does_not_open_a_test_book_over_one_of_the_users(self):
        phone = self.phone("88")
        phone.ensure_awake = lambda: None
        phone.d = mock.Mock()
        phone.d.shell.return_value.exit_code = 0
        with self.assertRaisesRegex(md.DriverError, "another book is open"):
            md.cmd_open(phone, "TEST - ULYSSES.epub")

    def test_a_reader_that_only_turned_the_screen_once_is_not_open(self):
        phone = mock.Mock(spec=md.Phone)
        phone.sh.return_value = (
            f"    * Hist  #0: ActivityRecord{{1 u0 {md.MOON_PACKAGE}/.ActivityMain t5190}}\n"
            "    RotationHistory\n"
            "      12-26 11:50:57.787 ROTATION_90 to ROTATION_0\n"
            f"        source=ActivityRecord{{2 u0 {md.READER} t5142}} SCREEN_ORIENTATION_SENSOR_PORTRAIT\n")
        self.assertEqual(md.Phone.open_readers(phone), set())
        phone.sh.return_value += f"    * Hist  #1: ActivityRecord{{3 u0 {md.READER} t5190}}\n"
        self.assertEqual(md.Phone.open_readers(phone), {"3"})

    def test_a_reader_that_was_closed_last_is_not_open(self):
        phone = mock.Mock(spec=md.Phone)
        phone.sh.return_value = f"    mLastPausedActivity: ActivityRecord{{2 u0 {md.READER} t-1 f}}}}\n"
        self.assertEqual(md.Phone.open_readers(phone), set())
        phone.sh.return_value = f"    mLastPausedActivity: ActivityRecord{{2 u0 {md.READER} t5190}}\n"
        self.assertEqual(md.Phone.open_readers(phone), {"2"})

    def test_stops_moon_in_a_test_book_or_without_a_book(self):
        for phone in (self.phone("77"), self.phone()):
            md.cmd_force_stop(phone)
            self.assertIn(("am", "force-stop", md.MOON_PACKAGE), phone.commands)


class TestServe(unittest.TestCase):
    def setUp(self):
        self.server = md.serve("secret")
        self.addCleanup(self.server.server_close)
        thread = threading.Thread(target=self.server.serve_forever)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)

    def post(self, token: str, command: str, *args: str) -> dict:
        request = urllib.request.Request(f"http://127.0.0.1:{self.server.server_port}/", method="POST",
                                         data=json.dumps({"command": command, "args": args}).encode(),
                                         headers={"Authorization": f"Bearer {token}"})
        with urllib.request.urlopen(request, timeout=10) as response:
            return json.load(response)

    def test_runs_a_command_and_gives_its_result(self):
        with mock.patch.object(md, "Phone", side_effect=AssertionError("must not connect")):
            result = self.post("secret", "open", REAL_BOOK)
        self.assertFalse(result["ok"])
        self.assertIn("NotATestBook", result["error"])

    def test_refuses_a_request_without_the_token(self):
        with mock.patch.object(md, "run", side_effect=AssertionError("must not run")):
            with self.assertRaises(urllib.error.HTTPError) as refused:
                self.post("guess", "smoke")
        self.assertEqual(refused.exception.code, 403)
        refused.exception.close()

    def test_only_listens_on_this_computer(self):
        self.assertEqual(self.server.server_address[0], "127.0.0.1")

    def test_runs_as_long_as_the_program_it_is_for(self):
        ask = ("import os, urllib.request; url = os.environ['MOON_PHONE_DRIVER'].replace('host.docker.internal', '127.0.0.1'); "
               "request = urllib.request.Request(url, data=b'{\"command\": \"open\", \"args\": [\"x\"]}', "
               "headers={'Authorization': 'Bearer ' + os.environ['MOON_PHONE_TOKEN']}); "
               "exit(7 if b'NotATestBook' in urllib.request.urlopen(request, timeout=10).read() else 1)")
        self.assertEqual(md.serve_for([sys.executable, "-c", ask]), 7)


if __name__ == "__main__":
    unittest.main()
