package com.aamus.powerpdf.engine

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Lines that read on from one to the next, as one run of characters to search. [units] are its
 * characters, the lines joined by one space; [glyphs] and [lineOf] say where each one stands on the
 * page (none, and -1, for a joining space).
 */
internal class TextRun(val lines: List<TextLine>, val units: List<String>, val glyphs: List<Glyph?>, val lineOf: List<Int>) {
    /** Folded as Find compares text, and for each folded character the unit it came from. */
    val folded: Pair<String, List<Int>> by lazy { TextRuns.fold(units) }

    /** Folded as the redaction patterns (phone numbers, dates) read text. */
    val forPatterns: Pair<String, List<Int>> by lazy { foldLineForRedact(units) }

    /** This run, and how else it reads where a word is broken with a hyphen at a line's end. */
    val readings: List<TextRun> by lazy { TextRuns.readingsOf(this) }
}

/** A match: the reading of the run it is in, its first and last unit there, and the letters it covers. */
internal class RunMatch(val run: TextRun, val range: IntRange) {
    val glyphs: Set<Glyph> = TextRuns.glyphSet().also { set ->
        for (i in range) run.glyphs[i]?.let { if (it.width >= 0.01f || it.c.isNotBlank()) set.add(it) }
    }
    val text: String get() = range.joinToString("") { run.units[it] }
    val boxes: List<Box> get() = TextRuns.boxes(run, range)
}

/**
 * Searching a page's text across its line breaks (desktop text.ts): a phrase that wraps onto the next
 * line of the same text is found, and so is a word broken there with a hyphen. No MuPDF, so it is
 * tested on the JVM. Letters are told apart by the glyph itself, not by what it says and where.
 */
internal object TextRuns {
    fun glyphSet(): MutableSet<Glyph> = Collections.newSetFromMap(IdentityHashMap())

    /**
     * Whether [next] carries on the text of [prev] on the line below: the same size of type, the
     * next baseline down (not a gap between paragraphs) and the same column.
     */
    private fun continues(prev: TextLine, next: TextLine): Boolean {
        if (prev.glyphs.isEmpty() || next.glyphs.isEmpty()) return false
        val h0 = prev.height
        val h1 = next.height
        if (!(h0 > 0 && h1 > 0 && h0 < 72 && h1 < 72)) return false
        if (kotlin.math.abs(h0 - h1) > maxOf(h0, h1) * 0.25f) return false
        val gap = next.y1 - prev.y1
        if (!(gap > h0 * 0.6f && gap < h0 * 1.9f)) return false
        val overlap = minOf(prev.x1, next.x1) - maxOf(prev.x0, next.x0)
        return overlap > minOf(prev.x1 - prev.x0, next.x1 - next.x0) * 0.3f
    }

    /** The page's lines in runs that read on from one line to the next, or one run for each line. */
    fun of(lines: List<TextLine>, acrossLines: Boolean = true): List<TextRun> {
        val runs = ArrayList<MutableList<TextLine>>()
        for (line in lines) {
            val run = runs.lastOrNull()
            if (acrossLines && run != null && continues(run.last(), line)) run.add(line) else runs.add(mutableListOf(line))
        }
        return runs.map { run(it, Broken.AsItStands) }
    }

    /**
     * How a word broken with a hyphen at the end of a line is read on: as it stands ("Moham- med"),
     * as one word whose hyphen was only for the break ("Mohammed"), or as one that has it ("Al-Ahmad").
     */
    private enum class Broken { AsItStands, OneWord, Hyphenated }

    /** A hyphen from the keyboard, a typographic one or a soft one. */
    private fun breaks(c: String) = c.length == 1 && c[0].code.let { it == '-'.code || it == 0x2010 || it == 0xAD }

    private fun letter(c: String) = c.isNotEmpty() && Character.isLetter(c.codePointAt(0))

    /** Whether [prev] ends with a word broken at a hyphen that [next] goes on with. */
    private fun brokenAt(prev: TextLine, next: TextLine): Boolean {
        val last = prev.glyphs.indexOfLast { it.c.isNotBlank() }
        val before = (last - 1 downTo 0).firstOrNull { prev.glyphs[it].c.isNotBlank() } ?: return false
        val first = next.glyphs.firstOrNull { it.c.isNotBlank() } ?: return false
        return breaks(prev.glyphs[last].c) && letter(prev.glyphs[before].c) && letter(first.c)
    }

    fun readingsOf(run: TextRun): List<TextRun> {
        val broken = (1 until run.lines.size).any { brokenAt(run.lines[it - 1], run.lines[it]) }
        return if (broken) listOf(run, run(run.lines, Broken.OneWord), run(run.lines, Broken.Hyphenated)) else listOf(run)
    }

    private fun run(lines: List<TextLine>, broken: Broken): TextRun {
        val units = ArrayList<String>()
        val glyphs = ArrayList<Glyph?>()
        val lineOf = ArrayList<Int>()
        lines.forEachIndexed { li, line ->
            val before = units.lastOrNull()
            val first = line.glyphs.firstOrNull()?.c
            if (li > 0 && broken != Broken.AsItStands && brokenAt(lines[li - 1], line)) {
                // The hyphen and any space round the break count as nothing, but stay part of the match.
                for (k in units.indices.reversed()) {
                    val hyphen = breaks(units[k])
                    if (!hyphen || broken == Broken.OneWord) units[k] = ""
                    if (hyphen) break
                }
            } else if (li > 0 && before != null && first != null && before.isNotBlank() && first.isNotBlank()) {
                units.add(" ")
                glyphs.add(null)
                lineOf.add(-1)
            }
            for (g in line.glyphs) {
                units.add(g.c)
                glyphs.add(g)
                lineOf.add(li)
            }
        }
        return TextRun(lines, units, glyphs, lineOf)
    }

    /**
     * What [find] matches in the run, in each of its readings. A match on letters another match
     * already covers is not repeated.
     */
    fun match(run: TextRun, find: (TextRun) -> List<IntRange>): List<RunMatch> {
        val found = run.readings.flatMap { r -> find(r).map { RunMatch(r, it) } }
        if (run.readings.size == 1) return found
        val kept = found.filterIndexed { i, m ->
            found.withIndex().none { (j, o) ->
                j != i && (o.glyphs.size > m.glyphs.size || (j < i && o.glyphs.size == m.glyphs.size)) && o.glyphs.containsAll(m.glyphs)
            }
        }
        // In the order the run reads, whichever reading found them.
        val order = IdentityHashMap<Glyph, Int>()
        for (l in run.lines) for (g in l.glyphs) order[g] = order.size
        return kept.sortedBy { m -> m.glyphs.minOfOrNull { order[it] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE }
    }

    /** One rectangle per line that the units in [range] touch, in line order. */
    fun boxes(run: TextRun, range: IntRange): List<Box> {
        val boxes = java.util.TreeMap<Int, Box>()
        for (k in range) {
            val g = run.glyphs[k] ?: continue
            val box = boxes[run.lineOf[k]]
            boxes[run.lineOf[k]] = if (box == null) Box(g.x0, g.y0, g.x1, g.y1) else Box(minOf(box.x0, g.x0), minOf(box.y0, g.y0), maxOf(box.x1, g.x1), maxOf(box.y1, g.y1))
        }
        return boxes.values.toList()
    }

    /** Units folded as Find compares text; a run of spaces or tabs reads as one space. */
    fun fold(units: List<String>): Pair<String, List<Int>> = folded(units) { TextLogic.foldString(it) }

    /** Each unit through [fold], with a map back to the unit (folding can drop characters, such as vowel marks). */
    inline fun folded(units: List<String>, fold: (String) -> String): Pair<String, List<Int>> {
        val text = StringBuilder(units.size)
        val owner = ArrayList<Int>(units.size)
        units.forEachIndexed { i, u ->
            for (ch in fold(u)) {
                val space = ch.isWhitespace()
                if (space && text.endsWith(' ')) continue
                text.append(if (space) ' ' else ch)
                owner.add(i)
            }
        }
        return text.toString() to owner
    }

    /** A query as [fold] leaves the page's text: runs of white space as one space, none at the ends. */
    fun foldQuery(s: String): String = fold(listOf(s)).first.trim()

    /**
     * Where [needle] (folded with [foldQuery]) stands in a run, as first and last unit. [wholeWords]:
     * no letter or digit right before or after. [overlapping]: also matches that overlap the one
     * before, so no part of a repeated phrase is passed over.
     */
    fun find(run: TextRun, needle: String, wholeWords: Boolean = false, overlapping: Boolean = false): List<IntRange> {
        if (needle.isEmpty()) return emptyList()
        val (text, owner) = run.folded
        fun edge(i: Int) = i < 0 || i >= text.length || !Character.isLetterOrDigit(text[i])
        val out = ArrayList<IntRange>()
        var from = 0
        while (true) {
            val at = text.indexOf(needle, from)
            if (at < 0) return out
            val end = at + needle.length
            val taken = !wholeWords || (edge(at - 1) && edge(end))
            if (taken) out.add(owner[at]..owner[end - 1])
            from = if (taken && !overlapping) end else at + 1
        }
    }
}
