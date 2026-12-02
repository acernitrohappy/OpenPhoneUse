package com.phoneuse.model.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** K12 (K11's tail): a verified download is moved in as the model and Settings shows its own name. */
class LocalModelFilesAdoptTest {
    @get:Rule val tmp = TemporaryFolder()

    private val files get() = LocalModelFiles(File(tmp.root, "local_model"))

    private fun download(name: String, body: ByteArray = LocalModelFiles.MAGIC + ByteArray(100) { 7 }) =
        File(tmp.root, "model_downloads/$name").apply {
            parentFile.mkdirs()
            writeBytes(body)
        }

    @Test fun theModelIsMovedInAndNamed() {
        val f = download("gemma-4-E4B-it.litertlm")
        val info = files.adopt(f, "gemma-4-E4B-it.litertlm")
        assertEquals(LocalModelFiles.Info("gemma-4-E4B-it.litertlm", 108), info)
        assertEquals(info, files.installed())
        assertFalse("moved, not copied", f.exists())
        assertTrue(files.modelFile.isFile)
    }

    @Test fun itReplacesTheModelThereAndKeepsTheGpuChoice() {
        val old = files
        old.install(LocalModelFiles.MAGIC.inputStream(), "mine.litertlm", null)
        old.gpu = false
        files.adopt(download("gemma-4-E2B-it.litertlm"), "gemma-4-E2B-it.litertlm")
        assertEquals("gemma-4-E2B-it.litertlm", files.installed()!!.name)
        assertFalse(files.gpu)
    }

    @Test fun aFileThatIsNotALiteRtLmModelIsLeftWhereItIs() {
        val f = download("x.litertlm", "not a model".toByteArray())
        try {
            files.adopt(f, "x.litertlm")
            fail("not a model")
        } catch (e: IOException) {
            assertTrue(f.exists())
            assertEquals(null, files.installed())
        }
    }
}
