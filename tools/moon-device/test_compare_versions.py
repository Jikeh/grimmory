"""Offline checks of the version comparison, on made-up classes: `uv run python -m unittest`."""

import contextlib
import io
import tempfile
import unittest
from pathlib import Path

import compare_versions

METHOD = """.method public static {name}(Ljava/lang/String;)Z
    const-string v0, "epub:type"
    invoke-interface {{p0, v0}}, Lorg/xml/sax/Attributes;->getValue(Ljava/lang/String;)Ljava/lang/String;
    const-string v1, "title"
    invoke-virtual {{v0, v1}}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
{extra}    return v0
.end method
"""
OTHER = """.method public static {name}()V
    const-string v0, "position"
    const/16 v1, 0x64
    invoke-virtual {{v0, v1}}, Landroid/view/View;->scrollTo(II)V
    const-string v2, "chapter"
.end method
"""
EXTRA = '    const-string v1, "titlepage"\n'


class TestCompareVersions(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def write(self, version, classes):
        for path, text in classes.items():
            file = self.folder / version / "moon_apktool" / "smali" / f"{path}.smali"
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(text, encoding="utf-8")

    def compare(self, new_method):
        self.write("1", {"com/flyersoft/books/Epub": METHOD.format(name="startCSS", extra="") + OTHER.format(name="turn")})
        self.write("2", {"a/b": OTHER.format(name="a"), "F2/e": OTHER.format(name="b") + new_method})
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed):
            compare_versions.main(self.folder / "1", self.folder / "2", "books/Epub")
        return printed.getvalue()

    def test_finds_a_renamed_class_and_what_changed_in_it(self):
        printed = self.compare(METHOD.format(name="m0", extra=EXTRA))
        self.assertIn("## books/Epub -> F2/e", printed)
        self.assertIn("startCSS (5 lines) -> m0 (6 lines)", printed)
        self.assertIn('only new: string "titlepage"', printed)
        self.assertNotIn("turn (", printed)

    def test_a_method_that_is_gone_has_no_clear_match(self):
        self.assertRegex(self.compare(""), r"startCSS \(5 lines\) -> .*, no clear match")
        self.assertNotIn("no clear match", self.compare(METHOD.format(name="m0", extra=EXTRA)))

    def test_a_method_that_is_only_renamed_is_not_listed(self):
        self.assertNotIn("startCSS", self.compare(METHOD.format(name="m0", extra="")))


if __name__ == "__main__":
    unittest.main()
