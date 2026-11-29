package com.aamus.powerpdf.data

import java.io.IOException

/**
 * A save the storage refused (read-only, no write grant, full, gone), told apart from an engine
 * failure, so the message can say how to keep the work: the file and the changes are kept, and
 * Save as saves a copy (over the open file) or picks another place (a new file).
 */
object SaveRefusal {
    /** Where the bytes were being written when it failed; null before any writing. */
    enum class Where { InPlace, NewPlace }

    enum class Kind { InPlace, NewPlace }

    fun of(e: Throwable, where: Where?): Kind? {
        if (where == null) return null
        if (e !is IOException && e !is SecurityException) return null
        return if (where == Where.InPlace) Kind.InPlace else Kind.NewPlace
    }
}
