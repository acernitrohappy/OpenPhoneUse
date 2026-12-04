package com.phoneuse.voice

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K41: the release build's R8 must not rename or drop what the second pass needs. sherpa-onnx's JNI library
 * reads the config classes' fields by name (OfflineRecognizerConfig, OfflineModelConfig, OfflineTransducerModelConfig,
 * FeatureConfig) and builds OfflineRecognizerResult from native code, so the whole package must stay as it is.
 * The release-r8 job of GOLOS build proves that the release variant builds; this test proves the rule is there.
 */
class SherpaR8Test {
    private fun rules(): String {
        val f = listOf(File("sherpa-onnx-rules.pro"), File("app/sherpa-onnx-rules.pro")).firstOrNull { it.isFile }
            ?: error("sherpa-onnx-rules.pro not found from ${File(".").absolutePath}")
        return f.readText()
    }

    private fun gradle(): String =
        listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.isFile }.readText()

    @Test fun `the release build keeps every sherpa-onnx class whole, the offline recognizer included`() {
        val r = rules()
        assertTrue(r, Regex("""-keep\s+class\s+com\.k2fsa\.sherpa\.onnx\.\*\*\s*\{\s*\*;\s*\}""").containsMatchIn(r))
        assertTrue("the release build uses these rules", "\"sherpa-onnx-rules.pro\"" in gradle())
    }

    @Test fun `the second pass uses only sherpa-onnx classes and no reflection of its own`() {
        val rel = "src/main/java/com/phoneuse/voice"
        val dir = listOf(File(rel), File("app/$rel")).first { it.isDirectory }
        for (name in listOf("SecondPass.kt", "SherpaModels.kt", "VoiceEngines.kt", "RecognitionMode.kt")) {
            val text = File(dir, name).readText()
            for (bad in listOf("Class.forName", "::class.java.getDeclared", "getMethod(", "kotlin.reflect")) {
                assertTrue("$name uses $bad", bad !in text)
            }
        }
    }
}
