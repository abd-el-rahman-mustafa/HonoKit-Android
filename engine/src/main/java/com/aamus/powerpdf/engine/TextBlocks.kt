package com.aamus.powerpdf.engine

import com.aamus.powerpdf.engine.ContentFix.Kind

/**
 * Text blocks (BT … ET) that save and restore the graphics state inside themselves (desktop decisions
 * §157). MuPDF's redaction ends the block before the Q when it writes such a page back, so the rest
 * of the block's text fell outside any block and was gone, marked or not, without a word. Here each
 * q in a block goes, and its Q becomes the operators that set back what changed in between. The page
 * draws as before. A block that changes something that cannot be set back this way (an ExtGState, a
 * clip) is left as it is.
 */
object TextBlocks {
    /** Operators that set one thing: its key, and how many operands they take. */
    private val SETS = mapOf(
        "Tf" to 2, "Tc" to 1, "Tw" to 1, "Tz" to 1, "TL" to 1, "Ts" to 1, "Tr" to 1,
        "w" to 1, "J" to 1, "j" to 1, "M" to 1, "i" to 1,
    )

    /** What these change cannot be set back. */
    private val LASTING = setOf("gs", "cm", "W", "W*", "d", "ri")

    /** Colour operators that choose the colour space too, with that space. */
    private val WHOLE = mapOf("g" to "/DeviceGray cs", "rg" to "/DeviceRGB cs", "k" to "/DeviceCMYK cs", "G" to "/DeviceGray CS", "RG" to "/DeviceRGB CS", "K" to "/DeviceCMYK CS")
    private val IN_SPACE = setOf("sc", "scn", "SC", "SCN")

    private const val FILL = "fill"
    private const val STROKE = "stroke"
    private const val SPACE = " space"

    private val START = mapOf(
        "Tc" to "0 Tc", "Tw" to "0 Tw", "Tz" to "100 Tz", "TL" to "0 TL", "Ts" to "0 Ts", "Tr" to "0 Tr",
        "w" to "1 w", "J" to "0 J", "j" to "0 j", "M" to "10 M", "i" to "0 i",
        FILL to "0 g", STROKE to "0 G", FILL + SPACE to "/DeviceGray cs", STROKE + SPACE to "/DeviceGray CS",
    )

    /** What is set (as the operators that set it) and what q saved; carried from one of a page's streams to the next. */
    class State internal constructor(internal var now: Map<String, String>, internal val stack: ArrayDeque<Map<String, String>> = ArrayDeque()) {
        /** The state a page starts in. */
        constructor() : this(START)
    }

    /** A q inside the block: its place, what was set then, and what changed since. */
    private class Open(val start: Int, val end: Int, val was: Map<String, String>) {
        val changed = LinkedHashSet<String>()
        var fixed = true
    }

    private class Edit(val start: Int, val end: Int, val text: String)

    /** [s] (a content stream as Latin-1 text) with no q or Q left inside a text block; null when nothing changes. */
    fun flat(s: String, state: State = State()): String? {
        val ts = ContentFix.tokens(s)
        val edits = ArrayList<Edit>()
        var inText = false
        var open = ArrayList<Open>()
        var operands = 0
        for (k in ts.indices) {
            val t = ts[k]
            if (t.kind != Kind.Op) continue
            val count = k - operands
            val written = s.substring(ts[operands].start, t.end)
            operands = k + 1
            fun change(key: String, text: String) {
                state.now = state.now + (key to text)
                for (o in open) o.changed.add(key)
            }
            val side = if (t.value[0].isUpperCase()) STROKE else FILL
            when {
                t.value == "BT" -> {
                    inText = true
                    open = ArrayList()
                }
                t.value == "ET" -> {
                    inText = false
                    // Not closed inside the block: the state it saved is still open after it.
                    for (o in open) state.stack.addLast(o.was)
                    open = ArrayList()
                }
                t.value == "q" -> if (inText) open.add(Open(t.start, t.end, state.now)) else state.stack.addLast(state.now)
                t.value == "Q" -> {
                    val o = if (inText) open.removeLastOrNull() else null
                    if (o == null) {
                        state.now = state.stack.removeLastOrNull() ?: state.now
                        continue
                    }
                    val back = o.changed.map { o.was[it] }
                    if (o.fixed && back.none { it == null }) {
                        edits.add(Edit(o.start, o.end, ""))
                        edits.add(Edit(t.start, t.end, back.joinToString(" ")))
                    } else for (outer in open) outer.fixed = false
                    state.now = o.was
                }
                t.value in WHOLE -> {
                    change(side, written)
                    state.now = state.now + (side + SPACE to WHOLE.getValue(t.value))
                }
                t.value == "cs" || t.value == "CS" -> {
                    change(side, written)
                    state.now = state.now + (side + SPACE to written)
                }
                // A colour in a space chosen before it needs that space written too.
                t.value in IN_SPACE -> change(side, "${state.now[side + SPACE] ?: ""} $written".trim())
                t.value in LASTING -> for (o in open) o.fixed = false
                t.value in SETS -> SETS.getValue(t.value).let { n -> if (count >= n) change(t.value, s.substring(ts[k - n].start, t.end)) }
                t.value == "TD" && count > 0 && ts[k - 1].kind == Kind.Number -> change("TL", "${ContentFix.num(-ts[k - 1].value.toFloat())} TL")
                t.value == "\"" && count >= 3 -> {
                    change("Tw", "${ts[k - 3].value} Tw")
                    change("Tc", "${ts[k - 2].value} Tc")
                }
            }
        }
        if (edits.isEmpty()) return null
        val out = StringBuilder(s)
        for (e in edits.sortedByDescending { it.start }) out.replace(e.start, e.end, " ${e.text} ")
        return out.toString()
    }
}
