"""Makes page-ends.epub, in which a browser says of things far on in a file that they are on its first page: what a stylesheet hides, and the line
breaks after a column break in a long paragraph. Usage: python make_page_ends.py <book>"""
import sys
import zipfile

SENTENCE = 'The quick brown fox jumps over the lazy dog, and the dog sleeps on. '
PARAGRAPHS = [f'<p>Paragraph {i}. {SENTENCE * 5}</p>' for i in range(1, 41)]
HIDDEN = [*PARAGRAPHS[:36], '<hr class="none"/><p class="none">Nobody sees this.</p>', *PARAGRAPHS[36:]]
POEMS = [*PARAGRAPHS[:3], *('<p>' + ''.join(f'Line {i} of poem {n}, <br/>\n' for i in range(1, 61)) + '</p>' for n in range(1, 7))]

CONTAINER = '''<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
<rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'''
OPF = '''<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Where pages end</dc:title><dc:language>en</dc:language><dc:identifier id="id">page-ends</dc:identifier></metadata>
<manifest><item id="hidden" href="hidden.xhtml" media-type="application/xhtml+xml"/><item id="poems" href="poems.xhtml" media-type="application/xhtml+xml"/>
<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest>
<spine toc="ncx"><itemref idref="hidden"/><itemref idref="poems"/></spine></package>'''
NCX = '''<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
<navPoint id="hidden" playOrder="1"><navLabel><text>Hidden</text></navLabel><content src="hidden.xhtml"/></navPoint>
<navPoint id="poems" playOrder="2"><navLabel><text>Poems</text></navLabel><content src="poems.xhtml"/></navPoint></navMap></ncx>'''


def page(title, parts):
    return ('<?xml version="1.0" encoding="utf-8"?>\n<html xmlns="http://www.w3.org/1999/xhtml"><head><title>' + title
            + '</title><style>.none { display: none }</style></head><body><h1>' + title + '</h1>' + ''.join(parts) + '</body></html>')


def main(book):
    with zipfile.ZipFile(book, 'w') as epub:
        for name, text in (('mimetype', 'application/epub+zip'), ('META-INF/container.xml', CONTAINER), ('content.opf', OPF), ('toc.ncx', NCX),
                           ('hidden.xhtml', page('Hidden', HIDDEN)), ('poems.xhtml', page('Poems', POEMS))):
            entry = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))  # the same file every time, on any system
            entry.create_system = 0
            entry.compress_type = zipfile.ZIP_STORED if name == 'mimetype' else zipfile.ZIP_DEFLATED
            epub.writestr(entry, text)


if __name__ == '__main__':
    main(sys.argv[1])
