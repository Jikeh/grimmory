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
LOOP = "".join(f"    invoke-interface {{v2}}, Ljava/util/Iterator;->{call}()V\n"
               for call in ("iterator", "hasNext", "next")) * 3
SMALL = """.method public static small()V
    const-string v0, "one"
.end method
.method public constructor <init>()V
    const-string v0, "two"
.end method
.method public empty()V
    return-void
.end method
"""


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

    def compare(self, new_method, old=""):
        self.write("1", {"com/flyersoft/books/Epub":
                         METHOD.format(name="startCSS", extra="") + OTHER.format(name="turn") + old})
        self.write("2", {"a/b": OTHER.format(name="a"), "F2/e": OTHER.format(name="b") + new_method})
        return self.run_comparison("1", "2")

    def run_comparison(self, old, new, name="books/Epub"):
        printed = io.StringIO()
        with contextlib.redirect_stdout(printed):
            compare_versions.main(self.folder / old, self.folder / new, name)
        return printed.getvalue()

    def test_finds_a_renamed_class_and_what_changed_in_it(self):
        printed = self.compare(METHOD.format(name="m0", extra=EXTRA))
        self.assertIn("## books/Epub -> F2/e", printed)
        self.assertIn("startCSS (5 lines) -> m0 (6 lines)", printed)
        self.assertIn('only new: string "titlepage"', printed)
        self.assertIn("same: turn -> b", printed)

    def test_a_method_that_is_gone_has_no_match(self):
        self.assertIn("startCSS (5 lines): no match", self.compare(""))
        self.assertNotIn("no match", self.compare(METHOD.format(name="m0", extra=EXTRA)))

    def test_a_method_without_a_clear_match_is_listed_without_a_difference_too(self):
        # Two methods are as much alike as each other.
        twice = METHOD.format(name="m0", extra="") + METHOD.format(name="m1", extra="")
        self.assertRegex(self.compare(twice), r"startCSS \(5 lines\) -> .*, no clear match")

    def test_a_loop_the_compiler_wrote_otherwise_says_nothing(self):
        self.assertIn("same: startCSS -> m0", self.compare(METHOD.format(name="m0", extra=LOOP)))

    def test_names_the_methods_with_too_little_to_compare(self):
        long = ".method public long()V\n" + "    nop\n" * 10 + ".end method\n"
        self.assertIn("not compared: <init>, long, small, 1 shorter than", self.compare("", old=SMALL + long))
        printed = self.compare(METHOD.format(name="m0", extra="") + SMALL * 2 + long)
        self.assertIn("not compared in 2: <init> ×2, long, small ×2, 2 shorter than", printed)

    def test_a_changed_method_is_listed_though_its_twin_did_not_change(self):
        new = METHOD.format(name="m0", extra="") + METHOD.format(name="m1", extra=EXTRA)
        printed = self.compare(new, old=METHOD.format(name="endCSS", extra=""))
        self.assertRegex(printed, r"(start|end)CSS \(5 lines\) -> m1 \(6 lines\)")
        self.assertIn('only new: string "titlepage"', printed)
        self.assertEqual(2, printed.count("no clear match"))  # either could be the one that changed

    def test_a_close_runner_up_makes_a_match_unclear(self):
        new = METHOD.format(name="m0", extra=EXTRA) + METHOD.format(name="m1", extra=EXTRA.replace("titlepage", "cover"))
        self.assertRegex(self.compare(new), r"startCSS .*, 8\d% alike, no clear match")

    def test_a_weak_match_is_unclear(self):
        changed = METHOD.format(name="m0", extra="".join(EXTRA.replace("titlepage", word) for word in "abcdefgh"))
        self.assertRegex(self.compare(changed), r"startCSS .* -> m0 .*, [2-6]\d% alike, no clear match")

    def test_names_the_methods_only_the_new_version_has(self):
        added = OTHER.format(name="z9").replace("position", "speech").replace("chapter", "voice")
        printed = self.compare(METHOD.format(name="m0", extra="") + added)
        self.assertIn("only in 2: z9 (4 lines)", printed)

    def test_an_unrelated_class_is_no_clear_match(self):
        self.write("10.8", {"com/flyersoft/books/Epub": METHOD.format(name="startCSS", extra="")})
        self.write("11.0", {"a/b": OTHER.format(name="a")})
        self.write("12.0", {"c/d": OTHER.format(name="a")})
        self.assertIn("## books/Epub (a/b, 0% alike, no clear match) -> c/d", self.run_comparison("11.0", "12.0"))

    def test_a_name_that_is_not_certain_gets_a_question_mark(self):
        self.write("10.8", {"com/flyersoft/books/Epub": METHOD.format(name="startCSS", extra="")})
        self.write("11.0", {"F2/e": METHOD.format(name="m0", extra="") + METHOD.format(name="m1", extra="")})
        self.write("12.0", {"G3/f": METHOD.format(name="n1", extra=EXTRA)})
        self.assertIn("startCSS? = m0", self.run_comparison("11.0", "12.0"))

    def test_finds_the_classes_of_an_obfuscated_old_version_through_the_last_readable_one(self):
        self.write("10.8", {"com/flyersoft/books/Epub":
                            METHOD.format(name="startCSS", extra="") + OTHER.format(name="turn")})
        self.write("11.0", {"a/b": OTHER.format(name="a"),
                            "F2/e": METHOD.format(name="m0", extra="") + OTHER.format(name="b")})
        self.write("12.0", {"G3/f": METHOD.format(name="n1", extra=EXTRA) + OTHER.format(name="c")})
        for name in ("books/Epub", "com/flyersoft/books/Epub"):
            printed = self.run_comparison("11.0", "12.0", name)
            self.assertIn(f"## {name} (F2/e, 100% alike) -> G3/f", printed)
            self.assertIn("startCSS = m0 (5 lines) -> n1 (6 lines)", printed)

    def test_a_method_that_is_only_renamed_is_among_the_same(self):
        self.assertIn("  same: startCSS -> m0, turn -> b\n", self.compare(METHOD.format(name="m0", extra="")))


if __name__ == "__main__":
    unittest.main()
