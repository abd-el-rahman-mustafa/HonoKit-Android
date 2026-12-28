package com.aamus.powerpdf.engine

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject

/** The font a default appearance (/DA "/F1 12 Tf 0 g") names, by its key in the form's resources. */
internal object FormFonts {
    /** The key may have letters written as #xx. */
    private val KEY = Regex("""/([^\s/()<>\[\]{}%]+)(?=\s+[-+\d.]+\s+Tf)""")
    private val ESCAPE = Regex("#([0-9a-fA-F]{2})")
    private val UNSAFE = Regex("""[^!-~]|[#/()<>\[\]{}%]""")

    private fun read(raw: String) = ESCAPE.replace(raw) { it.groupValues[1].toInt(16).toChar().toString() }

    private fun write(key: String) = UNSAFE.replace(key) { "#%02X".format(java.util.Locale.ROOT, it.value[0].code and 0xff) }

    /** The same default appearance with its font keys changed. */
    fun rename(da: String, renamed: (String) -> String): String = KEY.replace(da) { m ->
        val key = read(m.groupValues[1])
        val now = renamed(key)
        if (now == key) m.value else "/" + write(now)
    }

    /** [key] when it is free or [same] says it already is this font; else "key_2", "key_3"… */
    fun freeKey(key: String, taken: (String) -> Boolean, same: (String) -> Boolean): String {
        var now = key
        var n = 2
        while (taken(now) && !same(now)) now = "${key}_${n++}"
        return now
    }
}

/** Objects compared before two fonts are taken for different ones: a font has a few dozen. */
private const val COMPARE_BUDGET = 4000

private class Budget(var left: Int)

private fun sameObject(a: PDFObject, b: PDFObject, budget: Budget, depth: Int = 0): Boolean {
    if (--budget.left < 0 || depth > 16) return false
    if (a.isStream || b.isStream) {
        if (!a.isStream || !b.isStream || !a.readRawStream().contentEquals(b.readRawStream())) return false
    }
    if (a.isDictionary) {
        if (!b.isDictionary) return false
        val keys = a.keys()
        return keys.size == b.keys().size && keys.all { sameObject(a.get(it), b.get(it), budget, depth + 1) }
    }
    if (a.isArray) return b.isArray && a.size() == b.size() && (0 until a.size()).all { sameObject(a.get(it), b.get(it), budget, depth + 1) }
    if (a.isNumber) return b.isNumber && a.asFloat() == b.asFloat()
    return a.resolve().toString() == b.resolve().toString()
}

/** An encoding for the usual Western letters: none, a named one, or Acrobat's own list for forms (from code 24). */
private fun western(encoding: PDFObject): Boolean {
    if (!encoding.isDictionary) return true
    val differences = encoding.get("Differences")
    return !differences.isArray || differences.size() == 0 || differences.get(0).let { it.isNumber && it.asInteger() == 24 }
}

/** The name of a plain font that is not carried in the file, or null. */
private fun plainFont(f: PDFObject): String? {
    val subtype = f.get("Subtype")
    val base = f.get("BaseFont")
    return if (subtype.isName && subtype.asName() != "Type0" && base.isName && f.get("FontDescriptor").isNull && western(f.get("Encoding"))) base.asName() else null
}

/** Whether two font resources draw the same: equal throughout, or the same plain font not carried in the file. */
private fun sameFont(a: PDFObject, b: PDFObject): Boolean {
    if (!a.isDictionary || !b.isDictionary) return false
    val name = plainFont(a)
    return (name != null && name == plainFont(b)) || sameObject(a, b, Budget(COMPARE_BUDGET))
}

private fun formFonts(form: PDFObject): PDFObject? {
    val dr = form.get("DR")
    val fonts = if (dr.isDictionary) dr.get("Font") else return null
    return fonts.takeIf { it.isDictionary }
}

private fun alignmentOf(form: PDFObject): Int = form.get("Q").let { if (it.isNumber) it.asInteger() else 0 }

/**
 * Fields copied from [theirs] (their form) keep the font, look and alignment it gave them in
 * [form] (this one; decisions §84, desktop §155): a font key that means another font here gets a
 * new one, and what differs from this form is written on the field. [top] are the copies, not yet
 * in its /Fields. Called before the other form's resources are added to this one's.
 */
internal fun PDFDocument.keepFieldDefaults(form: PDFObject, theirs: PDFObject, top: List<PDFObject>, graft: (PDFObject) -> PDFObject) {
    val from = formFonts(theirs)
    val into = formFonts(form)
    val keys = HashMap<String, String>()
    fun keyFor(key: String): String = keys.getOrPut(key) {
        val font = from?.get(key)
        if (into == null || font == null || !font.isDictionary) return@getOrPut key
        val now = FormFonts.freeKey(key, { !into.get(it).isNull }, { sameFont(font, into.get(it)) })
        if (into.get(now).isNull) into.put(now, graft(font))
        now
    }

    fun visit(node: PDFObject, depth: Int) {
        val own = node.get("DA")
        if (own.isString) {
            val was = own.asString()
            val now = FormFonts.rename(was, ::keyFor)
            if (now != was) node.put("DA", newString(now))
        }
        val kids = node.get("Kids")
        if (kids.isArray && depth < 32) for (i in 0 until kids.size()) kids.get(i).let { if (it.isDictionary) visit(it, depth + 1) }
    }

    val da = theirs.get("DA").let { if (it.isString) it.asString() else null }
    for (field in top) {
        // What the field took from its form is written on it where this form says otherwise.
        if (da != null && field.get("DA").isNull) {
            val ours = form.get("DA").let { if (it.isString) it.asString() else null }
            if (ours != da || FormFonts.rename(da, ::keyFor) != da) field.put("DA", newString(da))
        }
        if (field.get("Q").isNull && alignmentOf(theirs) != alignmentOf(form)) field.put("Q", alignmentOf(theirs))
        visit(field, 0)
    }
}
