package com.aamus.powerpdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactPatternsTest {
    private fun found(text: String, p: RedactPattern) = RedactPatterns.matches(text, p).map { text.substring(it.first, it.last + 1) }

    @Test
    fun cardNumbersNeedTheLuhnCheck() {
        assertTrue(RedactPatterns.luhn("4111111111111111"))
        assertFalse(RedactPatterns.luhn("4111111111111112"))
        assertEquals(listOf("4111 1111 1111 1111"), found("card: 4111 1111 1111 1111 ok", RedactPattern.Card))
        assertEquals(emptyList<String>(), found("order 1234 5678 9012 3456", RedactPattern.Card))
    }

    @Test
    fun aCardFollowedByAnExpiryYearOrCvvIsFound() {
        // A trailing number made the run fail the Luhn check, and the card stayed unmarked.
        for (tail in listOf("12/26", "2026", "123", "12 26")) {
            assertEquals(tail, listOf("4111 1111 1111 1111"), found("visa 4111 1111 1111 1111 $tail", RedactPattern.Card))
        }
        assertEquals(listOf("3782-822463-10005"), found("amex 3782-822463-10005 123", RedactPattern.Card))
        assertEquals(emptyList<String>(), found("bad 4111 1111 1111 1112 12/26", RedactPattern.Card))
        // A longer grouped number does not match on a card-shaped start.
        assertEquals(emptyList<String>(), found("long 4111 1111 1111 1111 0000 0000", RedactPattern.Card))
    }

    @Test
    fun ibanNeedsItsChecksum() {
        assertTrue(RedactPatterns.ibanValid("AE07 0331 2345 6789 0123 456"))
        assertFalse(RedactPatterns.ibanValid("AE08 0331 2345 6789 0123 456"))
        assertEquals(listOf("ae07 0331 2345 6789 0123 456"), found("iban ae07 0331 2345 6789 0123 456", RedactPattern.Iban))
    }

    @Test
    fun uaePhonesEmiratesIdEmailAndDates() {
        assertEquals(listOf("+971 50 123 4567"), found("call +971 50 123 4567 now", RedactPattern.Phone))
        assertEquals(listOf("050 123 4567"), found("mobile 050 123 4567", RedactPattern.Phone))
        assertEquals(listOf("784-1990-1234567-1"), found("ID 784-1990-1234567-1.", RedactPattern.EmiratesId))
        assertEquals(listOf("info@example.com"), found("mail info@example.com today", RedactPattern.Email))
        assertEquals(listOf("30/09/2026", "2026-09-30"), found("on 30/09/2026 or 2026-09-30", RedactPattern.Date))
    }

    @Test
    fun anEmailWithAnApostropheInItsNameIsTakenWhole() {
        assertEquals(listOf("o'brien@example.com"), found("write to o'brien@example.com today", RedactPattern.Email))
        assertEquals(listOf("john'@example.org"), found("or to 'john'@example.org now", RedactPattern.Email))
        assertEquals(listOf("sara@example.net"), found("or 'sara@example.net' please", RedactPattern.Email))
        assertEquals(listOf("d’souza@example.ae"), found("or d’souza@example.ae too", RedactPattern.Email))
    }

    @Test
    fun internationalPhonesAreTakenWhole() {
        val text = "call +1 555.987.6543, office 0044 20 7946 0018, fax +49.2151.123456, desk +33 1 23 45 67 89 01 ext, home +971 50 123 4567"
        assertEquals(
            listOf("+1 555.987.6543", "0044 20 7946 0018", "+49.2151.123456", "+33 1 23 45 67 89 01", "+971 50 123 4567"),
            found(text, RedactPattern.Phone),
        )
        assertEquals(emptyList<String>(), found("on 01.10.2026 the ratio was 0.1234567 for item 12 345", RedactPattern.Phone))
    }

    @Test
    fun theTailOfALongerNumberIsNotAPhoneNumber() {
        // The last groups of a social security number, a card or a reference used to match as a
        // phone number, and the start of the identifier stayed readable.
        for (s in listOf("NIR 1 85 05 78 006 084 36 end", "Ref 1234 0012 3456 7890 1234", "Card 4532 0012 3456 7890", "Order 2026 0501234567")) {
            assertEquals(s, emptyList<String>(), found(s, RedactPattern.Phone))
        }
        assertEquals(listOf("+33 1 23 45 67 89"), found("tel +33 1 23 45 67 89 ext 12", RedactPattern.Phone))
        // Nor the head of a run that goes on past a phone number's length.
        assertEquals(emptyList<String>(), found("mobile 050 123 4567 8901 2345", RedactPattern.Phone))
    }

    @Test
    fun arabicIndicDigitsCountAsDigits() {
        val text = TextLogic.westernDigits("الهوية ٧٨٤-١٩٩٠-١٢٣٤٥٦٧-١")
        assertEquals(listOf("784-1990-1234567-1"), found(text, RedactPattern.EmiratesId))
    }

    @Test
    fun redactionFoldsTurkishIAndRepeatedSpaces() {
        val (text, map) = foldLineForRedact("İSTANBUL  ofisi".map { it.toString() })
        assertEquals("istanbul ofisi", text)
        assertEquals(text.length, map.size)
        assertEquals(10, map[9]) // the o after the two spaces
        assertEquals(foldLineForRedact(listOf("ırmak")).first, foldLineForRedact(listOf("IRMAK")).first)
    }

    @Test
    fun redactionFoldsGreekFinalSigma() {
        // The page is folded a glyph at a time (a lone capital sigma lowercases to σ); the typed word
        // as a whole (lowercase() writes ς at the end of a word).
        val page = foldLineForRedact("ΛΟΓΟΣ".map { it.toString() }).first
        assertEquals(page, foldLineForRedact(listOf("λογος")).first)
        assertEquals(page, foldLineForRedact(listOf("ΛΟΓΟΣ")).first)
    }

    @Test
    fun emailFindsAddressesInAnyScript() {
        assertEquals(listOf("müller@bücher.de"), found("write to müller@bücher.de today", RedactPattern.Email))
        assertEquals(listOf("иван@пример.рф"), found("почта иван@пример.рф", RedactPattern.Email))
        assertEquals(listOf("ayşe.yılmaz@örnek.com.tr"), found("ayşe.yılmaz@örnek.com.tr.", RedactPattern.Email))
        assertEquals(listOf("info@example.ae"), found("البريد info@example.ae للتواصل", RedactPattern.Email))
        // The domain still needs a dot and a top-level name made of letters.
        assertEquals(emptyList<String>(), found("user@localhost or a@b.1", RedactPattern.Email))
    }

    /** What the pattern finds in a line, folded as [RedactFind] folds it. */
    private fun read(line: String, p: RedactPattern) = foldLineForRedact(line.map { it.toString() }).let { (text, _) -> RedactPatterns.matches(text, p).map { text.substring(it.first, it.last + 1) } }

    private fun digits(s: String) = s.filter { it.isDigit() }

    @Test
    fun theCommonWaysToWriteAPhoneNumber() {
        val yes = listOf(
            "04/1234567", "050/1234567", "050/123 4567", "+971/50/1234567", "(04) 1234567", "04 - 1234567", "800 12345", "600 540000",
            "Tel 01012345678", "Mobile: 010 1234 5678", "050 123 4567", "+44 20 7946 0958", "+971 (0) 50 123 4567", "Tel: (01) 01234567",
            "هاتف 01012345678", "الهاتف: 0101-234-5678", "Tel. 1234567",
        )
        for (line in yes) assertEquals(line, listOf(digits(line)), read(line, RedactPattern.Phone).map(::digits))
        // With its bracket, or the box would leave it standing alone.
        assertEquals(listOf("(04) 1234567"), read("Tel (04) 1234567", RedactPattern.Phone))
        for (line in listOf("2024/123456", "Invoice 01012345678", "12800 12345", "1.800 2024", "123-45-6789", "04/12/2024", "Hotel 01012345678", "Tel 123456")) {
            assertEquals(line, emptyList<String>(), read(line, RedactPattern.Phone))
        }
    }

    @Test
    fun aDateWithTheYearFirstOrTheMonthByName() {
        val yes = listOf(
            "2026/10/05", "2026.10.5", "2026-10-05", "5/10/2026", "5 October 2026", "5th of Oct 2026", "October 5, 2026", "Sept. 12 2026", "05-Oct-2026",
            "5 أكتوبر 2026", "05 اكتوبر 2026", "12 من شهر يناير 2026", "3 تشرين الثاني 2025", "أكتوبر 5، 2026", "5 آب عام 2026",
        )
        for (line in yes) assertEquals(line, listOf(line.lowercase()), read(line, RedactPattern.Date))
        for (line in listOf("2026/13/05", "5 Octagon 2026", "October 2026", "May 2026", "version 3.2026", "3 شهور 2025", "كتاب 5 2026")) {
            assertEquals(line, emptyList<String>(), read(line, RedactPattern.Date))
        }
    }

    @Test
    fun anyDashSlashDigitsAndUnseenMarksReadAsTyped() {
        for (code in listOf(0x2010, 0x2011, 0x2013, 0x2014, 0x2212, 0xFF0D, 0xFE63)) {
            val dash = code.toChar().toString()
            fun line(s: String) = s.replace("~", dash)
            assertEquals(listOf("4111-1111-1111-1111"), read(line("card 4111~1111~1111~1111"), RedactPattern.Card))
            assertEquals(listOf("+971-50-123-4567"), read(line("+971~50~123~4567"), RedactPattern.Phone))
            assertEquals(listOf("1990-04-12"), read(line("born 1990~04~12"), RedactPattern.Date))
            assertEquals(listOf("784-1990-1234567-1"), read(line("784~1990~1234567~1"), RedactPattern.EmiratesId))
        }
        assertEquals(listOf("5/10/2026"), read("5\u204410\u22152026", RedactPattern.Date))
        val wide = "4111-1111-1111-1111".map { if (it.isDigit()) (it - '0' + 0xFF10).toChar() else it }.joinToString("")
        assertEquals(listOf("4111-1111-1111-1111"), read("Card $wide", RedactPattern.Card))
        // A soft hyphen, a direction mark and a word joiner show nothing.
        for (code in listOf(0xAD, 0x200E, 0x200F, 0x2060, 0x200B)) {
            assertEquals(listOf("784-1990-1234567-1"), read("784-1990-12345${code.toChar()}67-1", RedactPattern.EmiratesId))
        }
    }

    @Test
    fun ipAddressesOfBothKindsAreFoundWhole() {
        val yes = mapOf(
            "Host 192.168.0.1, backup 8.8.8.8." to listOf("192.168.0.1", "8.8.8.8"),
            "http://10.0.0.5:8080/x and 10.1.0.0/16" to listOf("10.0.0.5", "10.1.0.0"),
            "camera 192.168.001.010 log_10.0.0.7_old" to listOf("192.168.001.010", "10.0.0.7"),
            "from 2001:db8::1: failed, then ::1." to listOf("2001:db8::1", "::1"),
            "full 2001:0DB8:85A3:0000:0000:8A2E:0370:7334" to listOf("2001:0db8:85a3:0000:0000:8a2e:0370:7334"),
            "IPv6:fe80::1ff:fe23:4567:890a or [fd00::5]:443" to listOf("fe80::1ff:fe23:4567:890a", "fd00::5"),
            "mapped ::ffff:192.0.2.1 and 1:2:3:4:5:6:192.0.2.1" to listOf("::ffff:192.0.2.1", "1:2:3:4:5:6:192.0.2.1"),
            "عنوان الخادم192.168.10.25 أو ١٧٢.١٦.٠.٩" to listOf("192.168.10.25", "172.16.0.9"),
        )
        for ((line, expected) in yes) assertEquals(line, expected, read(line, RedactPattern.Ip))
        val no = listOf(
            "256.0.0.1 or 192.168.0 or 192.168.0.1.5", "v1.2.3.4 on 01.10.2026 at 10:20:30", "MAC 00:1a:2b:3c:4d:5e", "std::vector and ::",
            "12345::1 2001:db8::g1 2001:db8::1::2", "2001:db8:12g4:5678::9 1:2:3:4:5:6:7:8:9",
        )
        for (line in no) assertEquals(line, emptyList<String>(), read(line, RedactPattern.Ip))
    }

    /** The phone reads \b and \d in any script; what stands against a number must not hide it there or here. */
    @Test
    fun aNumberAgainstAnArabicLetterIsFound() {
        assertEquals(listOf("784-1990-1234567-1"), read("هوية784-1990-1234567-1", RedactPattern.EmiratesId))
        assertEquals(listOf("5/10/2026"), read("في5/10/2026م", RedactPattern.Date))
        assertEquals(listOf("050 123 4567"), read("ت050 123 4567ت", RedactPattern.Phone))
    }
}
