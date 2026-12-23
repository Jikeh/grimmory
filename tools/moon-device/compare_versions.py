"""Compare two decompiled Moon+ versions, for the classes the Moon+ sync relies on (see DECOMPILE.md).

    uv run python compare_versions.py <old version folder> <new version folder> [class ...]

Both folders hold apktool's output in `moon_apktool`. Newer versions are obfuscated: classes and methods are renamed,
but strings, numbers and Android calls stay. So a class is matched to the one with the most of those in common, then
its methods the same way, and for each method the strings, numbers and calls that differ are printed. An empty
difference doesn't prove a method unchanged (a turned-around condition doesn't show); a difference is where to read.
A method marked "no clear match" was compared with one that is probably another: find it by hand.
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
staticlayout/HtmlToSpannedConverter staticlayout/MyHtml components/CSS
moonreaderp/ActivityTxt moonreaderp/PrefChapters moonreaderp/PrefEditNote
org/ccil/cowan/tagsoup/Parser org/ccil/cowan/tagsoup/HTMLScanner org/ccil/cowan/tagsoup/HTMLSchema
""".split()
PACKAGE = "com/flyersoft/"
CLEAR_MATCH = 0.7
LIBRARIES = ("android", "androidx", "kotlin", "kotlinx", "okhttp3", "okio", "com/google", "io", "javax")
FRAMEWORK_CALL = re.compile(r"L(?:java|android|org/w3c|org/xml)/[\w/$]+;->([\w<>]+)\(")
# Calls that come and go with the compiler, and the numbers it folds or shares.
NOISE = {"0x0", "0x1", "-0x1", "0x2", "<init>", "append", "toString", "iterator", "hasNext", "next", "valueOf",
         "intValue", "longValue", "booleanValue", "size", "get", "add"}


def features(lines):
    """The strings, numbers and framework calls of a method, counted."""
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
    return found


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
        return [f for f in a if f.split(" ", 1)[1] not in NOISE
                and (f not in b if f.startswith("number") else a[f] > b[f])]
    return only(old, new), only(new, old)


def compare(old_methods, new_methods):
    weigh = weights([found for _, _, found in new_methods])
    weighed = [(method, weigh(method[2])) for method in new_methods]
    for name, length, found in old_methods:
        if sum(found.values()) < 4:
            continue  # nothing to recognise it by
        wanted = weigh(found)
        score, (new_name, new_length, new_found) = max(
            ((similarity(wanted, other), method) for method, other in weighed), key=lambda match: match[0])
        gone, added = difference(found, new_found)
        if gone or added:
            unsure = "" if score >= CLEAR_MATCH else ", no clear match"
            yield f"{name} ({length} lines) -> {new_name} ({new_length} lines), {score:.0%} alike{unsure}", gone, added


def main(old_version, new_version, *names):
    old_classes, new_classes = read_classes(old_version), read_classes(new_version)
    for name in names or CLASSES:
        path = name if name in old_classes else PACKAGE + name
        if path not in old_classes:
            print(f"## {name}: not in {old_version}")
            continue
        score, new_path = match_class(old_classes[path], new_classes)
        print(f"## {name} -> {new_path}, {score:.0%} alike")
        for method, gone, added in compare(old_classes[path], new_classes[new_path]):
            print("  " + method)
            for label, listed in (("only old", gone), ("only new", added)):
                if listed:
                    print(f"      {label}: " + "; ".join(listed[:12]) + ("; …" if len(listed) > 12 else ""))


if __name__ == "__main__":
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    sys.stdout.reconfigure(encoding="utf-8")
    main(*sys.argv[1:])
