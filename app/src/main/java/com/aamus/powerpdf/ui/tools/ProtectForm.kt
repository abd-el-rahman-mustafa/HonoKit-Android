package com.aamus.powerpdf.ui.tools

import com.aamus.powerpdf.engine.Passwords
import com.aamus.powerpdf.engine.ProtectOptions

/** What stops the Protect form, shown under its field. The engine checks the same again. */
enum class ProtectProblem { Comma, Differ, Same }

fun protectProblem(open: String, again: String, permissions: String): ProtectProblem? = when {
    open.contains(',') || permissions.contains(',') -> ProtectProblem.Comma
    again.isNotEmpty() && again != open -> ProtectProblem.Differ
    // The same password for both would make whoever opens the file its owner, with every right.
    open.isNotEmpty() && permissions.isNotEmpty() && Passwords.prepared(open) == Passwords.prepared(permissions) -> ProtectProblem.Same
    else -> null
}

/**
 * The open password and, when typed, a permissions password together (as Acrobat). Without one the
 * engine makes a random permissions password, so nobody can lift the restrictions later.
 */
fun protectOptions(open: String, permissions: String, print: Boolean, copy: Boolean, edit: Boolean, comment: Boolean) =
    ProtectOptions(open, permissions.ifEmpty { null }, print, copy, edit, comment)
