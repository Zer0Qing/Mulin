#!/usr/bin/env python3
"""Build a bounded text index with original paragraph and cell locations."""

import html
from pathlib import Path, PurePosixPath
import re
import sys
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZipFile


WORD = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
SHEET = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"
OFFICE_REL = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}"
REL = "{http://schemas.openxmlformats.org/package/2006/relationships}"
MAX_ENTRY_BYTES = 12 * 1024 * 1024
MAX_XML_BYTES = 48 * 1024 * 1024
MAX_INDEX_BYTES = 3 * 1024 * 1024
MAX_SECTIONS = 15_000
CELL = re.compile(r"^[A-Z]{1,3}[1-9][0-9]{0,6}$")
UNSAFE_XML = re.compile(r"<!\s*(?:DOCTYPE|ENTITY)\b", re.IGNORECASE)
UNSAFE_MARKDOWN = re.compile(r"([\\`*_[\]#!|~])")


class InputLimit(Exception):
    pass


class DocumentXml:
    def __init__(self, archive):
        self.archive = archive
        self.names = set(archive.namelist())
        if len(archive.infolist()) > 4096:
            raise InputLimit("archive has too many entries")
        if len(self.names) != len(archive.infolist()):
            raise ValueError("archive repeats an entry")
        self.remaining = MAX_XML_BYTES

    def read(self, path):
        entry = self.archive.getinfo(path)
        limit = min(self.remaining, MAX_ENTRY_BYTES)
        if entry.file_size > limit:
            raise InputLimit("document XML exceeds the reading limit")
        with self.archive.open(entry) as stream:
            data = stream.read(limit + 1)
        if len(data) > limit:
            raise InputLimit("document XML exceeds the reading limit")
        self.remaining -= len(data)
        encoding = "utf-16" if data.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
        raw = data.decode(encoding)
        if UNSAFE_XML.search(raw):
            raise ValueError("DTD declarations are unsupported")
        return ET.fromstring(raw)


def literal(text):
    return UNSAFE_MARKDOWN.sub(r"\\\1", html.escape(" ".join(text.split()), quote=False))


def word_sections(document):
    root = document.read("word/document.xml")
    body = root.find(WORD + "body")
    if body is None:
        raise ValueError("missing Word body")
    for index, paragraph in enumerate(body.iter(WORD + "p"), start=1):
        # Count empty and table paragraphs as well, to preserve document positions.
        fragments = []
        for child in paragraph.iter():
            if child.tag == WORD + "t":
                fragments.append(child.text or "")
            elif child.tag in (WORD + "tab", WORD + "br"):
                fragments.append(" ")
        text = literal("".join(fragments))
        if text:
            yield f"## Paragraph {index}\n\n{text}\n\n"


def strings(document):
    key = "xl/sharedStrings.xml"
    if key not in document.names:
        return []
    return [
        "".join(part.text or "" for part in item.iter(SHEET + "t"))
        for item in document.read(key).findall(SHEET + "si")
    ]


def worksheet_path(target):
    joined = PurePosixPath(target[1:]) if target.startswith("/") else PurePosixPath("xl") / target
    parts = joined.parts
    if len(parts) != 3 or parts[:2] != ("xl", "worksheets") or not parts[-1].endswith(".xml"):
        raise ValueError("invalid worksheet location")
    return str(joined)


def spreadsheet_sections(document):
    relationships = document.read("xl/_rels/workbook.xml.rels")
    routes = {}
    for element in relationships.findall(REL + "Relationship"):
        if element.attrib.get("Type", "").endswith("/worksheet") and element.attrib.get("TargetMode") != "External":
            routes[element.attrib["Id"]] = worksheet_path(element.attrib["Target"])
    lookup = strings(document)
    workbook = document.read("xl/workbook.xml")
    for sheet in workbook.findall(f"{SHEET}sheets/{SHEET}sheet"):
        if sheet.attrib.get("state", "visible") != "visible":
            continue
        key = routes.get(sheet.attrib.get(OFFICE_REL + "id"))
        if not key:
            continue
        title = literal(sheet.attrib.get("name", "Sheet"))
        grid = document.read(key)
        for row in grid.findall(f"{SHEET}sheetData/{SHEET}row"):
            cells = []
            for cell in row.findall(SHEET + "c"):
                address = cell.attrib.get("r", "")
                if not CELL.fullmatch(address):
                    continue
                kind = cell.attrib.get("t", "")
                raw = cell.findtext(SHEET + "v", "")
                if kind == "s":
                    if not raw.isdecimal() or int(raw) >= len(lookup):
                        raise ValueError("unknown shared string")
                    raw = lookup[int(raw)]
                elif kind == "inlineStr":
                    raw = "".join(part.text or "" for part in cell.iter(SHEET + "t"))
                formula = cell.findtext(SHEET + "f", "")
                text = literal(raw) or (f"={literal(formula)}" if formula else "")
                if text:
                    cells.append((address, text))
            if cells:
                first, last = cells[0][0], cells[-1][0]
                scope = first if first == last else f"{first}:{last}"
                contents = "".join(f"- {address} · {text}\n" for address, text in cells)
                yield f"## {title} · {scope}\n\n{contents}\n"


def build(source, destination):
    read_sections = {".docx": word_sections, ".xlsx": spreadsheet_sections}[source.suffix.lower()]
    title = "# Source index\n\n"
    truncated = "\n> Index stopped at its size limit. The original file has the remaining content.\n"
    budget = MAX_INDEX_BYTES - len(title.encode()) - len(truncated.encode())
    with ZipFile(source) as archive, destination.open("x", encoding="utf-8", newline="\n") as output:
        output.write(title)
        count = 0
        for section in read_sections(DocumentXml(archive)):
            size = len(section.encode())
            if count >= MAX_SECTIONS or size > budget:
                if count == 0:
                    raise InputLimit("the first section exceeds the index limit")
                output.write(truncated)
                break
            output.write(section)
            budget -= size
            count += 1
        if count == 0:
            raise ValueError("no indexable content")


if __name__ == "__main__":
    try:
        build(Path(sys.argv[1]), Path(sys.argv[2]))
    except InputLimit as error:
        print(error, file=sys.stderr)
        raise SystemExit(3)
    except (BadZipFile, ET.ParseError, UnicodeError, KeyError, ValueError):
        print("Document contents could not be indexed", file=sys.stderr)
        raise SystemExit(4)
