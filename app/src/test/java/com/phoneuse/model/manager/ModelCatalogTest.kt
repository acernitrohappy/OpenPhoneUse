package com.phoneuse.model.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalog's entries are complete where they are downloadable, and nothing without a hash can be (K11-3). */
class ModelCatalogTest {
    private val pinned = Regex("""^https://huggingface\.co/litert-community/[A-Za-z0-9._-]+/resolve/[0-9a-f]{40}/[A-Za-z0-9._-]+$""")

    @Test fun gemma4E2bAndE4bAreDownloadableFromPinnedRevisions() {
        for (m in listOf(ModelCatalog.GEMMA4_E2B, ModelCatalog.GEMMA4_E4B)) {
            assertTrue(m.id, m.downloadable)
            assertEquals(ModelPurpose.LLM, m.purpose)
            assertTrue(m.url!!, pinned.matches(m.url!!))
            assertTrue("${m.id}: the file name is the URL's last part", m.url!!.endsWith("/" + m.fileName))
            assertTrue(m.fileName.endsWith(".litertlm"))
            assertTrue(m.sizeBytes!! > 1_000_000_000L)
            assertEquals(64, m.sha256!!.length)
            assertEquals("Apache-2.0", m.license)
        }
        assertEquals(8, ModelCatalog.GEMMA4_E2B.minRamGb)
        assertEquals(12, ModelCatalog.GEMMA4_E4B.minRamGb)
    }

    @Test fun theSpeechPlaceholdersAreListedButNotDownloadable() {
        for (m in listOf(ModelCatalog.SPEECH_TO_TEXT_RU, ModelCatalog.TEXT_TO_SPEECH_RU)) {
            assertTrue(m in ModelCatalog.all)
            assertNull(m.sha256)
            assertFalse(m.downloadable)
            assertEquals(ModelStatus.Unavailable, ModelStatuses.of(m, ready = false, partBytes = 0, work = null))
        }
    }

    @Test fun anyMissingDetailMakesAModelNotDownloadable() {
        val m = ModelCatalog.GEMMA4_E2B
        assertFalse(m.copy(sha256 = null).downloadable)
        assertFalse(m.copy(sha256 = m.sha256!!.uppercase()).downloadable)
        assertFalse(m.copy(sha256 = m.sha256!!.drop(1)).downloadable)
        assertFalse(m.copy(url = null).downloadable)
        assertFalse(m.copy(sizeBytes = null).downloadable)
        assertFalse(m.copy(sizeBytes = 0).downloadable)
        // The status screen offers no Download for it.
        assertEquals(ModelStatus.Unavailable, ModelStatuses.of(m.copy(sha256 = null), ready = false, partBytes = 0, work = null))
    }

    @Test fun idsAndFileNamesAreUnique() {
        assertEquals(ModelCatalog.all.size, ModelCatalog.all.map { it.id }.toSet().size)
        assertEquals(ModelCatalog.all.size, ModelCatalog.all.map { it.fileName }.toSet().size)
        assertEquals(ModelCatalog.GEMMA4_E4B, ModelCatalog.byId("gemma-4-e4b"))
        assertNull(ModelCatalog.byId("nope"))
        assertNull(ModelCatalog.byId(null))
    }
}
