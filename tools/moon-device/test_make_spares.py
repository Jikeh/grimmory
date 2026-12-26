import tempfile
import unittest
from pathlib import Path

from make_spares import make_spares


class TestMakeSpares(unittest.TestCase):
    def test_fills_folders_with_files_that_have_names_of_their_own(self):
        with tempfile.TemporaryDirectory() as target:
            folder = make_spares(Path(target), 250, "202612261700")
            files = [path for path in folder.rglob("*") if path.is_file()]

            self.assertEqual(folder.name, "Grimmory spares")
            self.assertEqual(len({path.name for path in files}), 250)
            self.assertEqual(sorted(len(list(part.iterdir())) for part in folder.iterdir()), [50, 100, 100])
            for path in files:
                self.assertTrue(path.name.startswith("grimmory-spare-202612261700-"), path.name)
                self.assertGreater(path.stat().st_size, 0)

    def test_wants_to_know_exactly_where(self):
        with self.assertRaises(ValueError):
            make_spares(Path("."), 1, "1")

    def test_does_not_add_to_an_earlier_batch(self):
        with tempfile.TemporaryDirectory() as target:
            make_spares(Path(target), 1, "1")
            with self.assertRaises(FileExistsError):
                make_spares(Path(target), 1, "2")
