package com.phoneuse.model.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The status shown for a model, and the 10 % steps that TalkBack reads out. */
class ModelStatusTest {
    private val m = ModelCatalog.GEMMA4_E2B
    private val size = m.sizeBytes!!

    private fun of(work: WorkSnapshot?, ready: Boolean = false, part: Long = 0) = ModelStatuses.of(m, ready, part, work)

    @Test fun eachStateOfTheJobHasItsStatus() {
        assertEquals(ModelStatus.NotDownloaded(0), of(null))
        assertEquals(ModelStatus.NotDownloaded(50), of(null, part = size / 2))
        assertEquals(ModelStatus.Waiting(wifiOnly = true, percent = 0), of(WorkSnapshot(WorkSnapshot.State.QUEUED)))
        assertEquals(ModelStatus.Waiting(wifiOnly = false, percent = 25), of(WorkSnapshot(WorkSnapshot.State.QUEUED, wifiOnly = false), part = size / 4))
        assertEquals(
            ModelStatus.Downloading(42),
            of(WorkSnapshot(WorkSnapshot.State.RUNNING, phase = WorkSnapshot.PHASE_DOWNLOAD, done = size * 42 / 100 + 1, total = size)),
        )
        // Running, no progress reported yet: the kept part.
        assertEquals(ModelStatus.Downloading(30), of(WorkSnapshot(WorkSnapshot.State.RUNNING), part = size * 3 / 10 + 1))
        assertEquals(ModelStatus.Verifying(10), of(WorkSnapshot(WorkSnapshot.State.RUNNING, phase = WorkSnapshot.PHASE_VERIFY, done = 10, total = 100)))
        assertEquals(ModelStatus.Verifying(100), of(WorkSnapshot(WorkSnapshot.State.RUNNING, phase = WorkSnapshot.PHASE_CONNECT)))
        assertEquals(ModelStatus.Ready, of(WorkSnapshot(WorkSnapshot.State.SUCCEEDED), ready = true))
        assertEquals(ModelStatus.Ready, of(null, ready = true))
        // Deleted after it succeeded.
        assertEquals(ModelStatus.NotDownloaded(0), of(WorkSnapshot(WorkSnapshot.State.SUCCEEDED)))
        assertEquals(
            ModelStatus.Failed(ModelDownloader.CHECKSUM),
            of(WorkSnapshot(WorkSnapshot.State.FAILED, error = ModelDownloader.CHECKSUM)),
        )
        assertEquals(ModelStatus.NotDownloaded(0), of(WorkSnapshot(WorkSnapshot.State.CANCELLED)))
    }

    @Test fun progressIsSpokenEveryTenPercent() {
        val steps = ProgressSteps(10)
        val said = (0..100).mapNotNull { steps.next(it) }
        assertEquals((0..100 step 10).toList(), said)
        // Repeats and small moves say nothing; a new phase starts again.
        assertNull(steps.next(100))
        steps.reset()
        assertEquals(0, steps.next(3))
        assertNull(steps.next(9))
        assertEquals(10, steps.next(10))
        assertEquals(30, steps.next(37))
        assertEquals(100, steps.next(250))
    }
}
