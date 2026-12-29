package com.aamus.powerpdf.engine

import com.artifex.mupdf.fitz.PDFObject

/** The resource kinds a redaction can leave behind. */
private val RESOURCE_KINDS = listOf("XObject", "Font")

/**
 * Redaction gives a rewritten page its own pruned /Resources, but the dictionary the page drew
 * through before can still name the picture or form that was removed: one inherited from a /Pages
 * node, or one resource dictionary shared by several pages. The full rewrite keeps whatever is
 * still referenced, so the removed picture's samples would stay in the saved file.
 *
 * [resourcesDrawn] is called on the redacted pages before the redaction, [unlinkRemoved] after it:
 * every page-tree XObject or Font dictionary that still names an object a redacted page no longer
 * draws loses that entry, unless a page drawing through that dictionary still uses the name (the
 * same picture on another page). When a page's use of a name cannot be told, it fails closed.
 *
 * A font matters as much as a picture. A font's own drawing keeps the shape of the characters it
 * drew: a Type 3 font's glyph programs are content streams, and each may draw a picture of its
 * own, so a scanned or bitmap-font page whose text was redacted left the ink of every redacted
 * character in the saved file; an embedded subset's glyph outlines say which characters the text
 * had. A font the redacted pages no longer name goes with them.
 */
internal fun PdfDoc.resourcesDrawn(pages: List<Int>): Map<String, Map<Int, Set<Int>>> =
    RESOURCE_KINDS.associateWith { kind ->
        pages.associateWith { refsIn(pdf.findPage(it).getInheritable("Resources"), kind) }
    }

private fun refsIn(res: PDFObject, kind: String): Set<Int> {
    if (!res.isDictionary) return emptySet()
    val named = res.get(kind)
    if (!named.isDictionary) return emptySet()
    val out = HashSet<Int>()
    for (key in named) {
        val v = named.get(key)
        if (v.isIndirect) out.add(v.asIndirect())
    }
    return out
}

/**
 * Takes the stored thumbnail (/Thumb) off every page: it pictures the page as it was before the
 * redaction, and another page may name the same picture. Viewers draw their own. Returns the
 * pictures' object numbers, for [unlinkRemoved]: resources may list one too.
 */
internal fun PdfDoc.dropThumbnails(): Set<Int> {
    val out = HashSet<Int>()
    for (p in 0 until pdf.countPages()) {
        val page = pdf.findPage(p)
        val thumb = page.get("Thumb")
        if (thumb.isIndirect) out.add(thumb.asIndirect())
        page.delete("Thumb")
    }
    return out
}

/**
 * Removes what the redaction took off the redacted pages, and the [thumbnails] it dropped, from
 * the dictionaries that still name them.
 */
internal fun PdfDoc.unlinkRemoved(before: Map<String, Map<Int, Set<Int>>>, thumbnails: Set<Int>): Int =
    RESOURCE_KINDS.sumOf { unlinkKind(it, before[it] ?: emptyMap(), if (it == "XObject") thumbnails else emptySet()) }

private fun PdfDoc.unlinkKind(kind: String, before: Map<Int, Set<Int>>, also: Set<Int>): Int {
    val kept = before.keys.flatMap { refsIn(pdf.findPage(it).getInheritable("Resources"), kind) }.toSet()
    val removed = (before.values.flatten() + also).filter { it !in kept }.toSet()
    if (removed.isEmpty()) return 0
    var unlinked = 0
    for (group in xobjectGroups(kind).values) {
        val names = ArrayList<String>()
        for (key in group.xobj) {
            val v = group.xobj.get(key)
            if (v.isIndirect && v.asIndirect() in removed) names.add(key.asName())
        }
        for (name in names) {
            if (group.pages.any { drawsName(it, group.xobj, name) }) continue
            group.xobj.delete(name)
            unlinked++
        }
    }
    return unlinked
}

private class XGroup(val xobj: PDFObject, val pages: MutableList<PDFObject> = ArrayList())

/**
 * Every XObject dictionary in the page tree, with the pages that draw through it. One held
 * directly in a node's /Resources is told apart by that node; one that is an object of its own (or
 * inside a /Resources that is) by its object number, so a dictionary shared by nodes is one group.
 */
private fun PdfDoc.xobjectGroups(kind: String): Map<String, XGroup> {
    val out = LinkedHashMap<String, XGroup>()
    val seen = HashSet<Int>()
    fun groupOf(node: PDFObject): String? {
        val res = node.get("Resources")
        if (!res.isDictionary) return null
        val xobj = res.get(kind)
        if (!xobj.isDictionary) return null
        val key = when {
            xobj.isIndirect -> "x${xobj.asIndirect()}"
            res.isIndirect -> "r${res.asIndirect()}"
            else -> "n${node.asIndirect()}"
        }
        out.getOrPut(key) { XGroup(xobj) }
        return key
    }
    fun visit(node: PDFObject, inherited: String?, depth: Int) {
        if (!node.isIndirect || depth > 64) throw PdfException(PdfException.Code.Corrupt, "The page tree could not be followed.")
        if (!seen.add(node.asIndirect())) throw PdfException(PdfException.Code.Corrupt, "The page tree could not be followed.")
        // A /Resources that is not a dictionary does not stop inheritance in readers either.
        val own = groupOf(node) ?: if (node.get("Resources").isDictionary) null else inherited
        val kids = node.get("Kids")
        val type = node.get("Type")
        if ((type.isName && type.asName() == "Pages") || kids.isArray) {
            for (i in 0 until kids.size()) visit(kids.get(i), own, depth + 1)
            return
        }
        if (own != null) out[own]!!.pages.add(node)
    }
    visit(pdf.trailer.get("Root").get("Pages"), null, 0)
    return out
}

/**
 * Removes marked-content property lists named [names] (their /ActualText or /Alt described text a
 * redaction removed) from every page-tree /Properties dictionary that no page drawing through it
 * still names them in. Returns how many entries went.
 */
internal fun PdfDoc.unlinkProperties(names: Set<String>): Int {
    if (names.isEmpty()) return 0
    var unlinked = 0
    for (group in xobjectGroups("Properties").values) {
        for (name in names) {
            if (group.xobj.get(name).isNull) continue
            if (group.pages.any { drawsName(it, group.xobj, name) }) continue
            group.xobj.delete(name)
            unlinked++
        }
    }
    return unlinked
}

/**
 * Whether [page] still uses [name] from [xobj]: as a name in its content, or in a form of that
 * dictionary that draws through it. A form draws through it when it has no /Resources of its own,
 * when its /Resources is the very dictionary the page uses, or when its /Resources names this
 * same dictionary of names — all three are ordinary ways to write a shared one, and reading only
 * the first took a name a form still drew with, so a picture vanished from a page that had
 * nothing redacted on it (desktop §102). A content stream that cannot be read fails the
 * redaction rather than guessing.
 */
private fun drawsName(page: PDFObject, xobj: PDFObject, name: String): Boolean {
    val streams = ArrayList<PDFObject>()
    val contents = page.get("Contents")
    if (contents.isArray) for (i in 0 until contents.size()) streams.add(contents.get(i))
    else if (contents.isStream) streams.add(contents)
    val pageRes = numOf(page.getInheritable("Resources"))
    val dict = numOf(xobj)
    /** Whether a form's /Resources leads back to this very dictionary of names. */
    fun through(res: PDFObject): Boolean {
        if (!res.isDictionary) return true
        if (pageRes > 0 && numOf(res) == pageRes) return true
        return dict > 0 && listOf("XObject", "Font", "Properties").any { numOf(res.get(it)) == dict }
    }
    for (key in xobj) {
        val v = xobj.get(key)
        val sub = v.get("Subtype")
        if (v.isStream && sub.isName && sub.asName() == "Form" && through(v.get("Resources"))) streams.add(v)
        // A Type 3 glyph program may itself draw with a name from the page's resources (PDF 32000
        // §9.6.5), so the glyph programs of the other fonts here are read too. The font being
        // tested skips its own: a font whose glyphs name it would never be let go.
        if (key.asName() != name && sub.isName && sub.asName() == "Type3") {
            val procs = v.get("CharProcs")
            if (procs.isDictionary) for (g in procs) {
                val proc = procs.get(g)
                if (proc.isStream) streams.add(proc)
            }
        }
    }
    for (s in streams) {
        val bytes = try {
            s.readStream()
        } catch (e: Exception) {
            throw PdfException(PdfException.Code.Corrupt, "A page could not be read, so the redaction could not be checked.")
        }
        if (name in ContentNames.of(String(bytes, Charsets.ISO_8859_1))) return true
    }
    return false
}

object ContentNames {
    private val NAME = Regex("""/([^\s/\[\]()<>{}%]*)""")
    private val ESCAPE = Regex("#([0-9a-fA-F]{2})")

    /** The names in a content stream, #xx escapes decoded. */
    fun of(text: String): Set<String> =
        NAME.findAll(text).map { m -> ESCAPE.replace(m.groupValues[1]) { it.groupValues[1].toInt(16).toChar().toString() } }.toSet()
}
