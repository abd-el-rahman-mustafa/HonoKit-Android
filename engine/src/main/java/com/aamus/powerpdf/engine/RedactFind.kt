package com.aamus.powerpdf.engine

/**
 * What "Find words and patterns" of Redact looks for and where it finds it. No MuPDF, so it is
 * tested on the JVM (desktop redact.ts, decisions §157).
 */
enum class RedactPattern { Email, Phone, EmiratesId, Iban, Card, Date, Ip }

/** One match: a box for each line it touches, and a few words around it for the results list. */
data class RedactHit(val page: Int, val boxes: List<Box>, val text: String, val context: String)

object RedactPatterns {
    // The phone reads \b, \d and \w in any script and the JVM the tests run on does not: digits and
    // word edges are spelled out, so that both read a line alike (as folded: Western digits).
    private const val START = "(?<![A-Za-z0-9_])"
    private const val END = "(?![A-Za-z0-9_])"

    /** The months by name, in English and Arabic (as used in the Gulf and Egypt, and in the Levant), as lines are folded for patterns. */
    private const val MONTH =
        "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|" +
            "يناير|فبراير|مارس|[أا]بريل|مايو|يوني[وه]|يولي[وه]|[أا]غسطس|سبتمبر|[أا]كتوبر|نوفمبر|ديسمبر|" +
            "كانون (?:الثاني|ال[أا]ول)|شباط|[آا]ذار|نيسان|[أا]يار|حزيران|تموز|[آا]ب|[أا]يلول|تشرين (?:الثاني|ال[أا]ول))"
    private const val DAY = "(?:0?[1-9]|[12][0-9]|3[01])"

    private val PATTERNS = mapOf(
        // Letters and digits of any script (müller@bücher.de, иван@пример.рф); a top-level name of letters.
        // The name may hold an apostrophe (o'brien, typeset or not) but not start with one, so a
        // quote before the address stays outside and no part of the name stays readable.
        RedactPattern.Email to Regex("""[\p{L}\p{N}._%+-][\p{L}\p{N}._%+'’-]*@[\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)*\.\p{L}{2,}(?![\p{L}\p{N}])"""),
        // UAE numbers (+971 / 00971 / 0 then 5x or a landline code), and other international numbers
        // (+ or 00, groups split by spaces, dashes or dots), taken whole so no part stays readable.
        // A phone number is a whole run of digit groups: one reached through a separator from a
        // digit before it (the tail of a social security number, a card, a reference) is not one,
        // nor is the head of a run that goes on past it; otherwise the start stayed readable.
        // The area code may stand in brackets or before a slash; 800 and 600 numbers have none.
        RedactPattern.Phone to Regex(
            """(?<![0-9][\s./-]?)(?:""" +
                """(?:(?:\+|${START}00)971\s?[./-]?\s?(?:\(0\)\s?)?|\(?${START}0)(?:5[0-9]|[2-9])\)?\s?[./-]?\s?[0-9]{3}[\s.-]?[0-9]{4}$END|""" +
                """(?:\+|${START}00)[0-9]{1,3}[\s./-]?\(?[0-9]{1,4}\)?(?:[\s./-]?[0-9]{2,4}){2,5}|""" +
                """$START[68]00[\s-]?[0-9]{2,3}[\s-]?[0-9]{3,4}$END""" +
                """)(?![\s.-]?[0-9])""",
        ),
        RedactPattern.EmiratesId to Regex("""${START}784[\s-]?[0-9]{4}[\s-]?[0-9]{7}[\s-]?[0-9]$END"""),
        // Case-insensitive because lines are matched folded; the checksum keeps it from matching words.
        RedactPattern.Iban to Regex("""$START[a-z]{2}[0-9]{2}(?:\s?[a-z0-9]{4}){2,7}(?:\s?[a-z0-9]{1,4})?$END""", RegexOption.IGNORE_CASE),
        // A whole run of digit groups; cardEnd finds the card in it.
        RedactPattern.Card to Regex("""$START[0-9](?:[\s-]?[0-9])*$END"""),
        RedactPattern.Date to Regex(
            """$START(?:[0-9]{1,2}[/.-][0-9]{1,2}[/.-](?:[0-9]{4}|[0-9]{2})|[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{4}[/.-](?:0?[1-9]|1[0-2])[/.-]$DAY|""" +
                """$DAY(?:st|nd|rd|th)?[\s-]?(?:of |من |شهر |من شهر )?$MONTH[.,،]?[\s-]?(?:عام |سنة )?[0-9]{4}|""" +
                """(?<!\p{L})$MONTH\.? $DAY(?:st|nd|rd|th)?[,،]? [0-9]{4})$END""",
        ),
        // A whole run of the characters an address is written with; ipRanges finds the addresses in it.
        RedactPattern.Ip to Regex("""[a-z0-9.:]+"""),
    )

    private const val OCTET = "(?:25[0-5]|2[0-4][0-9]|[01]?[0-9]?[0-9])"
    private const val IPV4 = """$OCTET(?:\.$OCTET){3}"""

    /** Not inside a longer token (v1.2.3.4) or a longer run of numbers (1.2.3.4.5). */
    private val IPV4_ALONE = Regex("""(?<![a-z0-9]|[0-9]\.)$IPV4(?![a-z0-9]|\.[0-9])""")
    private val IPV4_TAIL = Regex(""":$IPV4$""")

    /** Words before the address and against it: "ipv6:2001:db8::1". One of hex digits alone could be a group. */
    private val IP_LABEL = Regex("""^(?:[a-f0-9.]*[g-z][a-z0-9.]*:(?!:))+""")
    private val HEX_GROUP = Regex("""[0-9a-f]{1,4}""")

    /**
     * After a word such as "Tel" any run of digits is a phone number, however it is grouped; without
     * one a reference number would be taken for a phone.
     */
    private val LABELLED_PHONE = Regex(
        """(?:$START(?:tele?(?:phone)?|phone|mob(?:ile)?|fax|whatsapp|ph)$END|هاتف|تلفون|تليفون|جوال|موبايل|محمول|فاكس|واتساب|واتس)""" +
            """[^0-9\n]{0,8}?(\(?[0-9](?:[\s./()-]{0,2}[0-9]){6,14})(?![\s.-]?[0-9])""",
    )

    /** Card numbers must pass the Luhn check, or every long number would be marked. */
    fun luhn(digits: String): Boolean {
        var sum = 0
        for (i in digits.indices) {
            var d = digits[digits.length - 1 - i] - '0'
            if (i % 2 == 1) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
        }
        return digits.length >= 13 && sum % 10 == 0
    }

    /**
     * Where the card number in a run of digit groups ends, or -1. The run may carry a trailing
     * number (an expiry, a year, a CVV), so the whole run is tried, then each shorter one ending at
     * a group boundary, longest first. At most four digits are dropped, so a longer number (an
     * IBAN's digits) does not match on a card-shaped start.
     */
    fun cardEnd(run: String): Int {
        val total = run.count { it.isDigit() }
        for (e in run.length downTo 1) {
            if (!run[e - 1].isDigit() || (e < run.length && run[e].isDigit())) continue
            val digits = run.substring(0, e).filter { it.isDigit() }
            if (total - digits.length > 4) break
            if (digits.length in 13..19 && luhn(digits)) return e
        }
        return -1
    }

    /** The IBAN check (ISO 13616): the number, rearranged and read in base 36, leaves 1 divided by 97. */
    fun ibanValid(text: String): Boolean {
        val s = text.filterNot { it.isWhitespace() }.uppercase()
        if (s.length < 15 || s.length > 34) return false
        var rest = 0
        for (c in s.substring(4) + s.substring(0, 4)) {
            val v = Character.digit(c, 36)
            if (v < 0) return false
            rest = (if (v > 9) rest * 100 + v else rest * 10 + v) % 97
        }
        return rest == 1
    }

    /** An IPv6 address: eight groups, or fewer with one "::"; the last two may be written as an IPv4 address. */
    private fun isIpv6(text: String): Boolean {
        // "::" alone is no one's address.
        if (text == "::") return false
        val parts = text.replace(IPV4_TAIL, ":0:0").split("::")
        val groups = parts.flatMap { if (it.isEmpty()) emptyList() else it.split(":") }
        return groups.all(HEX_GROUP::matches) && if (parts.size == 1) groups.size == 8 else parts.size == 2 && groups.size < 8
    }

    /** The IP addresses in a run of letters, digits, dots and colons. A port after one stays out. */
    private fun ipRanges(run: String): List<IntRange> {
        val start = IP_LABEL.find(run)?.value?.length ?: 0
        // A full stop or a colon after the address is punctuation.
        var text = run.substring(start).trimEnd('.')
        if (text.endsWith(":") && !text.endsWith("::")) text = text.dropLast(1)
        if (isIpv6(text)) return listOf(start until start + text.length)
        return IPV4_ALONE.findAll(run).map { it.range }.toList()
    }

    /** Where each pattern matches in [text] (already folded): start and end (exclusive). */
    fun matches(text: String, pattern: RedactPattern): List<IntRange> {
        if (pattern == RedactPattern.Ip) {
            return PATTERNS.getValue(pattern).findAll(text).flatMap { m -> ipRanges(m.value).map { m.range.first + it.first..m.range.first + it.last } }.toList()
        }
        val found = PATTERNS.getValue(pattern).findAll(text).mapNotNull { m ->
            val v = m.value
            when {
                pattern == RedactPattern.Card -> cardEnd(v).takeIf { it > 0 }?.let { m.range.first until m.range.first + it }
                pattern == RedactPattern.Iban && !ibanValid(v) -> null
                pattern == RedactPattern.Phone && v.count { it.isDigit() } < 8 -> null
                else -> m.range
            }
        }.toList()
        if (pattern != RedactPattern.Phone) return found
        return RedactFind.merged(found + LABELLED_PHONE.findAll(text).mapNotNull { it.groups[1]?.range })
    }
}

/**
 * Text folded for the patterns: digits as Western, dashes and slashes as the keyboard's, vowel marks
 * and what shows nothing out. Turkish İ and ı fold to i one for one (lowercase() makes İ two
 * characters); Greek final ς to σ (lowercase() writes ς at the end of a word, but a lone Σ on the
 * page as σ).
 */
private fun foldForRedact(s: String): String =
    TextLogic.typedMarks(TextLogic.westernDigits(s)).filterNot { TextLogic.unseen(it) || it in 'ً'..'ٰ' || it == 'ـ' }
        .replace('İ', 'i').replace('ı', 'i').lowercase().replace('ς', 'σ')

/**
 * A line's glyphs folded for the patterns, white space as one space, and for each folded character
 * the glyph it came from (folding can drop characters, such as vowel marks).
 */
internal fun foldLineForRedact(glyphs: List<String>): Pair<String, List<Int>> = TextRuns.folded(glyphs, ::foldForRedact)

internal object RedactFind {
    /** Matches that share characters as one: "ana" in "banana" is one mark over "anana". */
    fun merged(ranges: List<IntRange>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (r in ranges.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last) out[out.lastIndex] = last.first..maxOf(last.last, r.last) else out.add(r)
        }
        return out
    }

    /**
     * Finds words or patterns on one page. Words are found wherever Find finds them (its own folding
     * and its joining of wrapped lines), whole or as part of a word; a match that wraps has a box on
     * each line. Patterns stay inside a line. Both are also looked for in the rows as the eye reads
     * them ([RowReadings]), where only what is new is added.
     */
    fun onPage(page: Int, lines: List<TextLine>, words: List<String>, patterns: Set<RedactPattern>, wholeWords: Boolean): List<RedactHit> {
        val needles = words.map(TextRuns::foldQuery).filter { it.isNotEmpty() }.distinct()
        val found = ArrayList<Pair<Int, RedactHit>>()
        // The letters each search has found so far.
        val covered = HashMap<Any, MutableSet<Glyph>>()
        fun fresh(what: Any, m: RunMatch): Boolean {
            val seen = covered.getOrPut(what) { TextRuns.glyphSet() }
            val new = m.glyphs.any { it.c.isNotBlank() && it !in seen }
            seen.addAll(m.glyphs)
            return new
        }
        fun add(line: Int, m: RunMatch, context: String) {
            val boxes = m.boxes
            if (boxes.isNotEmpty()) found.add(line to RedactHit(page, boxes, m.text, context.trim().take(120)))
        }
        fun word(needle: String): (TextRun) -> List<IntRange> = { merged(TextRuns.find(it, needle, wholeWords, overlapping = true)) }
        fun pattern(p: RedactPattern): (TextRun) -> List<IntRange> = { run ->
            val (text, owner) = run.forPatterns
            RedactPatterns.matches(text, p).map { owner[it.first]..owner[it.last] }
        }

        var lineOf = 0
        for (run in TextRuns.of(lines)) {
            for (needle in needles) for (m in TextRuns.match(run, word(needle))) {
                fresh(needle, m)
                val touched = m.range.map { m.run.lineOf[it] }.filter { it >= 0 }
                if (touched.isEmpty()) continue
                add(lineOf + touched.first(), m, run.lines.subList(touched.first(), touched.last() + 1).joinToString(" ") { it.text.trim() })
            }
            lineOf += run.lines.size
        }
        if (patterns.isNotEmpty()) TextRuns.of(lines, acrossLines = false).forEachIndexed { i, run ->
            for (p in patterns) for (m in TextRuns.match(run, pattern(p))) {
                fresh(p, m)
                add(i, m, lines[i].text)
            }
        }
        if (needles.isNotEmpty() || patterns.isNotEmpty()) for (row in RowReadings.of(lines)) for (run in row.readings) {
            for (p in patterns) for (m in TextRuns.match(run, pattern(p))) if (fresh(p, m)) add(row.line, m, run.units.joinToString(""))
            for (needle in needles) for (m in TextRuns.match(run, word(needle))) if (fresh(needle, m)) add(row.line, m, run.units.joinToString(""))
        }
        // Down the page, whatever found it.
        return found.sortedBy { it.first }.map { it.second }
    }
}
