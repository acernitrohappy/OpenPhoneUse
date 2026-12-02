package com.phoneuse.crash

import com.phoneuse.service.WindowsRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * K28-3: the guarded parts of the accessibility service record an error and go on; only the virtual machine's own
 * failures are thrown on.
 */
class GuardTest {
    private val recorded = ArrayList<Pair<String, Throwable>>()
    private val record: (String, Throwable) -> Unit = { w, t -> recorded += w to t }

    @Test fun anErrorIsRecordedAndTheFallbackReturned() {
        assertEquals(7, Guard.call("x", 7, record) { throw IllegalStateException() })
        assertEquals(3, Guard.call("x", 7, record) { 3 })
        assertFalse(Guard.run("overlay", record) { throw NoSuchMethodError("ColorOS") })
        assertTrue(Guard.run("ok", record) {})
        assertEquals(listOf("x", "overlay"), recorded.map { it.first })
        assertTrue(recorded[1].second is NoSuchMethodError)
    }

    @Test fun theVirtualMachinesFailuresAreThrownOn() {
        try {
            Guard.run("deep", record) { throw StackOverflowError() }
            fail("thrown on")
        } catch (_: StackOverflowError) {
        }
        try {
            Guard.run("memory", record) { throw OutOfMemoryError() }
            fail("thrown on")
        } catch (_: OutOfMemoryError) {
        }
        assertTrue(recorded.isEmpty())
    }

    @Test fun connectingGoesOnPastAFailingStep() {
        val ran = ArrayList<String>()
        val failed = Guard.steps(
            "connect.overlay" to { throw IllegalStateException("ComposeView") },
            "connect.debugReceiver" to { throw SecurityException("DUMP") },
            "connect.routines" to { ran += "routines" },
            "connect.windows" to { ran += "windows" },
            record = record,
        )
        assertEquals(2, failed)
        assertEquals(listOf("routines", "windows"), ran)
        assertEquals(listOf("connect.overlay", "connect.debugReceiver"), recorded.map { it.first })
    }

    @Test fun aWindowChangeSurvivesTheOverlayAndTheWindowsFailing() {
        // The overlay's hand-off update throws: the noise windows are still marked, nothing is thrown.
        val marked = ArrayList<List<Int>>()
        assertTrue(WindowsRefresh.run<Int>(read = { listOf(1, 2) }, ignore = { marked += it }, handoff = { throw IllegalArgumentException() }, record = record))
        assertEquals(listOf(listOf(1, 2)), marked)
        assertEquals("windows.handoff", recorded.single().first)
        // Marking fails: the hand-off bar still moves.
        recorded.clear()
        var moved = 0
        assertTrue(WindowsRefresh.run<Int>(read = { listOf(3) }, ignore = { throw IndexOutOfBoundsException() }, handoff = { moved++ }, record = record))
        assertEquals(1, moved)
        assertEquals("windows.ignored", recorded.single().first)
        // The system refuses the windows (between connections): nothing else runs, nothing is thrown or recorded.
        recorded.clear()
        assertFalse(WindowsRefresh.run<Int>(read = { throw IllegalStateException() }, ignore = { fail() }, handoff = { fail() }, record = record))
        assertTrue(recorded.isEmpty())
    }
}
