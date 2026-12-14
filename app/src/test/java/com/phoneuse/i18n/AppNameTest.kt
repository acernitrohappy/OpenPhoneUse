package com.phoneuse.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K27, K87: the product is called Lucirion Voice (in every language, untranslated; formerly GOLOS / ГОЛОС)
 * wherever the user or the model sees it. The original's name, OpenPhoneUse, stays only in the MIT authorship notice;
 * comments and technical ids are not text anyone sees.
 */
class AppNameTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun nameInEveryLanguage() {
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Lucirion Voice", APP_NAME)
        Lang.choose(AppLanguage.KOREAN)
        assertEquals("Lucirion Voice", APP_NAME)
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Lucirion Voice", APP_NAME)
    }

    @Test fun noOldNameInMainCodeStrings() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val found = mutableListOf<String>()
        var notices = 0
        src.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            for (s in stringLiterals(file.readText())) {
                if (!s.contains(OLD)) continue
                if (AUTHORSHIP.any { it in s }) notices++ else found += "${file.relativeTo(src)}: ${s.take(120)}"
            }
        }
        assertTrue(found.joinToString("\n"), found.isEmpty())
        // The notice itself is kept: English and Korean on the licenses screen, Russian in LangRu.kt (key and value).
        assertTrue("authorship notices: $notices", notices >= 4)
    }

    /** K87: the old product name is gone from every string in the main code but technical ids nobody sees. */
    @Test fun noFormerProductNameInMainCodeStrings() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val found = mutableListOf<String>()
        src.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            for (s in stringLiterals(file.readText())) {
                if (FORMER.none { it.containsMatchIn(s) }) continue
                if (TECHNICAL.any { it.containsMatchIn(s) }) continue
                found += "${file.relativeTo(src)}: ${s.take(120)}"
            }
        }
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }

    @Test fun theLicensesScreenNamesTheOriginal() {
        Lang.choose(AppLanguage.RUSSIAN)
        val notice = tr(
            "Lucirion Voice is based on OpenPhoneUse (MIT), © the OpenPhoneUse authors. Its own code is under the MIT License. This build also bundles the libraries below, each under its own license.",
            "",
        )
        assertTrue(notice, notice.startsWith("Lucirion Voice основан на OpenPhoneUse (MIT), © авторы OpenPhoneUse."))
    }

    @Test fun scannerSeesStringsNotComments() {
        val code = """
            // OpenPhoneUse in a line comment
            /* OpenPhoneUse in a block /* nested */ comment */
            val a = "x ${'$'}{if (b) "OpenPhoneUse" else "y"} z"
            val c = '"'
            val d = ${"\"\"\""}raw OpenPhoneUse${"\"\"\""}
            val e = "image/*" // and OpenPhoneUse
            val f = "esc \" OpenPhoneUse"
        """.trimIndent()
        val hits = stringLiterals(code).filter { OLD in it }
        assertEquals(hits.toString(), listOf("OpenPhoneUse", "raw OpenPhoneUse", "esc \" OpenPhoneUse"), hits)
    }

    private companion object {
        const val OLD = "OpenPhoneUse"

        /** K87: the former product name, as a word (golos-pc://, com.golosai.app and GOLOS-SANDBOX are ids, not names). */
        val FORMER = listOf(Regex("ГОЛОС"), Regex("(?<![A-Za-z0-9_-])GOLOS(?![A-Za-z0-9_:-])"))

        /**
         * Strings no user sees: a model catalog's provenance note ("GOLOS K10 report"), wake lock tags ("GOLOS:run"),
         * the media session's debug tag ("GOLOS") and a log line.
         */
        val TECHNICAL = listOf(Regex("^GOLOS K[0-9]"), Regex("^GOLOS$"), Regex("^self-check: could not bring GOLOS back$"))

        /** The only text that may name the original: its MIT authorship notice (en, ko, ru). */
        val AUTHORSHIP = listOf("Lucirion Voice is based on OpenPhoneUse (MIT)", "Lucirion Voice는 OpenPhoneUse(MIT", "Lucirion Voice основан на OpenPhoneUse (MIT)")

        /**
         * The contents of Kotlin string literals in [src] ("...", raw strings, string templates' nested strings),
         * skipping line, block (nested) and KDoc comments and char literals.
         */
        fun stringLiterals(src: String): List<String> = Scanner(src).run()
    }

    /** Just enough of Kotlin's lexer to tell string literals from comments and code. */
    private class Scanner(private val src: String) {
        private val out = mutableListOf<String>()
        private var i = 0

        fun run(): List<String> {
            code(endOnBrace = false)
            return out
        }

        private fun code(endOnBrace: Boolean) {
            var depth = 0
            while (i < src.length) {
                val c = src[i]
                when {
                    src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
                    src.startsWith("/*", i) -> blockComment()
                    src.startsWith("\"\"\"", i) -> {
                        i += 3
                        string(raw = true)
                    }
                    c == '"' -> {
                        i++
                        string(raw = false)
                    }
                    c == '\'' -> {
                        i++
                        while (i < src.length && src[i] != '\'') {
                            if (src[i] == '\\') i++
                            i++
                        }
                        i++
                    }
                    c == '{' -> {
                        depth++
                        i++
                    }
                    c == '}' -> {
                        i++
                        if (endOnBrace && depth == 0) return
                        depth--
                    }
                    else -> i++
                }
            }
        }

        private fun blockComment() {
            var nest = 0
            while (i < src.length) {
                when {
                    src.startsWith("/*", i) -> {
                        nest++
                        i += 2
                    }
                    src.startsWith("*/", i) -> {
                        nest--
                        i += 2
                        if (nest == 0) return
                    }
                    else -> i++
                }
            }
        }

        private fun string(raw: Boolean) {
            val sb = StringBuilder()
            while (i < src.length) {
                when {
                    raw && src.startsWith("\"\"\"", i) -> {
                        i += 3
                        while (i < src.length && src[i] == '"') {
                            sb.append('"')
                            i++
                        }
                        break
                    }
                    !raw && src[i] == '"' -> {
                        i++
                        break
                    }
                    !raw && src[i] == '\\' && i + 1 < src.length -> {
                        sb.append(src[i + 1])
                        i += 2
                    }
                    src.startsWith("\${", i) -> {
                        i += 2
                        code(endOnBrace = true)
                        sb.append('\u0000')
                    }
                    else -> {
                        sb.append(src[i])
                        i++
                    }
                }
            }
            out += sb.toString()
        }
    }
}
