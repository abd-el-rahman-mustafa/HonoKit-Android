package com.aamus.powerpdf.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** Font keys in a field's default appearance, when the field moves to another form (decisions §84). */
class FormFontsTest {
    @Test
    fun onlyTheFontKeyChanges() {
        assertEquals("1 0 0 rg /F1_2 12 Tf", FormFonts.rename("1 0 0 rg /F1 12 Tf") { if (it == "F1") "F1_2" else it })
        assertEquals("/Helv 0 Tf 0 g", FormFonts.rename("/Helv 0 Tf 0 g") { it })
        // A name that sets no font (a colour space here) is not a font key.
        assertEquals("/F1 cs /F1_2 9.5 Tf", FormFonts.rename("/F1 cs /F1 9.5 Tf") { "${it}_2" })
    }

    @Test
    fun escapedLettersAreReadAndWritten() {
        val seen = ArrayList<String>()
        assertEquals("/F#31 12 Tf", FormFonts.rename("/F#31 12 Tf") { seen.add(it); it })
        assertEquals("/My#20Font_2 12 Tf", FormFonts.rename("/My#20Font 12 Tf") { seen.add(it); "${it}_2" })
        assertEquals(listOf("F1", "My Font"), seen)
    }

    @Test
    fun aTakenKeyGetsANumberUnlessItIsTheSameFont() {
        val fonts = mapOf("F1" to "Helvetica", "F1_2" to "Courier")
        fun key(font: String) = FormFonts.freeKey("F1", { it in fonts }, { fonts[it] == font })
        assertEquals("F1", key("Helvetica"))
        assertEquals("F1_2", key("Courier"))
        assertEquals("F1_3", key("Times-Roman"))
        assertEquals("F9", FormFonts.freeKey("F9", { it in fonts }, { false }))
    }
}
