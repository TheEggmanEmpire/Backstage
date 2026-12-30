package com.eggman.backstage.testutil

import java.io.File

/** The programs of this machine, to check what a script left running. */
object Processes {
    /** A process whose arguments, joined by spaces, contain [part] is running. */
    fun running(part: String): Boolean = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty()
        .any { part in runCatching { File(it, "cmdline").readText().replace('\u0000', ' ') }.getOrDefault("") }
}
