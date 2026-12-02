package com.phoneuse.model.local

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** K07-2: the local provider's code makes no network calls (checked in its sources, which tests run beside). */
class LocalNoNetworkTest {
    private val forbidden = listOf(
        Regex("""\bokhttp3?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bjava\.net\b"""),
        Regex("""\bjavax\.net\b"""),
        Regex("""\bHttpURLConnection\b"""),
        Regex("""\bHttpsURLConnection\b"""),
        Regex("""\bURL\s*\("""),
        Regex("""\bURI\s*\("""),
        Regex("""\b(Datagram)?Socket\b"""),
        Regex("""\bktor\b""", RegexOption.IGNORE_CASE),
        Regex("""\bretrofit2?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bandroid\.net\.(http|wifi|ConnectivityManager)"""),
        Regex("""https?://"""),
        Regex("""\bDownloadManager\b"""),
        Regex("""\bAiPackManager\b"""),
    )

    private fun sources(): List<File> {
        val rel = "src/main/java/com/phoneuse/model/local"
        val dir = listOf(File(rel), File("app/$rel")).firstOrNull { it.isDirectory }
            ?: error("model/local sources not found from ${File(".").absolutePath}")
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test fun theLocalProviderHasNoNetworkCode() {
        val files = sources()
        assertTrue("expected the local provider's sources", files.size >= 5)
        val hits = files.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, line) ->
                forbidden.filter { it.containsMatchIn(line) }.map { "${f.name}:${i + 1}: ${line.trim()}" }
            }
        }
        assertTrue("network code in model/local:\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
