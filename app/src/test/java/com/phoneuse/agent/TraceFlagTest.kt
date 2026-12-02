package com.phoneuse.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K20, audit finding 8: tool calls and their results (typed text, SMS bodies, screens) are written to logcat only in
 * a build made with the trace flag. Before K20 every debug build, the one handed out, wrote them (BuildConfig.DEBUG).
 */
class TraceFlagTest {
    @Test fun traceIsOffInThisBuild() {
        assertFalse(TRACE_ON)
    }

    @Test fun theTraceIsGuardedByTheFlagNotByTheDebugBuild() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val loop = File(src, "com/phoneuse/agent/AgentLoop.kt").readText()
        val call = loop.indexOf("TRACE.info(")
        assertTrue(call > 0)
        val guard = loop.lastIndexOf("if (", call)
        assertTrue(loop.substring(guard, call), loop.substring(guard, call).startsWith("if (TRACE_ON)"))
        assertFalse(loop.contains("if (BuildConfig.DEBUG)"))
    }
}
