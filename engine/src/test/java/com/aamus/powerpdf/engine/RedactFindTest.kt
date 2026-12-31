package com.aamus.powerpdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Find words and patterns of Redact, and Find itself, over made-up glyphs (desktop decisions §157). */
class RedactFindTest {
    private val w = 6f

    private fun arabic(c: Char) = Character.getDirectionality(c).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT }

    /** A line read left to right; [reads] turns a letter of [text] into what the file says it is. */
    private fun line(text: String, y: Float = 100f, x: Float = 50f, reads: Map<Char, Int> = emptyMap()): TextLine {
        val glyphs = text.mapIndexed { i, ch -> Glyph(reads[ch]?.let { String(Character.toChars(it)) } ?: ch.toString(), x + i * w, y, x + (i + 1) * w, y + 12) }
        return TextLine(glyphs, x, y, x + text.length * w, y + 12)
    }

    /** Pieces set from the right edge leftwards, each a line of its own: Arabic runs right to left, numbers left to right. */
    private fun pieces(y: Float, vararg texts: String): List<TextLine> {
        var right = 500f
        return texts.map { t ->
            val left = right - t.length * w
            val glyphs = t.mapIndexed { k, ch ->
                val x = if (arabic(ch)) right - (k + 1) * w else left + k * w
                Glyph(ch.toString(), x, y, x + w, y + 12)
            }
            right = left
            TextLine(glyphs, left, y, left + t.length * w, y + 12)
        }
    }

    /** One Arabic line in reading order. */
    private fun rtl(text: String, y: Float = 100f): TextLine {
        val ps = pieces(y, *text.split(Regex("(?<= )|(?= )")).toTypedArray())
        return TextLine(ps.flatMap { it.glyphs }, ps.minOf { it.x0 }, y, ps.maxOf { it.x1 }, y + 12)
    }

    private fun words(lines: List<TextLine>, vararg words: String, whole: Boolean = false) = RedactFind.onPage(0, lines, words.toList(), emptySet(), whole)
    private fun patterns(lines: List<TextLine>, vararg p: RedactPattern) = RedactFind.onPage(0, lines, emptyList(), p.toSet(), false)

    @Test
    fun whateverAlefHamzaOrYehIsTyped() {
        val page = listOf(rtl("اجتمع أحمد في إدارة مصطفى"), rtl("آمال على القائمة", 160f))
        for ((word, text) in listOf("احمد" to "أحمد", "إحمد" to "أحمد", "ادارة" to "إدارة", "مصطفي" to "مصطفى", "امال" to "آمال", "علي" to "على")) {
            assertEquals(word, listOf(text), words(page, word).map { it.text })
            assertEquals(word, listOf(text), words(page, word, whole = true).map { it.text })
            assertEquals(word, 1, TextLogic.searchLines(page, word).size)
        }
    }

    @Test
    fun aNameStoredInPresentationForms() {
        val lamAlefHamza = 0xFEF7.toChar().toString()
        assertEquals("لا", TextLogic.foldString(lamAlefHamza))
        assertEquals(TextLogic.foldString("ي"), TextLogic.foldString(0xFEEF.toChar().toString()))
        // Alef with hamza, hah, meem, dal, drawn right to left.
        val glyphs = listOf(0xFE83, 0xFEA3, 0xFEE4, 0xFEAA).mapIndexed { i, c -> Glyph(c.toChar().toString(), 100f - i * w, 100f, 106f - i * w, 112f) }
        val page = listOf(TextLine(glyphs, 82f, 100f, 106f, 112f))
        for (word in listOf("أحمد", "احمد")) assertEquals(1, words(page, word, whole = true).size)
    }

    @Test
    fun marksThatShowNothingDoNotHideAName() {
        val page = listOf(line("Said by Ahxmed, Sayra and Oma^z", reads = mapOf('x' to 0x200D, 'y' to 0x200E, 'z' to 0x2060, '^' to 'r'.code)))
        assertEquals(3, words(page, "Ahmed", "Sara", "Omar", whole = true).size)
        val soft = listOf(line("to Mr Moham~med Khalid", reads = mapOf('~' to 0xAD)))
        assertEquals(1, words(soft, "Mohammed").size)
        assertEquals(1, TextLogic.searchLines(soft, "mohammed khalid").size)
    }

    @Test
    fun turkishAndGreekLettersStillMatch() {
        assertEquals(1, words(listOf(line("İSTANBUL  ofisi")), "istanbul ofisi", whole = true).size)
        assertEquals(1, words(listOf(line("ırmak")), "IRMAK").size)
        assertEquals(1, words(listOf(line("Ο ΛΟΓΟΣ")), "λογος", whole = true).size)
    }

    @Test
    fun aPhraseWrappedOntoTheNextLineHasABoxOnEach() {
        val page = listOf(line("It was signed by the Secret"), line("Committee in the morning", 117f))
        for (whole in listOf(true, false)) {
            val hit = words(page, "secret committee", whole = whole).single()
            assertEquals("Secret Committee", hit.text)
            assertEquals("It was signed by the Secret Committee in the morning", hit.context)
            assertEquals(listOf(Box(176f, 100f, 212f, 112f), Box(50f, 117f, 104f, 129f)), hit.boxes)
        }
        assertEquals(2, TextLogic.searchLines(page, "secret committee").single().size)
        // Nothing beside it, nor in another column or paragraph.
        assertEquals(emptyList<RedactHit>(), words(listOf(line("the Secret"), line("Committee", 140f)), "secret committee"))
        assertEquals(emptyList<RedactHit>(), words(listOf(line("the Secret"), line("Committee", 117f, x = 300f)), "secret committee"))
    }

    @Test
    fun aRepeatedPhraseOverALineBreakIsOneMark() {
        assertEquals(listOf("Ali Omar Ali Omar Ali"), words(listOf(line("He met Ali Omar"), line("Ali Omar Ali here", 117f)), "Ali Omar Ali").map { it.text })
        assertEquals(listOf("anana"), words(listOf(line("banana")), "ana").map { it.text })
    }

    @Test
    fun aWordBrokenWithAHyphenIsFoundWhole() {
        val page = listOf(line("The report was sent to Moham-"), line("med Khalid and to his office", 117f), line("by Mrs Salma Al-", 134f), line("Ahmad on Monday", 151f))
        for ((word, parts) in listOf("Mohammed" to 2, "Mohammed Khalid" to 2, "Al-Ahmad" to 2, "Moham" to 1, "med Khalid" to 1)) {
            val hit = words(page, word).single()
            assertEquals(word, parts, hit.boxes.size)
            assertEquals(word, parts, TextLogic.searchLines(page, word).single().size)
        }
        // The hyphen goes with the word.
        assertEquals(50f + 29 * w, words(page, "Mohammed", whole = true).single().boxes[0].x1, 0.01f)
        val soft = listOf(line("sent to Moham~", reads = mapOf('~' to 0xAD)), line("med", 117f))
        assertEquals(1, words(soft, "Mohammed").size)
    }

    @Test
    fun aDashThatStandsAloneOrBetweenNumbersJoinsNothing() {
        val page = listOf(line("The total is 12-"), line("34 for the one -", 117f), line("two of them", 134f))
        assertEquals(0, words(page, "1234").size)
        assertEquals(0, words(page, "onetwo").size)
    }

    @Test
    fun anyDigitsAndDashesTypedOrOnThePage() {
        assertEquals(1, words(listOf(rtl("ملف ٢٠٢٦")), "2026", whole = true).size)
        assertEquals(1, words(listOf(line("File 2027")), "٢٠٢٧", whole = true).size)
        for (code in listOf(0x2010, 0x2011, 0x2013, 0x2212, 0xFE63)) {
            assertEquals(1, words(listOf(line("Mr Al~Ahmad", reads = mapOf('~' to code))), "Al-Ahmad").size)
            assertEquals(1, TextLogic.searchLines(listOf(line("Mr Al~Ahmad", reads = mapOf('~' to code))), "al-ahmad").size)
        }
    }

    @Test
    fun wholeWordsLeaveLongerOnesAlone() {
        val page = listOf(rtl("حضر أحمد وأحمد ثم لأحمد"))
        assertEquals(1, words(page, "احمد", whole = true).size)
        assertEquals(3, words(page, "احمد").size)
        // Two spellings that compare alike are searched once.
        assertEquals(1, words(listOf(line("Contact Sara today")), "sara", "SARA").size)
    }

    @Test
    fun patternsStayInsideALine() {
        val page = listOf(line("Call 050 123"), line("4567 today, or 050 765 4321", 117f))
        assertEquals(listOf("050 765 4321"), patterns(page, RedactPattern.Phone).map { it.text })
    }

    @Test
    fun aNumberThatComesInPiecesIsReadByPlace() {
        val page = pieces(100f, "هوية", " ", "1", "-", "1234567", "-", "1990", "-", "784") +
            pieces(130f, "1", "-", "1234567", "-", "1990", "-", "784") +
            pieces(160f, "هاتف", " ", "1234567", "-", "04") +
            pieces(190f, "رقم", " ", "1234567", "-", "2024", "-", "784", "-", "99")
        val ids = patterns(page, RedactPattern.EmiratesId)
        assertEquals(listOf("784-1990-1234567-1", "784-1990-1234567-1"), ids.map { it.text })
        for (h in ids) assertEquals(18 * w, h.boxes.single().width, 0.01f)
        assertEquals(listOf("04-1234567"), patterns(page, RedactPattern.Phone).map { it.text })
        // Searched as a word too, and counted once however many ways it can be read.
        assertEquals(2, words(page, "784-1990-1234567-1").size)
        assertEquals(1, words(page, "هاتف").size)
    }

    @Test
    fun arabicDigitsInPiecesAreReadByPlace() {
        val page = pieces(100f, "هوية", " ", "١", "-", "١٢٣٤٥٦٧", "-", "١٩٩٠", "-", "٧٨٤") +
            // The groups the bidi algorithm sets from right to left, by spaces or by dashes.
            pieces(130f, "هاتف", " ", "٠٥٠", " ", "١٢٣", " ", "٤٥٦٧") +
            pieces(160f, "هوية", " ", "٧٨٤", "-", "١٩٩٠", "-", "١٢٣٤٥٦٧", "-", "١")
        assertEquals(listOf("٧٨٤-١٩٩٠-١٢٣٤٥٦٧-١", "٧٨٤-١٩٩٠-١٢٣٤٥٦٧-١"), patterns(page, RedactPattern.EmiratesId).map { it.text })
        assertEquals(listOf("٠٥٠ ١٢٣ ٤٥٦٧"), patterns(page, RedactPattern.Phone).map { it.text })
    }

    @Test
    fun aDateWhoseWordsComeOutOfOrder() {
        // "5 October 2026" as one line whose year was written first, and as pieces.
        val all = pieces(100f, "5", " ", "أكتوبر", " ", "2026").reversed()
        val mixed = TextLine(all.flatMap { it.glyphs }, all.minOf { it.x0 }, 100f, 500f, 112f)
        for (page in listOf(listOf(mixed), all)) assertEquals(listOf("5 أكتوبر 2026"), patterns(page, RedactPattern.Date).map { it.text })
    }

    @Test
    fun rowsAreNotJoinedAcrossColumns() {
        val page = listOf(line("هاتف 04", x = 50f), line("1234567", x = 300f))
        assertEquals(emptyList<RedactHit>(), patterns(page, RedactPattern.Phone))
    }

    @Test
    fun hitsComeDownThePageWhateverFoundThem() {
        val page = listOf(line("call 050 123 4567"), line("mail sara@example.net", 130f), line("Sara, 5 Oct 2026", 160f))
        val hits = RedactFind.onPage(3, page, listOf("sara"), setOf(RedactPattern.Date, RedactPattern.Email, RedactPattern.Phone), false)
        assertEquals(listOf("050 123 4567", "sara", "sara@example.net", "Sara", "5 Oct 2026"), hits.map { it.text })
        assertTrue(hits.all { it.page == 3 })
    }
}
