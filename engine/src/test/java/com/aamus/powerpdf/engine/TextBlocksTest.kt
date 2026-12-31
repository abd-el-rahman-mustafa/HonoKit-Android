package com.aamus.powerpdf.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Text blocks that save and restore the state inside themselves, written without q and Q (desktop decisions §157). */
class TextBlocksTest {
    private fun flat(s: String, state: TextBlocks.State = TextBlocks.State()) = TextBlocks.flat(s, state)?.replace(Regex(" +"), " ")

    @Test
    fun aBlockThatOnlyMovesLosesItsSave() {
        assertEquals(
            "BT /F1 12 Tf 110 650 Td (SECRET) Tj 0 -140 Td 100 0 Td (AAA) Tj (BBB) Tj 0 -40 Td (CCC) Tj ET",
            flat("BT /F1 12 Tf 110 650 Td (SECRET) Tj 0 -140 Td q 100 0 Td (AAA) Tj Q (BBB) Tj 0 -40 Td (CCC) Tj ET"),
        )
    }

    @Test
    fun whatChangedIsSetBack() {
        assertEquals(
            "0 0 1 rg BT /F1 12 Tf (S) Tj 1 0 0 rg /F1 20 Tf 3 Tc (AAA) Tj 0 0 1 rg /F1 12 Tf 0 Tc (BBB) Tj ET",
            flat("0 0 1 rg BT /F1 12 Tf (S) Tj q 1 0 0 rg /F1 20 Tf 3 Tc (AAA) Tj Q (BBB) Tj ET"),
        )
        // The leading set by TD, the spacing set by ".
        assertEquals(
            "BT 9 TL /F1 12 Tf 0 -14 TD 1 2 (a) \" 9 TL 0 Tw 0 Tc (b) Tj ET",
            flat("BT 9 TL /F1 12 Tf q 0 -14 TD 1 2 (a) \" Q (b) Tj ET"),
        )
    }

    @Test
    fun oneSaveInsideAnother() {
        assertEquals(
            "BT /F1 12 Tf 0.5 g /DeviceRGB cs 1 0 0 scn (AAA) Tj 0.5 g (BBB) Tj 0 g 0 -40 Td (CCC) Tj ET",
            flat("BT /F1 12 Tf q 0.5 g q /DeviceRGB cs 1 0 0 scn (AAA) Tj Q (BBB) Tj Q 0 -40 Td (CCC) Tj ET"),
        )
    }

    @Test
    fun aColourIsSetBackInItsOwnSpace() {
        assertEquals("/CS cs 0.2 scn BT /F1 9 Tf 1 g /CS cs 0.2 scn (b) Tj ET", flat("/CS cs 0.2 scn BT /F1 9 Tf q 1 g Q (b) Tj ET"))
        assertEquals("0 g 0.5 sc BT /F1 9 Tf 1 0 0 rg /DeviceGray cs 0.5 sc (b) Tj ET", flat("0 g 0.5 sc BT /F1 9 Tf q 1 0 0 rg Q (b) Tj ET"))
        assertEquals("BT /F1 9 Tf /Pattern CS /P1 SCN 0 G (b) Tj ET", flat("BT /F1 9 Tf q /Pattern CS /P1 SCN Q (b) Tj ET"))
    }

    @Test
    fun whatCannotBeSetBackIsLeftAsItIs() {
        assertNull(flat("BT /F1 12 Tf q /GS1 gs (a) Tj Q (b) Tj ET"))
        assertNull(flat("BT /F1 12 Tf q 1 0 0 1 5 5 cm (a) Tj Q (b) Tj ET"))
        // Nor the save around it; one beside it still goes.
        assertNull(flat("BT /F1 12 Tf q 1 g q /GS1 gs Q Q (b) Tj ET"))
        assertEquals("BT /F1 12 Tf q /GS1 gs Q 1 g 0 g ET", flat("BT /F1 12 Tf q /GS1 gs Q q 1 g Q ET"))
        // No font set before: there is none to set back.
        assertNull(flat("BT q /F1 12 Tf (a) Tj Q ET"))
    }

    @Test
    fun savesOutsideTextBlocksStay() {
        assertNull(flat("q 1 0 0 1 5 5 cm BT /F1 12 Tf (q Q) Tj ET Q q BI /W 1 /H 1 ID BT q Q ET EI Q"))
        // What Q outside restores is what the next block sets back.
        assertEquals("q 1 g Q BT 0.5 g 0 g ET", flat("q 1 g Q BT q 0.5 g Q ET"))
    }

    @Test
    fun theStateGoesOnFromOneStreamToTheNext() {
        val state = TextBlocks.State()
        assertNull(flat("/F2 8 Tf q 1 0 0 rg", state))
        assertEquals("BT 0 g /F1 9 Tf (a) Tj 1 0 0 rg /F2 8 Tf ET Q", flat("BT q 0 g /F1 9 Tf (a) Tj Q ET Q", state))
        assertEquals("BT 1 g 0 g ET", flat("BT q 1 g Q ET", state))
    }

    @Test
    fun theLeadingIsMadeExplicitAfterIt() {
        val flat = TextBlocks.flat("BT /F1 9 Tf 10 TL q 12 TL T* (a) Tj Q T* (b) Tj ET")!!
        assertEquals("BT /F1 9 Tf 10 TL 12 TL 0 -12 Td (a) Tj 10 TL 0 -10 Td (b) Tj ET", ContentFix.explicitLeading(flat)!!.replace(Regex(" +"), " "))
    }
}
