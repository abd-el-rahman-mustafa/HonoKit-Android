package com.aamus.powerpdf.data

import com.aamus.powerpdf.engine.PdfException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

/** A save the storage refused says how to keep the work: Save as for the open file, another place for a new one. */
class SaveRefusalTest {
    @Test fun aRefusedWriteOverTheOpenFilePointsToSaveAs() {
        assertEquals(SaveRefusal.Kind.InPlace, SaveRefusal.of(IOException("EACCES"), SaveRefusal.Where.InPlace))
        assertEquals(SaveRefusal.Kind.InPlace, SaveRefusal.of(SecurityException("no write grant"), SaveRefusal.Where.InPlace))
        assertEquals(SaveRefusal.Kind.InPlace, SaveRefusal.of(FileNotFoundException("gone"), SaveRefusal.Where.InPlace))
    }

    @Test fun aRefusedWriteToANewPlaceAsksForAnother() {
        assertEquals(SaveRefusal.Kind.NewPlace, SaveRefusal.of(IOException("ENOSPC"), SaveRefusal.Where.NewPlace))
    }

    @Test fun anythingElseIsNotARefusal() {
        assertEquals(null, SaveRefusal.of(IOException("EACCES"), null))
        assertEquals(null, SaveRefusal.of(PdfException(PdfException.Code.Corrupt, "bad"), SaveRefusal.Where.InPlace))
        assertEquals(null, SaveRefusal.of(IllegalStateException("bug"), SaveRefusal.Where.InPlace))
    }
}
