package com.phoneuse.privacy

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K08: no log line carries message or notification text, a prompt or a key. Android's log is readable over adb and in
 * bug reports, so a log call names what happened (the exception's class, counts, ids), never the content.
 */
class LogAuditTest {
    /** Debug builds only: the adb-only receiver (DUMP permission) prints the screen and model ids on request. */
    private val debugOnly = setOf("com/phoneuse/service/PhoneUseAccessibilityService.kt", "com/phoneuse/service/DebugProbes.kt")

    @Test fun noLogCallPrintsContentOrSecrets() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val found = mutableListOf<String>()
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val path = f.relativeTo(dir).invariantSeparatorsPath
            if (path in debugOnly) return@forEach
            f.readLines().forEachIndexed { i, line ->
                if (LOG_CALL.containsMatchIn(line) && CONTENT.containsMatchIn(line)) found += "$path:${i + 1}: ${line.trim()}"
            }
        }
        assertTrue("log calls with content or secrets:\n" + found.joinToString("\n"), found.isEmpty())
    }

    private companion object {
        val LOG_CALL = Regex("""\b(Log\.[vdiwe]|LOG\.(info|warning|fine|severe)|println)\(""")

        /** A template that prints text, a body, a title, a prompt, a key or a token, or a whole exception message of the model. */
        val CONTENT = Regex("""\$\{?[A-Za-z_.]*?(text|Text|body|Body|title|Title|prompt|Prompt|summary|Summary|apiKey|ApiKey|token|Token|secret|Secret|password)\b""")
    }
}
