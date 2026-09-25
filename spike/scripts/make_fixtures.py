#!/usr/bin/env python3
"""Generate ReadFlow spike fixtures: sample.pdf, sample.epub, sample.docx.
Run: python make_fixtures.py   (writes ../fixtures/)"""
import os
import zipfile
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "fixtures"
OUT.mkdir(exist_ok=True)


# ---------- PDF: 10 pages, extractable text, outline (TOC) ----------
def make_pdf(path: Path, chapters: int = 10):
    objs = {}  # num -> bytes body (without "N 0 obj" wrapper)

    def esc(s: str) -> str:
        return s.replace("\\", r"\\").replace("(", r"\(").replace(")", r"\)")

    font_obj = 3
    page_objs = []          # object numbers of pages
    content_objs = []
    outline_items = []      # object numbers of outline items
    next_obj = 4

    # reserve: 1 catalog, 2 pages, 3 font, then per chapter: page + content,
    # then outlines root + items
    for i in range(chapters):
        page_num = next_obj
        content_num = next_obj + 1
        next_obj += 2
        page_objs.append(page_num)
        content_objs.append(content_num)

    outlines_root = next_obj
    next_obj += 1
    for i in range(chapters):
        outline_items.append(next_obj)
        next_obj += 1

    lines = [
        "BT /F1 20 Tf 72 720 Td (Chapter %d - ReadFlow Spike) Tj ET" % 1,
    ]
    # build content streams
    for i in range(chapters):
        content = []
        y = 720
        content.append("BT /F1 20 Tf 72 %d Td (Chapter %d - ReadFlow Spike) Tj ET" % (y, i + 1))
        y -= 40
        content.append("BT /F1 12 Tf 72 %d Td (This is page %d of the spike fixture.) Tj ET" % (y, i + 1))
        y -= 24
        for para in range(6):
            text = esc(
                "Paragraph %d of chapter %d. Lorem ipsum dolor sit amet, consectetur "
                "adipiscing elit, sed do eiusmod tempor incididunt ut labore et dolore "
                "magna aliqua. Number %d." % (para + 1, i + 1, para + 1)
            )
            content.append("BT /F1 11 Tf 72 %d Td (%s) Tj ET" % (y, text))
            y -= 16
        objs[content_num_placeholder := content_objs[i]] = "\n".join(content).encode("latin-1")
        objs[page_objs[i]] = (
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
            "/Resources << /Font << /F1 %d 0 R >> >> /Contents %d 0 R >>"
            % (font_obj, content_objs[i])
        ).encode("latin-1")

    kids = " ".join("%d 0 R" % p for p in page_objs)
    objs[2] = ("<< /Type /Pages /Kids [%s] /Count %d >>" % (kids, chapters)).encode("latin-1")
    objs[3] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
    objs[1] = (
        "<< /Type /Catalog /Pages 2 0 R /Outlines %d 0 R /PageMode /UseOutlines >>"
        % outlines_root
    ).encode("latin-1")

    # outline root + items (one per chapter, Dest -> page)
    objs[outlines_root] = (
        "<< /Type /Outlines /First %d 0 R /Last %d 0 R /Count %d >>"
        % (outline_items[0], outline_items[-1], chapters)
    ).encode("latin-1")
    for i, item in enumerate(outline_items):
        prev_ref = "%d 0 R" % outline_items[i - 1] if i > 0 else ""
        next_ref = "%d 0 R" % outline_items[i + 1] if i < chapters - 1 else ""
        dest = "[%d 0 R /XYZ null null null]" % page_objs[i]
        body = "<< /Title (Chapter %d) /Parent %d 0 R /Dest %s" % (i + 1, outlines_root, dest)
        if prev_ref:
            body += " /Prev " + prev_ref
        if next_ref:
            body += " /Next " + next_ref
        body += " >>"
        objs[item] = body.encode("latin-1")

    # serialize with xref
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for num in sorted(objs):
        offsets[num] = len(out)
        out += ("%d 0 obj\n" % num).encode("latin-1")
        out += objs[num]
        out += b"\nendobj\n"
    xref_pos = len(out)
    max_obj = max(objs)
    out += ("xref\n0 %d\n" % (max_obj + 1)).encode("latin-1")
    out += b"0000000000 65535 f \n"
    for num in range(1, max_obj + 1):
        out += ("%010d 00000 n \n" % offsets[num]).encode("latin-1")
    out += (
        "trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"
        % (max_obj + 1, xref_pos)
    ).encode("latin-1")
    path.write_bytes(bytes(out))


# ---------- EPUB: 3 chapters, EPUB3 nav ----------
def make_epub(path: Path):
    container_xml = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""
    content_opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid" xml:lang="en">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:readflow-spike-epub-0001</dc:identifier>
    <dc:title>Spike Sample Book</dc:title>
    <dc:creator>Spike Author</dc:creator>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2026-09-24T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="css" href="style.css" media-type="text/css"/>
    <item id="ch1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="chapter2.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch3" href="chapter3.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="ch1"/>
    <itemref idref="ch2"/>
    <itemref idref="ch3"/>
  </spine>
</package>
"""
    nav = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><title>Contents</title></head>
<body>
  <nav epub:type="toc" id="toc">
    <h1>Table of Contents</h1>
    <ol>
      <li><a href="chapter1.xhtml">Chapter 1: Beginnings</a></li>
      <li><a href="chapter2.xhtml">Chapter 2: The Journey</a></li>
      <li><a href="chapter3.xhtml">Chapter 3: The End (For Now)</a></li>
    </ol>
  </nav>
</body>
</html>
"""
    style = "body { font-family: serif; line-height: 1.5; margin: 1em; }\nh1 { margin-top: 0; }\n"

    def chapter(title: str, num: int) -> str:
        paras = []
        for p in range(10):
            paras.append(
                "<p>This is paragraph %d of %s. It exists so that the book has enough "
                "content for reading positions, search hits, and speed-reading windows. "
                "The quick brown fox jumps over the lazy dog, again and again.</p>"
                % (p + 1, title)
            )
        return (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<!DOCTYPE html>\n'
            '<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">\n'
            "<head><title>%s</title><link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>\n"
            "<body>\n<h1>%s</h1>\n%s\n</body>\n</html>\n" % (title, title, "\n".join(paras))
        )

    with zipfile.ZipFile(path, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), "application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", container_xml, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/content.opf", content_opf, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/nav.xhtml", nav, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/style.css", style, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/chapter1.xhtml", chapter("Chapter 1: Beginnings", 1), compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/chapter2.xhtml", chapter("Chapter 2: The Journey", 2), compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("OEBPS/chapter3.xhtml", chapter("Chapter 3: The End (For Now)", 3), compress_type=zipfile.ZIP_DEFLATED)


# ---------- DOCX: headings, lists, bold, tables ----------
def make_docx(path: Path):
    content_types = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>
"""
    rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>
"""
    doc_rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>
"""
    styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:styleId="Normal" w:default="1">
    <w:name w:val="Normal"/><w:qFormat/>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Title">
    <w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:qFormat/>
    <w:rPr><w:b/><w:sz w:val="48"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading1">
    <w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:qFormat/>
    <w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading2">
    <w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:qFormat/>
    <w:pPr><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/></w:rPr>
  </w:style>
</w:styles>
"""
    body = []
    body.append('<w:p><w:pPr><w:pStyle w:val="Title"/></w:pPr><w:r><w:t>Spike Sample Document</w:t></w:r></w:p>')
    body.append('<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Author:</w:t></w:r><w:r><w:t xml:space="preserve"> Spike Author</w:t></w:r></w:p>')
    for h in range(1, 4):
        body.append(
            '<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>'
            "<w:r><w:t>Section %d</w:t></w:r></w:p>" % h
        )
        body.append(
            '<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr>'
            "<w:r><w:t>Details of section %d</w:t></w:r></w:p>" % h
        )
        for p in range(4):
            body.append(
                "<w:p><w:r><w:t>This is paragraph %d of section %d. It is plain text used to "
                "exercise conversion: headings, bold text, lists and tables follow in the "
                "document so the DOCX spike can prove reading-grade fidelity.</w:t></w:r></w:p>"
                % (p + 1, h)
            )
            body.append(
                "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Bold run in section %d.</w:t></w:r></w:p>" % h
            )
    # table
    body.append(
        '<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/></w:tblPr>'
        "<w:tr><w:tc><w:p><w:r><w:t>Cell A1</w:t></w:r></w:p></w:tc>"
        "<w:tc><w:p><w:r><w:t>Cell B1</w:t></w:r></w:p></w:tc></w:tr>"
        "<w:tr><w:tc><w:p><w:r><w:t>Cell A2</w:t></w:r></w:p></w:tc>"
        "<w:tc><w:p><w:r><w:t>Cell B2</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
    )
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        "<w:body>%s<w:sectPr/></w:body></w:document>" % "".join(body)
    )
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", content_types)
        z.writestr("_rels/.rels", rels)
        z.writestr("word/_rels/document.xml.rels", doc_rels)
        z.writestr("word/styles.xml", styles)
        z.writestr("word/document.xml", document)


if __name__ == "__main__":
    make_pdf(OUT / "sample.pdf", chapters=10)
    make_epub(OUT / "sample.epub")
    make_docx(OUT / "sample.docx")
    for f in sorted(OUT.iterdir()):
        print(f"{f.name}: {f.stat().st_size} bytes")
