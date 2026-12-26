"""Offline checks of the test-book guard and of the bridge for the backend's tests (no phone or Drive needed):
`uv run python -m unittest`."""

import json
import sys
import threading
import unittest
import urllib.error
import urllib.request
from unittest import mock

import moon_device as md

REAL_BOOK = "Some Real Book.epub"
ARGS = {
    "open": [REAL_BOOK], "restart": [REAL_BOOK], "read-to": [REAL_BOOK, "Chapter 1"],
    "turn": [REAL_BOOK, "1"],
    "select": [REAL_BOOK, "1", "2", "3", "4"], "add-highlight": [REAL_BOOK, "1", "2", "3", "4", "n"],
    "edit-note": [REAL_BOOK, "1", "2", "n"], "delete-highlight": [REAL_BOOK, "1", "2", "trash"],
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

    def test_every_allowlisted_book_is_marked_as_a_test_book(self):
        for book in md.test_books():
            self.assertTrue(book.startswith("TEST - "), book)


class TestTapsStayInMoon(unittest.TestCase):
    def test_does_not_tap_when_back_left_the_reader(self):
        phone = mock.Mock()
        phone.nodes.return_value = []
        phone.in_reader.return_value = False  # another app is in front
        with mock.patch.object(md, "require_reader"), mock.patch.object(md.time, "sleep"), \
                self.assertRaisesRegex(md.DriverError, "plain page"):
            md.cmd_turn(phone, "TEST - ULYSSES.epub")
        phone.tap.assert_not_called()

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
    def reader(self, token: str) -> mock.Mock:
        phone = mock.Mock()
        phone.in_reader.return_value = True
        phone.reader_token.return_value = token
        return phone

    def setUp(self):
        state = mock.Mock()
        state.read_text.return_value = json.dumps({"book": "TEST - ULYSSES.epub", "token": "ours"})
        patch = mock.patch.object(md, "STATE_FILE", state)
        patch.start()
        self.addCleanup(patch.stop)

    def test_does_not_stop_moon_while_the_user_has_a_book_open(self):
        phone = self.reader("someone else's")
        for command in (md.cmd_force_stop, lambda p: md.cmd_restart(p, "TEST - ULYSSES.epub")):
            with self.assertRaisesRegex(md.DriverError, "another book is open"):
                command(phone)
        phone.sh.assert_not_called()

    def test_stops_moon_in_a_test_book(self):
        phone = self.reader("ours")
        md.cmd_force_stop(phone)
        phone.sh.assert_called_once()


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
