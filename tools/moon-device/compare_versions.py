"""Compare two decompiled Moon+ versions, for the classes the Moon+ sync relies on (see DECOMPILE.md).

    uv run python compare_versions.py <old version folder> <new version folder> [class ...]

Both folders hold apktool's output in `moon_apktool`. Newer versions are obfuscated: classes and methods are renamed,
but strings, numbers and Android calls stay. So a class is matched to the one with the most of those in common, then
its methods one to one the same way, and for each method the strings, numbers and calls that differ are printed.

Classes go by their names in 10.8, the last version that has them. Those of an obfuscated old version, and the names of
its methods, are found through the `10.8` folder next to it; a "?" follows a name that is not certain.

A method under "same" has the same strings, numbers and calls in both versions. That doesn't prove it unchanged: a
turned-around condition, a 0, 1 or 2 and how often a number occurs don't show. Find by hand what is marked "no clear
match" (it may have been compared with another), has "no match", or is "not compared" (it has too little to recognise
it by).
"""

import math
import re
import sys
from collections import Counter
from pathlib import Path

CLASSES = """
components/cloud/Sync components/cloud/Cloud components/cloud/Gdrive
tools/BookDb tools/A tools/T
books/Epub books/BaseEBook books/Mobi books/PDFReader
staticlayout/HtmlToSpannedConverter staticlayout/MyHtml staticlayout/MRTextView components/CSS
moonreaderp/ActivityTxt moonreaderp/PrefChapters moonreaderp/PrefEditNote
org/ccil/cowan/tagsoup/Parser org/ccil/cowan/tagsoup/HTMLScanner org/ccil/cowan/tagsoup/HTMLSchema
""".split()
PACKAGE = "com/flyersoft/"
NAMED_VERSION = "10.8"
CLEAR_MATCH = 0.7
CLEAR_LEAD = 0.05  # over the next best
ENOUGH_FEATURES = 3
SHORT_METHOD = 10  # lines
LIBRARIES = ("android", "androidx", "kotlin", "kotlinx", "okhttp3", "okio", "com/google", "io", "javax")
FRAMEWORK_CALL = re.compile(r"L(?:java|android|org/w3c|org/xml)/[\w/$]+;->([\w<>]+)\(")
# Calls that come and go with the compiler (it rewrites loops, too), and the numbers it folds or shares.
NOISE = {"0x0", "0x1", "-0x1", "0x2", "<init>", "append", "toString", "iterator", "hasNext", "next", "valueOf",
         "intValue", "longValue", "booleanValue", "size", "get", "add"}


def features(lines):
    """The strings, numbers and framework calls of a method that say something, counted."""
    found = Counter()
    for line in map(str.strip, lines):
        operation = line.split(" ", 1)[0]
        if operation.startswith("const-string"):
            found["string " + line.split(",", 1)[1].strip()] += 1
        elif operation.startswith("const") and not operation.startswith("const-class"):
            found["number " + line.split(",", 1)[1].split("#")[0].strip()] += 1
        elif "/lit" in operation:
            found["number " + line.rsplit(",", 1)[1].strip()] += 1
        elif operation.startswith("invoke") and (call := FRAMEWORK_CALL.search(line)):
            found["call " + call[1]] += 1
    return Counter({f: n for f, n in found.items() if f.split(" ", 1)[1] not in NOISE})


def methods(file):
    """(name, length, features) of each method of a smali file."""
    name, body = None, []
    for line in file.read_text(encoding="utf-8", errors="replace").split("\n"):
        if line.startswith(".method"):
            name, body = line.split(" ")[-1].split("(")[0], []
        elif line.startswith(".end method"):
            yield name, len(body), features(body)
        else:
            body.append(line)


def read_classes(version):
    """Every class that isn't a known library's, with its inner classes, by its path without `.smali`."""
    classes = {}
    for root in sorted((Path(version) / "moon_apktool").glob("smali*")):
        for file in root.rglob("*.smali"):
            path = file.relative_to(root).with_suffix("").as_posix()
            if not path.startswith(tuple(library + "/" for library in LIBRARIES)):
                outer, _, inner = path.partition("$")
                classes.setdefault(outer, []).extend(
                    (f"{inner}/{name}" if inner else name, length, found) for name, length, found in methods(file))
    if not classes:
        raise SystemExit(f"no apktool output in {version}/moon_apktool")
    return classes


def weights(documents):
    """How much a feature says: the rarer, the more."""
    seen = Counter(feature for found in documents for feature in found)
    count = len(documents)
    return lambda found: {f: (1 + math.log(n)) * math.log(1.5 + count / (1 + seen[f])) for f, n in found.items()}


def similarity(a, b):
    size = math.sqrt(sum(x * x for x in a.values()) * sum(x * x for x in b.values()))
    return sum(x * b.get(f, 0) for f, x in a.items()) / size if size else 0


def match_class(old_methods, new_classes):
    totals = {path: sum((found for _, _, found in own), Counter()) for path, own in new_classes.items()}
    weigh = weights(list(totals.values()))
    wanted = weigh(sum((found for _, _, found in old_methods), Counter()))
    return max((similarity(wanted, weigh(total)), path) for path, total in totals.items())


def difference(old, new):
    """What only one side has; how often the compiler repeats a number says nothing."""
    def only(a, b):
        return [f for f in a if (f not in b if f.startswith("number") else a[f] > b[f])]
    return only(old, new), only(new, old)


def pair(old_methods, new_methods):
    """(old method, new method, how much alike, whether that is clear), one to one, the most alike first."""
    weigh = weights([found for _, _, found in new_methods])
    old, new = ([(method, weigh(method[2])) for method in side if sum(method[2].values()) >= ENOUGH_FEATURES]
                for side in (old_methods, new_methods))
    scores = [[similarity(a, b) for _, b in new] for _, a in old]
    best_of_old = [sorted(row)[-2:] for row in scores]
    best_of_new = [sorted(column)[-2:] for column in zip(*scores)]

    def leads(best, score):
        """Whether the next best, taken by another method or not, is well behind."""
        return len(best) < 2 or score == best[1] and score - best[0] >= CLEAR_LEAD

    ranked = sorted((-score, abs(old[i][0][1] - new[j][0][1]), i, j)
                    for i, row in enumerate(scores) for j, score in enumerate(row) if score)
    paired_old, paired_new = set(), set()
    for negative, _, i, j in ranked:
        if i not in paired_old and j not in paired_new:
            paired_old.add(i)
            paired_new.add(j)
            score = -negative
            clear = score >= CLEAR_MATCH and leads(best_of_old[i], score) and leads(best_of_new[j], score)
            yield old[i][0], new[j][0], score, clear


def names_from(named_methods, old_methods):
    """The readable names of an obfuscated version's methods."""
    return {id(method): f"{named[0]}{'' if clear else '?'} = {method[0]}"
            for named, method, _, clear in pair(named_methods, old_methods) if named[0] != method[0]}


def print_not_compared(title, method_list):
    """The methods with too little to recognise them by; the shortest that say nothing at all are only counted."""
    small = [method for method in method_list if sum(method[2].values()) < ENOUGH_FEATURES]
    named = Counter(method[0] for method in small if method[2] or method[1] >= SHORT_METHOD)
    listed = [name if count == 1 else f"{name} ×{count}" for name, count in sorted(named.items())]
    if short := len(small) - sum(named.values()):
        listed.append(f"{short} shorter than {SHORT_METHOD} lines with nothing to compare")
    if listed:
        print(f"  {title}: " + ", ".join(listed))


def print_methods(old_methods, new_methods, names, new_version):
    def label(method):
        return f"{names.get(id(method), method[0])} ({method[1]} lines)"

    pairs = {id(old): (new, score, clear) for old, new, score, clear in pair(old_methods, new_methods)}
    same = []
    for method in old_methods:
        if id(method) in pairs:
            new, score, clear = pairs[id(method)]
            gone, added = difference(method[2], new[2])
            if gone or added or not clear:
                print(f"  {label(method)} -> {new[0]} ({new[1]} lines), {score:.0%} alike"
                      + ("" if clear else ", no clear match"))
                for side, found in (("only old", gone), ("only new", added)):
                    if found:
                        print(f"      {side}: " + "; ".join(found[:12]) + ("; …" if len(found) > 12 else ""))
            else:
                same.append(f"{names.get(id(method), method[0])} -> {new[0]}")
        elif sum(method[2].values()) >= ENOUGH_FEATURES:
            print(f"  {label(method)}: no match")
    if same:
        print("  same: " + ", ".join(same))
    print_not_compared("not compared", old_methods)
    print_not_compared(f"not compared in {new_version}", new_methods)
    paired = {id(new) for new, _, _ in pairs.values()}
    only_new = [f"{method[0]} ({method[1]} lines)" for method in new_methods
                if id(method) not in paired and sum(method[2].values()) >= ENOUGH_FEATURES]
    if only_new:
        print(f"  only in {new_version}: " + ", ".join(only_new))


def path_of(name, classes):
    return next((path for path in (name, PACKAGE + name) if path in classes), None)


def alike(score):
    return f"{score:.0%} alike" + ("" if score >= CLEAR_MATCH else ", no clear match")


def main(old_version, new_version, *names):
    old_version, new_version = Path(old_version), Path(new_version)
    old_classes, new_classes = read_classes(old_version), read_classes(new_version)
    named_version = old_version.parent / NAMED_VERSION
    named_classes = {}
    if old_version.name != NAMED_VERSION and named_version.exists():
        named_classes = read_classes(named_version)
    for name in names or CLASSES:
        path, named_path, title = path_of(name, old_classes), path_of(name, named_classes), name
        if path is None and named_path is None:
            print(f"## {name}: not in {old_version.name}, and not found through {named_version}")
            continue
        if path is None:
            score, path = match_class(named_classes[named_path], old_classes)
            title = f"{name} ({path}, {alike(score)})"
        old_methods = old_classes[path]
        method_names = names_from(named_classes[named_path], old_methods) if named_path else {}
        score, new_path = match_class(old_methods, new_classes)
        print(f"## {title} -> {new_path}, {alike(score)}")
        print_methods(old_methods, new_classes[new_path], method_names, new_version.name)


if __name__ == "__main__":
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    sys.stdout.reconfigure(encoding="utf-8")
    main(*sys.argv[1:])
