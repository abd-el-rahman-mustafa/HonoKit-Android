package com.aamus.powerpdf.engine

/**
 * A row of a page as the eye reads it, for Find words and patterns (desktop decisions §157). A line
 * of Arabic with numbers in it can come out of a PDF in pieces, or with its words out of order: files
 * made by office programs gave an ID number as "784", "-", "1990" and so on, and a date with the year
 * first. A search that reads only the lines as extracted misses them. So the words of each row are
 * taken by where they stand: left to right, right to left, and right to left with the groups of a
 * number the other way round too (Arabic digits with dashes are drawn so).
 */
internal object RowReadings {
    /** The first line of a row (its place in the page's lines), and the row read in each way. */
    class Row(val line: Int, val readings: List<TextRun>)

    fun of(lines: List<TextLine>): List<Row> = rowsOf(lines).mapNotNull { row ->
        val glyphs = row.flatMap { lines[it].glyphs }
        if (glyphs.none { rtl(it.c) } && !(row.size > 1 && glyphs.any { digit(it.c) })) return@mapNotNull null
        val words = wordsOf(glyphs)
        if (words.isEmpty()) return@mapNotNull null
        val rightToLeft = words.asReversed()
        Row(row.min(), listOf(words, rightToLeft, rightToLeft.map(::turned)).map(::asRun))
    }

    /** Letters and marks written right to left; digits are not. */
    private fun rtl(c: String): Boolean = c.isNotEmpty() && when (c[0].code) {
        in 0x0590..0x065F, in 0x066A..0x06EF, in 0x06FA..0x08FF, in 0xFB1D..0xFDFF, in 0xFE70..0xFEFC -> true
        else -> false
    }

    private fun digit(c: String): Boolean = c.isNotEmpty() && Character.isDigit(c.codePointAt(0))

    private fun wordly(g: Glyph): Boolean = g.c.isNotEmpty() && Character.isLetterOrDigit(g.c.codePointAt(0))

    /** [gap]: whether there is room between the word and the one on its left. */
    private class Word(val glyphs: List<Glyph>, val rtl: Boolean, val gap: Boolean)

    /** Lines that stand side by side at one height with no more than a word's space between them, by their place in [lines]. */
    private fun rowsOf(lines: List<TextLine>): List<List<Int>> {
        val rows = ArrayList<MutableList<Int>>()
        for (i in lines.indices.filter { lines[it].glyphs.isNotEmpty() }.sortedBy { lines[it].x0 }) {
            val l = lines[i]
            val row = rows.firstOrNull { r ->
                val last = lines[r.last()]
                val least = minOf(l.height, last.height)
                val shared = minOf(l.y1, last.y1) - maxOf(l.y0, last.y0)
                shared > least * 0.6f && l.x0 - last.x1 < least && l.x0 - last.x1 > -least
            }
            if (row != null) row.add(i) else rows.add(mutableListOf(i))
        }
        return rows
    }

    /** The words of a row from left to right, the letters of each in the order they are read. */
    private fun wordsOf(glyphs: List<Glyph>): List<Word> {
        class Open(val rtl: Boolean, val gap: Boolean, val glyphs: MutableList<Glyph> = ArrayList())
        val words = ArrayList<Open>()
        var gap = false
        var end = Float.NEGATIVE_INFINITY
        for (g in glyphs.sortedBy { it.cx }) {
            if (g.c.isBlank()) {
                gap = true
                continue
            }
            val rtl = rtl(g.c)
            if (g.x0 - end > g.height * 0.2f) gap = true
            val last = words.lastOrNull()
            if (last != null && !gap && last.rtl == rtl) last.glyphs.add(g) else words.add(Open(rtl, gap).also { it.glyphs.add(g) })
            gap = false
            end = maxOf(end, g.x1)
        }
        // Letters of one ligature stand at one place: they keep the order they came in.
        val place = java.util.IdentityHashMap<Glyph, Int>()
        glyphs.forEachIndexed { i, g -> place[g] = i }
        return words.map { w ->
            Word(if (w.rtl) w.glyphs.sortedWith(compareByDescending<Glyph> { it.cx }.thenBy { place[it] }) else w.glyphs, w.rtl, w.gap)
        }
    }

    /** A number with its groups in the opposite order; any other word as it is. */
    private fun turned(word: Word): Word {
        if (word.rtl) return word
        val groups = ArrayList<MutableList<Glyph>>()
        for (g in word.glyphs) {
            val last = groups.lastOrNull()
            if (last != null && wordly(g) == wordly(last[0])) last.add(g) else groups.add(mutableListOf(g))
        }
        return Word(groups.asReversed().flatten(), rtl = false, word.gap)
    }

    private fun asRun(words: List<Word>): TextRun {
        val glyphs = ArrayList<Glyph>()
        val units = ArrayList<String>()
        val at = ArrayList<Glyph?>()
        words.forEachIndexed { i, w ->
            // The room between two words is noted on the one to the right.
            val before = words.getOrNull(i - 1)
            val right = if (before != null && before.glyphs[0].x0 > w.glyphs[0].x0) before else w
            if (before != null && right.gap) {
                units.add(" ")
                at.add(null)
            }
            for (g in w.glyphs) {
                units.add(g.c)
                at.add(g)
                glyphs.add(g)
            }
        }
        val line = TextLine(glyphs, glyphs.minOf { it.x0 }, glyphs.minOf { it.y0 }, glyphs.maxOf { it.x1 }, glyphs.maxOf { it.y1 })
        return TextRun(listOf(line), units, at, at.map { if (it == null) -1 else 0 })
    }
}
