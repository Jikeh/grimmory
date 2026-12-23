# Reading Moon+'s code: decompiling a new version

What Moon+ does with its sync files is mostly known from its decompiled code. When the phone gets a new Moon+ version,
decompile it and compare it with the last one before relying on the old findings.

The decompiled code stays **outside the repository** (on this PC in `C:\Users\Eddy\Downloads\moonreadersource\`, one
folder per version). Never copy any of it in here: docs and tests name the class and method.

## Steps

`<folder>` is the folder above, with forward slashes. Everything runs in Docker without network access, except the
download in step 1.

1. Once: `just device setup-decompiler <folder>` downloads jadx 1.5.6 and apktool 3.0.2 and checks their SHA-256.
2. Get the APK as **one file** and put it in `<folder>/<version>/`. The versions so far came as "antisplit" APKs, the
   parts of a split app merged into one. The phone's version: `just device smoke`.
3. `just device decompile <folder> <version>` (about a minute) gives
   - `sources/`: Java from jadx, for reading. "finished with errors" is normal: a few methods fail;
   - `moon_apktool/`: the bytecode (smali), for comparing and for whatever jadx gets wrong;
   - `resources/`: layouts and texts.
4. `just device compare-versions <folder> <old> <new>` (under a minute) finds each class the sync relies on in
   the new version and lists the methods whose strings, numbers or Android calls differ. Add class names (`books/Epub`)
   to compare only those. Classes go by their 10.8 names, whatever the old version is: the script finds them through
   `<folder>/10.8`, so **keep that folder**. The methods of an obfuscated old version show both names
   (`startCSS = m0`; `?` after a name that isn't certain), except those with too little to recognise them by.
5. Read each listed method in both versions if it is one that `docs/moon-sync/moon-format-reference.md`,
   `EmulatedMoonReaderTest` or `MoonRender` names. Most of the list is noise: other features, and calls such as
   `getString` that only look new because the compiler names another class. Also read the methods that matter most
   even when they are under "same" (a turned-around condition or a 0 that became a 1 doesn't show): `Sync`,
   `BookDb.importNotesFromText`, `A.createSplitHtmls`, `ActivityTxt.saveLastPostion` and
   `showHintForCloudPositionSync`.
6. For a real change: a test first, then the code, then the format reference. Say which version does what.

## Traps

- **jadx can be wrong without saying so.** It has left a stub for a method and turned a loop around. When something
  looks odd or matters, read the smali.
- **From 11.0 on the code is obfuscated** (R8). `Sync`, `ActivityTxt`, `PDFReader` and `MRTextView` keep their class
  names; the rest is renamed, differently in each version, so step 4 prints the names.
- **"No clear match"** in step 4 means that the method was compared with one that may be another: the compiler has
  changed its shape or put it into its caller, or two methods look the same. **"Not compared"** lists the methods with
  too few strings, numbers and Android calls to recognise, **"only in"** the new version's methods that none of the
  old ones matches: new code, code moved out of an old method, or one whose old counterpart is "not compared". Find
  those that matter by hand, from their callers (`BookDb.confirmNoteNotExistAgain`, which `importNotesFromText` calls,
  is `T2.j.m` in 11.0).
- **Names that differ only in case** (`k$p`, `k$P`) overwrite each other on Windows. The recipe lets apktool write to
  the Windows folder itself, which then calls the second one `k$P.1`. Don't copy its output there from Linux.

## Classes in 11.0

| Until 10.8 (`com.flyersoft.…`) | 11.0 |
|---|---|
| `components.cloud.Sync`, `moonreaderp.ActivityTxt`, `books.PDFReader`, `staticlayout.MRTextView` | same |
| `components.cloud.Cloud` / `Gdrive` | `components.cloud.a` / `d` |
| `tools.A` / `T` / `BookDb` | `T2.g` / `T2.n` / `T2.j` |
| `books.Epub` / `BaseEBook` / `Mobi` | `F2.e` / `F2.a` / `F2.i` |
| `staticlayout.HtmlToSpannedConverter` / `MyHtml` | `staticlayout.c` / `d` |
| `components.CSS` | `I2.a` |
| `moonreaderp.PrefChapters` / `PrefEditNote` | `moonreaderp.a` / `g` |
| `org.ccil.cowan.tagsoup.Parser` / `HTMLScanner` / `HTMLSchema` | `s8.g` / `s8.e` / `s8.f` |

## 10.8 → 11.0 (compared on 2026-12-23)

Sync, Drive, notes, positions, the jump prompt, chapter lists, chapter splitting, MOBI and the HTML parser: no change
in behaviour found. Three changes in the rendered text, all in the format reference: title pages, unquoted `@import`s and
the size attributes of images. With the book's styles off **and** its alignment off (not the
default, and not modelled), 11.0 also ignores `<center>` and no longer centres titles.
