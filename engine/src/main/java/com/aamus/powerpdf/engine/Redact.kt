package com.aamus.powerpdf.engine

import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import java.io.File
import java.util.Date

/**
 * Redaction, as Acrobat's (desktop decisions §46): mark what must go — areas, text, or what Find
 * finds (words, and patterns such as e-mail addresses and Emirates ID numbers) — review the marks
 * (Redact annotations, a red outline), then apply: MuPDF removes the text, blanks the picture
 * pixels and removes the drawings under each mark; the boxes are painted into the page itself;
 * hidden information can be removed too; and a check reports anything still readable under a mark.
 *
 * The result: [signed] says that the file was digitally signed; its signatures no longer hold once it
 * is saved (desktop §80).
 */
data class RedactResult(val areas: Int, val pages: Int, val leftover: Int, val signed: Boolean = false)

/** Finds words or patterns to redact on every page (see [RedactFind]). */
fun PdfDoc.findToRedact(words: List<String>, patterns: Set<RedactPattern>, wholeWords: Boolean): List<RedactHit> =
    (0 until pageCount).flatMap { RedactFind.onPage(it, lines(it), words, patterns, wholeWords) }

/** Adds redaction marks (Redact annotations, a red outline until applied). */
fun PdfDoc.markForRedaction(marks: List<Pair<Int, Box>>, author: String) {
    requireEdit()
    for ((p, boxes) in marks.groupBy({ it.first }, { it.second })) {
        withPdfPage(p) { page ->
            for (b in boxes) {
                // A little room around text, so the tops and tails of letters go too.
                val a = page.newAnnot(PDFAnnotation.TYPE_REDACT)
                a.rect = Rect(b.x0 - 0.5f, b.y0 - 0.5f, b.x1 + 0.5f, b.y1 + 0.5f)
                a.author = author.ifBlank { "HonoPDF" }
                a.creationDate = Date()
                a.update()
            }
        }
    }
    invalidate()
}

/** Every mark waiting to be applied, as (page, box). */
fun PdfDoc.redactionMarks(): List<Pair<Int, Box>> {
    val out = ArrayList<Pair<Int, Box>>()
    for (p in 0 until pageCount) withPdfPage(p) { page ->
        page.annots().forEach { a ->
            if (a.type == PDFAnnotation.TYPE_REDACT) a.rect.let { r -> out.add(p to Box(r.x0, r.y0, r.x1, r.y1)) }
        }
    }
    return out
}

/** Removes the one mark at [box] (as [redactionMarks] gave it). */
fun PdfDoc.removeRedactionMark(pageIndex: Int, box: Box) {
    var num = -1
    withPdfPage(pageIndex) { page ->
        val mark = page.annots().firstOrNull { a ->
            a.type == PDFAnnotation.TYPE_REDACT && a.rect.let { r -> kotlin.math.abs(r.x0 - box.x0) < 1 && kotlin.math.abs(r.y0 - box.y0) < 1 && kotlin.math.abs(r.x1 - box.x1) < 1 && kotlin.math.abs(r.y1 - box.y1) < 1 }
        } ?: throw PdfException(PdfException.Code.BadArguments, "That mark is no longer there.")
        num = annotNumber(page, mark)
        page.deleteAnnotation(mark)
    }
    // What belongs to the mark goes with it: a reply to it, and its pop-up, would otherwise be
    // left answering a mark that is no longer there, and keep it in the file (desktop §102).
    if (num > 0) removeThreads(listOf(num))
    invalidate(listOf(pageIndex))
}

fun PdfDoc.clearRedactionMarks() {
    val marks = ArrayList<Int>()
    for (p in 0 until pageCount) withPdfPage(p) { page ->
        for (a in page.annots().filter { it.type == PDFAnnotation.TYPE_REDACT }) {
            annotNumber(page, a).takeIf { it > 0 }?.let { marks.add(it) }
            page.deleteAnnotation(a)
        }
    }
    // What belongs to the marks goes with them (desktop §102).
    if (marks.isNotEmpty()) removeThreads(marks)
    invalidate()
}

/**
 * Actions that run something, send or fetch data, or open another file — what Acrobat's Remove
 * Hidden Information takes out as "links, actions and JavaScripts". Going to a page (GoTo) and web
 * addresses (URI) stay: they are what a reader sees and follows.
 */
private val RISKY_ACTIONS = setOf("JavaScript", "Launch", "SubmitForm", "ImportData", "Rendition", "GoToE", "GoToR", "Movie", "Sound")

/** Whether an action, or one chained after it (/Next), is risky. */
private fun risky(action: PDFObject, depth: Int = 0): Boolean {
    if (depth > 32) return true
    if (action.isArray) return (0 until action.size()).any { risky(action.get(it), depth + 1) }
    if (!action.isDictionary) return false
    val s = action.get("S")
    if (s.isName && s.asName() in RISKY_ACTIONS) return true
    val next = action.get("Next")
    return !next.isNull && risky(next, depth + 1)
}

/** Takes the scripts and risky actions off a dictionary (an annotation, a field, a bookmark). */
private fun disarm(obj: PDFObject) {
    if (!obj.isDictionary) return
    obj.delete("AA")
    val a = obj.get("A")
    if (!a.isNull && risky(a)) obj.delete("A")
}

/**
 * Removes what a document carries besides its pages (Acrobat's Remove Hidden Information; desktop
 * redact.ts sanitize): metadata, attached files (the attachments list, file attachment
 * annotations and associated files /AF), scripts and risky actions (document, pages, links,
 * fields, bookmarks), other programs' private data (/PieceInfo), page thumbnails, and an XFA form
 * (which also carries the form's data). Links to pages, web links and bookmarks stay.
 */
internal fun PdfDoc.sanitize() {
    val trailer = pdf.trailer
    val root = trailer.get("Root")
    trailer.delete("Info")
    if (root.isDictionary) {
        for (key in listOf("Metadata", "OpenAction", "AA", "AF", "PieceInfo", "Collection", "NeedsRendering")) root.delete(key)
        val names = root.get("Names")
        if (names.isDictionary) {
            names.delete("EmbeddedFiles")
            names.delete("JavaScript")
        }
        val acro = root.get("AcroForm")
        if (acro.isDictionary) {
            acro.delete("XFA")
            // Every field, its kids too (a script can sit on a parent field).
            val seen = HashSet<Int>()
            fun walk(field: PDFObject, depth: Int) {
                if (depth > 32 || !field.isDictionary) return
                val n = numOf(field)
                if (n > 0 && !seen.add(n)) return
                disarm(field)
                val kids = field.get("Kids")
                if (kids.isArray) for (i in 0 until kids.size()) walk(kids.get(i), depth + 1)
            }
            val fields = acro.get("Fields")
            if (fields.isArray) for (i in 0 until fields.size()) walk(fields.get(i), 0)
        }
        // Bookmarks stay; a script or a launch behind one does not.
        val outlines = root.get("Outlines")
        if (outlines.isDictionary) {
            val seen = HashSet<Int>()
            fun walk(first: PDFObject, depth: Int) {
                var item = first
                var k = 0
                while (item.isDictionary && k < 100_000 && depth < 64) {
                    val n = numOf(item)
                    if (n > 0 && !seen.add(n)) return
                    disarm(item)
                    walk(item.get("First"), depth + 1)
                    item = item.get("Next")
                    k++
                }
            }
            walk(outlines.get("First"), 0)
        }
    }
    for (p in 0 until pageCount) {
        val page = pdf.findPage(p)
        for (key in listOf("AA", "Metadata", "PieceInfo", "Thumb", "AF")) page.delete(key)
        val annots = page.get("Annots")
        if (!annots.isArray) continue
        // An attached file goes with its pop-up (the pop-up is listed on the page too).
        val gone = HashSet<Int>()
        val popups = HashSet<Int>()
        for (i in 0 until annots.size()) {
            val annot = annots.get(i)
            if (!annot.isDictionary) continue
            val type = annot.get("Subtype")
            if (type.isName && type.asName() == "FileAttachment") {
                gone.add(i)
                numOf(annot.get("Popup")).takeIf { it > 0 }?.let { popups.add(it) }
                continue
            }
            disarm(annot)
            annot.delete("AF")
            annot.delete("PieceInfo")
        }
        for (i in 0 until annots.size()) if (numOf(annots.get(i)) in popups) gone.add(i)
        for (i in gone.sortedDescending()) annots.delete(i)
    }
}

private fun overlaps(a: Box, b: Box) = minOf(a.x1, b.x1) > maxOf(a.x0, b.x0) && minOf(a.y1, b.y1) > maxOf(a.y0, b.y0)

/** Whether an annotation's /Rect is exactly four finite numbers (indirect ones resolved). */
private fun readableRect(obj: PDFObject): Boolean = runCatching {
    val rect = obj.get("Rect")
    if (!rect.isArray || rect.size() != 4) return@runCatching false
    (0 until 4).all { i -> rect.get(i).let { v -> v.isNumber && v.asFloat().isFinite() } }
}.getOrDefault(false)

/**
 * Whether an annotation or widget lies on any of the marks. One whose /Rect cannot be read (a
 * name among the numbers, too few or too many, missing) has no place we can trust: MuPDF reads it
 * as some box elsewhere, while another reader may draw it on the mark, so on a page being redacted
 * it counts as touching the marks and goes, its text with it (decisions §77).
 */
private fun touchesMarks(boxes: List<Box>, a: PDFAnnotation): Boolean {
    if (!readableRect(a.getObject())) return true
    val b = a.bounds
    return boxes.any { overlaps(it, Box(b.x0, b.y0, b.x1, b.y1)) }
}

/**
 * What lies on a page's marks besides its content (R2): every annotation that touches a mark —
 * notes, highlights, stamps, ink, shapes, text boxes, links — with their pop-ups and replies, and
 * every form field with a widget there (the whole field: its value is shared by all its widgets).
 * Readers draw these above the black box, and their text stays in the file.
 */
private fun PdfDoc.removeCovered(pageIndex: Int, boxes: List<Box>) {
    val annots = ArrayList<Int>()
    val widgets = ArrayList<PDFObject>()
    withPdfPage(pageIndex) { page ->
        // An entry written as a dictionary of its own in /Annots has no object number to collect:
        // it is taken off the page here, or a comment under a mark stayed in the file (desktop §102).
        val inline = ArrayList<PDFAnnotation>()
        for (a in page.annots()) {
            val type = a.type
            // The marks themselves go when applied; a pop-up goes with its note.
            if (type == PDFAnnotation.TYPE_REDACT || type == PDFAnnotation.TYPE_POPUP || type == PDFAnnotation.TYPE_WIDGET) continue
            if (!touchesMarks(boxes, a)) continue
            val num = annotNumber(page, a)
            if (num > 0) annots.add(num) else inline.add(a)
        }
        for (a in inline) runCatching { page.deleteAnnotation(a) }
        for (w in page.widgetList()) {
            if (touchesMarks(boxes, w)) widgets.add(annotEntry(page, w.getObject()) ?: w.getObject())
        }
    }
    if (widgets.isNotEmpty()) removeFieldsOf(widgets)
    // Their replies and review states go too, also those on other pages (they may quote the redacted words).
    if (annots.isNotEmpty()) removeThreads(annots)
}

/** XObject names in a page's resources. */
private fun xobjectNames(page: PDFObject): Set<String> {
    val res = page.getInheritable("Resources")
    val dict = if (res.isDictionary) res.get("XObject") else null
    if (dict == null || !dict.isDictionary) return emptySet()
    return dict.iterator().asSequence().map { it.asName() }.toSet()
}

private fun textOf(o: PDFObject, key: String): String = runCatching {
    val v = o.getInheritable(key)
    if (v.isString) v.asString() else if (v.isName) v.asName() else ""
}.getOrDefault("")

/**
 * Characters still readable on the marks in [check] (a copy of the result): text on the page —
 * only the overlay XObjects named in [overlays] (our boxes and labels) are blanked first, in this
 * copy — and the comments and field values of anything still lying on a mark.
 */
private fun leftoverUnder(check: PdfDoc, marks: List<Pair<Int, Box>>, overlays: Map<Int, Set<String>>): Int {
    var leftover = 0
    for ((p, list) in marks.groupBy({ it.first }, { it.second })) {
        val page = check.pdf.findPage(p)
        val res = page.getInheritable("Resources")
        val dict = if (res.isDictionary) res.get("XObject") else null
        if (dict != null && dict.isDictionary) for (name in overlays[p].orEmpty()) {
            val x = dict.get(name)
            if (x.isStream) x.writeStream("")
        }
        check.invalidate(listOf(p))
        for (line in check.lines(p)) for (g in line.glyphs) {
            if (g.c.isBlank()) continue
            if (list.any { g.cx > it.x0 && g.cx < it.x1 && g.cy > it.y0 && g.cy < it.y1 }) leftover++
        }
        check.withPdfPage(p) { pg ->
            for (a in check.run { pg.annots() }.toList() + check.run { pg.widgetList() }.toList()) {
                val type = a.type
                if (type == PDFAnnotation.TYPE_POPUP || type == PDFAnnotation.TYPE_REDACT) continue
                if (!touchesMarks(list, a)) continue
                val obj = a.getObject()
                val words = (textOf(obj, "Contents") + textOf(obj, "V") + textOf(obj, "RC")).filterNot { it.isWhitespace() }
                leftover += maxOf(1, words.codePointCount(0, words.length))
            }
        }
    }
    return leftover
}

/**
 * Applies every redaction mark: what lies under them is removed — text, picture pixels, drawings
 * (MuPDF), and the comments, replies and form fields there (R2) — the boxes painted in [fill]
 * with an optional [label] (shaped, Arabic included), hidden information removed if [sanitize].
 * The next save writes the whole file again with garbage collection, so no earlier revision keeps
 * what was removed (R1); a signed file's signatures no longer hold ([RedactResult.signed]).
 * Returns how many areas went, and how many characters could still be read under them in a copy
 * of the result (must be 0).
 */
fun PdfDoc.applyRedactions(fill: Rgb, label: String?, sanitize: Boolean): RedactResult {
    requireEdit()
    val marks = redactionMarks()
    if (marks.isEmpty()) throw PdfException(PdfException.Code.BadArguments, "Mark something to redact first.")
    val signed = isSigned()
    val pages = marks.map { it.first }.distinct()
    for (p in pages) removeCovered(p, marks.filter { it.first == p }.map { it.second })
    // Collected before the marks are applied and taken off the pages; their replies go after.
    val markObjects = ArrayList<Int>()
    for (p in pages) withPdfPage(p) { page ->
        for (a in page.annots().filter { it.type == PDFAnnotation.TYPE_REDACT }) annotNumber(page, a).takeIf { it > 0 }?.let { markObjects.add(it) }
    }
    val drawn = resourcesDrawn(pages)
    for (p in pages) {
        // MuPDF's rewrite of the page misreads T*, ' and " after a Td (desktop §58).
        runCatching { explicitLeading(p) }
        // The removed text's /ActualText and /Alt go with it.
        clearReplacementText(p) {
            withPdfPage(p) { page ->
                // A drawing goes when it touches a mark at all, not only when a mark covers it
                // whole: a drawing that reaches past the mark's edge — an outlined word, a
                // signature, a line of a chart — otherwise keeps every one of its drawing
                // instructions in the file, under the painted box, for anyone to read back
                // (desktop §105).
                page.applyRedactions(false, PDFPage.REDACT_IMAGE_PIXELS, PDFPage.REDACT_LINE_ART_REMOVE_IF_TOUCHED, PDFPage.REDACT_TEXT_REMOVE)
            }
        }
    }
    // A reply to a mark goes with the mark (desktop §102): left behind, its /IRT would keep the
    // mark dictionary — the area it covered, and who marked it — in the saved file.
    if (markObjects.isNotEmpty()) removeThreads(markObjects)
    // What went may still be named by resources the page shared with others (inherited, shared).
    unlinkRemoved(drawn, dropThumbnails())
    invalidate()
    // The boxes (and labels) are drawn onto the pages themselves, so they cannot be removed.
    val before = pages.associateWith { xobjectNames(pdf.findPage(it)) }
    val light = fill.r * 0.3f + fill.g * 0.59f + fill.b * 0.11f > 0.55f
    val ink = if (light) Rgb(0f, 0f, 0f) else Rgb(1f, 1f, 1f)
    stamp(pages, 1f) { dev, frame ->
        for ((_, b) in marks.filter { it.first == frame.index }) {
            val path = Path().apply {
                moveTo(b.x0, b.y0); lineTo(b.x1, b.y0); lineTo(b.x1, b.y1); lineTo(b.x0, b.y1); closePath()
            }
            dev.fillPath(path, false, Matrix(), ColorSpace.DeviceRGB, fill.toArray(), 1f, 0)
            if (!label.isNullOrBlank()) {
                val h = b.y1 - b.y0
                var size = minOf(12f, h * 0.7f)
                var block = layoutText(label, TextStyle(size, ink, bold = true, align = HAlign.Center), 100_000f)
                if (block.width > b.x1 - b.x0 - 4 && block.width > 0) {
                    size = maxOf(3f, size * (b.x1 - b.x0 - 4) / block.width)
                    block.destroy()
                    block = layoutText(label, TextStyle(size, ink, bold = true, align = HAlign.Center), 100_000f)
                }
                try {
                    if (!block.isEmpty) block.draw(dev, Matrix.Translate((b.x0 + b.x1 - block.width) / 2, (b.y0 + b.y1 - block.height) / 2))
                } finally {
                    block.destroy()
                }
            }
        }
    }
    val overlays = pages.associateWith { p -> xobjectNames(pdf.findPage(p)) - before[p].orEmpty() }
    if (sanitize) sanitize()
    // A removed comment's tag would still write it, its text included, into the file.
    dropRemovedAnnotRefs()
    invalidate()
    // R1: the next save (the session's version, or Save) is a full, garbage-collected rewrite.
    rewriteFully = true
    // Check a copy of the result: nothing readable is left under any mark.
    val copy = File.createTempFile("hk-redact", ".pdf", file?.parentFile)
    var leftover: Int
    try {
        pdf.save(copy.absolutePath, "garbage,compress")
        val check = PdfEngine.open(copy, password)
        try {
            leftover = leftoverUnder(check, marks, overlays)
        } finally {
            check.close()
        }
    } finally {
        copy.delete()
    }
    return RedactResult(marks.size, pages.size, leftover, signed)
}
