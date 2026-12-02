package com.phoneuse.model.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K11-1: the model and the warnings suggested for phones of 4, 6, 8 and 12 GB. */
class DeviceProfileTest {
    private val gib = (1L shl 30).toDouble()

    /** A phone whose Android reports [reportedGib] of memory (less than the size it is sold with). */
    private fun phone(reportedGib: Double, free: Long = 64_000_000_000L, abi: String = "arm64-v8a") =
        DeviceProfile((reportedGib * gib).toLong(), free, listOf(abi), 35)

    private val e2b = ModelCatalog.GEMMA4_E2B
    private val e4b = ModelCatalog.GEMMA4_E4B

    @Test fun reportedMemoryRoundsUpToTheSizePhonesAreSoldWith() {
        assertEquals(4, phone(3.6).ramGb)
        assertEquals(6, phone(5.5).ramGb)
        assertEquals(8, phone(7.3).ramGb)
        assertEquals(8, phone(8.0).ramGb)
        assertEquals(12, phone(11.2).ramGb)
        assertEquals(16, phone(15.0).ramGb)
        assertEquals(0, DeviceProfile.ramClassGb(0))
    }

    @Test fun fourGigabytes() {
        val p = phone(3.6)
        val r = p.recommend()
        assertEquals(e2b, r.model)
        assertEquals(listOf(FitWarning.LOW_MEMORY), r.warnings)
        assertEquals(listOf(FitWarning.LOW_MEMORY), p.fit(e4b).warnings)
    }

    @Test fun sixGigabytes() {
        val p = phone(5.5)
        val r = p.recommend()
        assertEquals(e2b, r.model)
        assertEquals(listOf(FitWarning.LOW_MEMORY), r.warnings)
        assertEquals(listOf(FitWarning.LOW_MEMORY), p.fit(e4b).warnings)
    }

    @Test fun eightGigabytes() {
        val p = phone(7.3)
        val r = p.recommend()
        assertEquals(e2b, r.model)
        assertEquals(emptyList<FitWarning>(), r.warnings)
        // E4B stays on offer, with the warning.
        assertEquals(listOf(FitWarning.LOW_MEMORY), p.fit(e4b).warnings)
    }

    @Test fun twelveGigabytes() {
        val p = phone(11.2)
        val r = p.recommend()
        assertEquals(e4b, r.model)
        assertEquals(emptyList<FitWarning>(), r.warnings)
        assertEquals(emptyList<FitWarning>(), p.fit(e2b).warnings)
    }

    @Test fun littleFreeSpaceIsWarnedButDoesNotChangeTheChoice() {
        val r = phone(7.3, free = 1_000_000_000L).recommend()
        assertEquals(e2b, r.model)
        assertEquals(listOf(FitWarning.NOT_ENOUGH_SPACE), r.warnings)
        // The file plus room for the engine's cache.
        val justEnough = e2b.sizeBytes!! + DeviceProfile.SPARE_BYTES
        assertEquals(emptyList<FitWarning>(), phone(7.3, free = justEnough).fit(e2b).warnings)
        assertEquals(listOf(FitWarning.NOT_ENOUGH_SPACE), phone(7.3, free = justEnough - 1).fit(e2b).warnings)
    }

    @Test fun aProcessorWithoutTheEngineIsWarned() {
        val r = phone(7.3, abi = "x86_64").recommend()
        assertEquals(e2b, r.model)
        assertEquals(listOf(FitWarning.UNSUPPORTED_ABI), r.warnings)
    }

    @Test fun onlyDownloadableModelsAreRecommended() {
        val noHash = e4b.copy(sha256 = null)
        assertEquals(e2b, phone(11.2).recommend(listOf(e2b, noHash)).model)
        assertNull(phone(11.2).recommend(listOf(noHash, ModelCatalog.STT_VOSK_RU, ModelCatalog.TTS_SUPERTONIC)).model)
        assertTrue(phone(11.2).recommend(emptyList()).warnings.isEmpty())
    }
}
