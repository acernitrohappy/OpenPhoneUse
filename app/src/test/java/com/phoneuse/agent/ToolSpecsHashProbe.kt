package com.phoneuse.agent

import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** TEMPORARY (K12): prints the new full tool-list hash in the build log as this test's name; removed next commit. */
@RunWith(Parameterized::class)
class ToolSpecsHashProbe(private val hash: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): List<Array<Any>> = listOf(arrayOf(ToolSpecsPinTest().fullHashForProbe()))
    }

    @Test fun probe() = fail("full tool-list hash: $hash")
}
