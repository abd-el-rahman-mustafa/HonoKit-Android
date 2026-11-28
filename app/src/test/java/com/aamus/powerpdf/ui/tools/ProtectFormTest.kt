package com.aamus.powerpdf.ui.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Protect takes an open password and, optionally, a permissions password together. */
class ProtectFormTest {
    @Test fun anOpenAndAPermissionsPasswordTogether() {
        val o = protectOptions("open-me", "change-me", print = false, copy = true, edit = false, comment = true)
        assertEquals("open-me", o.userPassword)
        assertEquals("change-me", o.ownerPassword)
        assertEquals(false, o.allowPrint)
        assertEquals(false, o.allowModify)
        assertNull(protectProblem("open-me", "open-me", "change-me"))
    }

    @Test fun anEmptyPermissionsPasswordStaysUnset() {
        assertNull(protectOptions("open-me", "", true, true, true, true).ownerPassword)
    }

    @Test fun theTwoPasswordsMustDiffer() {
        assertEquals(ProtectProblem.Same, protectProblem("secret", "secret", "secret"))
        // Compared as readers key them: a decomposed é equals the precomposed one.
        assertEquals(ProtectProblem.Same, protectProblem("café", "café", "café"))
    }

    @Test fun commasAndMismatchesAreReported() {
        assertEquals(ProtectProblem.Comma, protectProblem("a,b", "a,b", ""))
        assertEquals(ProtectProblem.Comma, protectProblem("open", "open", "x,y"))
        assertEquals(ProtectProblem.Differ, protectProblem("open", "opne", ""))
        assertNull(protectProblem("open", "", ""))
    }
}
