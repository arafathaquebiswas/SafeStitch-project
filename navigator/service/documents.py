"""Render the exact drawing under review and produce printable equipment documents."""
import io
import math
import threading
import warnings
from html import escape

import pymupdf
import segno
from PIL import Image, ImageOps

from common import show_date


pdf_lock = threading.Lock()


IMAGE_SIGNATURES = (b"\x89PNG\r\n\x1a\n", b"\xff\xd8\xff")


def is_pdf(data):
    return data.startswith(b"%PDF")


def plan_document(data):
    """The uploaded floor plan as a PDF. Evacuation plans are often PNG or JPEG pictures; those become a one-page PDF."""
    if not data or len(data) > 12 * 1024 * 1024:
        raise ValueError("Choose a PDF, PNG or JPEG floor plan up to 12 MB.")
    if is_pdf(data):
        return data
    if not data.startswith(IMAGE_SIGNATURES):
        raise ValueError("Choose a PDF, PNG or JPEG floor plan.")
    try:
        with warnings.catch_warnings(), Image.open(io.BytesIO(data)) as picture:
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            if picture.width * picture.height > 45_000_000:
                raise ValueError("Choose a smaller image.")
            upright = ImageOps.exif_transpose(picture).convert("RGBA")
            upright.thumbnail((4000, 4000))
            flat = Image.new("RGB", upright.size, "white")
            flat.paste(upright, mask=upright.split()[-1])   # transparent areas become white paper
            out = io.BytesIO()
            flat.save(out, "PNG")
    except (OSError, Image.DecompressionBombError, Image.DecompressionBombWarning) as exc:
        raise ValueError("This image could not be read. Choose a PNG or JPEG.") from exc
    with pdf_lock, pymupdf.open(stream=out.getvalue(), filetype="png") as picture_doc:
        return picture_doc.convert_to_pdf()


def floor_page(data, number):
    if not data or len(data) > 12 * 1024 * 1024:
        raise ValueError("Choose a PDF up to 12 MB.")
    try:
        with pdf_lock, pymupdf.open(stream=data, filetype="pdf") as doc:
            if not doc.is_pdf or doc.needs_pass or not 1 <= number <= doc.page_count:
                raise ValueError("Choose an unlocked PDF and a page that exists.")
            page = doc[number - 1]
            span = max(page.rect.width, page.rect.height)
            if not math.isfinite(span) or span <= 0:
                raise ValueError("This page has no visible drawing.")
            pix = page.get_pixmap(matrix=pymupdf.Matrix(1600 / span, 1600 / span),
                                  colorspace=pymupdf.csRGB, alpha=False)
            return pix.tobytes("png"), pix.width, pix.height
    except (RuntimeError, pymupdf.FileDataError) as exc:
        raise ValueError("This file could not be read as a PDF.") from exc


def photo(file):
    if not file or not file.filename:
        return None
    data = file.read(12 * 1024 * 1024 + 1)
    if len(data) > 12 * 1024 * 1024:
        raise ValueError("Choose a photo up to 12 MB.")
    try:
        with warnings.catch_warnings(), Image.open(io.BytesIO(data)) as image:
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            if image.width * image.height > 45_000_000:
                raise ValueError("Choose a smaller photo.")
            image.thumbnail((1600, 1600))
            image = ImageOps.exif_transpose(image).convert("RGB")
            out = io.BytesIO()
            image.save(out, "JPEG", quality=82)
            return out.getvalue()
    except (OSError, Image.DecompressionBombError, Image.DecompressionBombWarning) as exc:
        raise ValueError("Choose a readable photo, such as a JPEG or PNG.") from exc


def paragraphs(text):
    return "<p>" + "<br>".join(escape(line) for line in text.splitlines()) + "</p>"


def pdf_text(title, fields, body, image=None):
    import base64
    content = "<h1>" + escape(title) + "</h1>"
    for key, value in fields:
        content += "<p><b>" + escape(key) + "</b><br>" + escape(str(value)) + "</p>"
    content += body
    if image:
        encoded = base64.b64encode(image).decode("ascii")
        with Image.open(io.BytesIO(image)) as picture:
            scale = min(350 / picture.width, 400 / picture.height, 1)
            width = max(1, round(picture.width * scale))
        content += '<h2>Inspection photo</h2><img width="' + str(width) + '" src="data:image/jpeg;base64,' + encoded + '">'
    stream = io.BytesIO()
    with pdf_lock:
        story = pymupdf.Story(content, user_css="body{font-family:sans-serif;font-size:11pt;color:#1c3935}h1{color:#155b50}p{margin:0 0 9pt}")
        writer = pymupdf.DocumentWriter(stream)
        page = pymupdf.paper_rect("a4")
        box = page + (40, 38, -40, -42)
        more = True
        while more:
            device = writer.begin_page(page)
            more, _ = story.place(box)
            story.draw(device)
            writer.end_page()
        writer.close()
    return stream.getvalue()


def manual_pdf(asset, campus):
    return pdf_text(asset["name"], [
        ("Institution", campus), ("Equipment ID", asset["code"]), ("Location", asset["location"]),
        ("Purchase date", show_date(asset["purchased"])), ("Expiry date", show_date(asset["expiry"]) or "Not specified"),
        ("Next inspection", show_date(asset["service"]) or "Not specified"),
    ], "<h2>Operating instructions</h2>" + paragraphs(asset["manual"]))


def label_pdf(asset, manual_url):
    matrix = list(segno.make_qr(manual_url, error="m").matrix_iter(border=4, scale=1))
    with pdf_lock, pymupdf.open() as doc:
        page = doc.new_page(width=245, height=261)
        page.insert_htmlbox(pymupdf.Rect(8, 5, 237, 42), "<b>" + escape(asset["name"]) + "</b>")
        step = 170 / len(matrix)
        ink = page.new_shape()
        for y, row in enumerate(matrix):
            for x, dark in enumerate(row):
                if dark:
                    left, top = 37 + x * step, 43 + y * step
                    ink.draw_rect(pymupdf.Rect(left, top, left + step + .03, top + step + .03))
        ink.finish(color=None, fill=(0, 0, 0))
        ink.commit()
        page.insert_htmlbox(pymupdf.Rect(12, 215, 233, 255),
                            "<b>" + escape(asset["code"]) + "</b><br>Scan for equipment manual")
        return doc.tobytes(deflate=True)
