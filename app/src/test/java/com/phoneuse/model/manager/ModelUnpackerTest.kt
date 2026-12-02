package com.phoneuse.model.manager

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** K12-1: a voice model archive is checked and unpacked into its folder, and an unsafe or wrong one writes nothing. */
class ModelUnpackerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** One tar entry: [type] '0' file, '5' folder, '2' symbolic link. */
    private class Entry(val name: String, val data: ByteArray = ByteArray(0), val type: Char = '0', val link: String = "")

    /**
     * A ustar archive written by hand, so the names stay exactly as given (a library writer would clean "/x" and
     * "../x" up, which is what an attacker's archive does not do), then bzip2-compressed.
     */
    private fun tarBz2(entries: List<Entry>): ByteArray {
        val tar = ByteArrayOutputStream()
        for (e in entries) {
            val h = ByteArray(512)
            fun put(at: Int, len: Int, s: String) {
                val b = s.toByteArray(Charsets.UTF_8)
                require(b.size <= len) { "field too long: $s" }
                System.arraycopy(b, 0, h, at, b.size)
            }
            fun octal(at: Int, len: Int, v: Long) = put(at, len, v.toString(8).padStart(len - 1, '0'))
            put(0, 100, e.name)
            octal(100, 8, if (e.type == '5') 493 else 420)
            octal(108, 8, 0)
            octal(116, 8, 0)
            octal(124, 12, if (e.type == '0') e.data.size.toLong() else 0)
            octal(136, 12, 1_700_000_000)
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            h[156] = e.type.code.toByte()
            put(157, 100, e.link)
            put(257, 6, "ustar")
            put(263, 2, "00")
            val sum = h.sumOf { it.toInt() and 0xff }
            put(148, 7, sum.toString(8).padStart(6, '0'))
            tar.write(h)
            if (e.type == '0') {
                tar.write(e.data)
                val pad = (512 - e.data.size % 512) % 512
                tar.write(ByteArray(pad))
            }
        }
        tar.write(ByteArray(1024))
        val out = ByteArrayOutputStream()
        BZip2CompressorOutputStream(out).use { it.write(tar.toByteArray()) }
        return out.toByteArray()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val contents = ArchiveContents(
        installDir = "voice_models/stt/ru",
        files = listOf("tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx"),
        unpackedBytes = 10_000,
    )

    private val top = "sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16"

    private fun voskEntries(extra: List<Entry> = emptyList()) = listOf(
        Entry("$top/", type = '5'),
        Entry("$top/README.md", "readme".toByteArray()),
        Entry("$top/tokens.txt", "<blk> 0\n".toByteArray()),
        Entry("$top/encoder.int8.onnx", ByteArray(3000) { 1 }),
        Entry("$top/decoder.onnx", ByteArray(2000) { 2 }),
        Entry("$top/joiner.int8.onnx", ByteArray(1000) { 3 }),
        Entry("$top/bpe.model", ByteArray(500) { 4 }),
        Entry("$top/test_wavs/", type = '5'),
        Entry("$top/test_wavs/0.wav", ByteArray(700) { 5 }),
    ) + extra

    private fun archiveFile(bytes: ByteArray): File = File(tmp.root, "model_downloads/m.tar.bz2").apply {
        parentFile.mkdirs()
        writeBytes(bytes)
    }

    private val filesDir get() = File(tmp.root, "files")
    private val target get() = File(filesDir, contents.installDir)

    /** Every file under the app's files folder (what the unpacker could have written). */
    private fun written(): List<String> = filesDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(filesDir).path }.toList()

    private fun refused(bytes: ByteArray, sha256: String = sha(bytes)): ModelDownloader.Failure {
        val archive = archiveFile(bytes)
        try {
            ModelUnpacker.unpack(archive, sha256, contents, target)
            fail("the archive must be refused")
            throw AssertionError()
        } catch (e: ModelDownloader.Failure) {
            assertFalse("no model folder", target.exists())
            assertEquals("nothing written", emptyList<String>(), written())
            assertFalse("no unpacking folder left", target.parentFile.listFiles().orEmpty().any { it.name.startsWith(".") })
            return e
        }
    }

    @Test fun anArchiveWithTheNeededFilesGoesIntoTheRightFolder() {
        val bytes = tarBz2(voskEntries())
        val archive = archiveFile(bytes)
        ModelUnpacker.unpack(archive, sha(bytes), contents, target)

        assertEquals(File(tmp.root, "files/voice_models/stt/ru"), target)
        assertEquals(contents.files.sorted(), target.list()!!.sorted())
        assertArrayEquals(ByteArray(3000) { 1 }, File(target, "encoder.int8.onnx").readBytes())
        assertEquals("<blk> 0\n", File(target, "tokens.txt").readText())
        // README, bpe.model and test_wavs/ are not taken; the archive is gone.
        assertFalse(File(target, "README.md").exists())
        assertFalse(File(target, "test_wavs").exists())
        assertFalse(archive.exists())
        assertTrue(ModelUnpacker.unpacked(target, contents))
        // And it is what the voice engines read.
        assertTrue(com.phoneuse.voice.LocalVoiceModels.stt(File(filesDir, "voice_models"), "ru-RU") != null)
    }

    @Test fun theModelsLicenseIsKeptWhenThereIsOne() {
        val bytes = tarBz2(voskEntries(listOf(Entry("$top/LICENSE", "Apache License".toByteArray()))))
        ModelUnpacker.unpack(archiveFile(bytes), sha(bytes), contents, target)
        assertEquals("Apache License", File(target, "LICENSE").readText())
    }

    @Test fun aPathLeavingTheFolderRefusesTheWholeArchive() {
        val e = refused(tarBz2(voskEntries(listOf(Entry("$top/../evil", "x".toByteArray())))))
        assertEquals(ModelDownloader.BAD_ARCHIVE, e.code)
        assertFalse(File(tmp.root, "files/voice_models/stt/evil").exists())
        // Also when the bad entry comes first, and as a plain "../".
        refused(tarBz2(listOf(Entry("../evil", "x".toByteArray())) + voskEntries()))
        assertFalse(File(tmp.root, "evil").exists())
    }

    @Test fun anAbsolutePathRefusesTheWholeArchive() {
        val e = refused(tarBz2(voskEntries(listOf(Entry("/tmp/evil", "x".toByteArray())))))
        assertEquals(ModelDownloader.BAD_ARCHIVE, e.code)
        assertFalse(File("/tmp/evil").exists())
        refused(tarBz2(voskEntries(listOf(Entry("C:/evil", "x".toByteArray())))))
        refused(tarBz2(voskEntries(listOf(Entry("$top\\..\\evil", "x".toByteArray())))))
    }

    @Test fun aLinkRefusesTheWholeArchive() {
        refused(tarBz2(voskEntries(listOf(Entry("$top/tokens2.txt", type = '2', link = "/etc/passwd")))))
    }

    @Test fun aWrongSha256IsRefusedBeforeAnythingIsRead() {
        val bytes = tarBz2(voskEntries())
        val e = refused(bytes, sha256 = sha(bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }))
        assertTrue(e is ModelDownloader.Failure.ChecksumMismatch)
        assertEquals(ModelDownloader.CHECKSUM, e.code)
        assertFalse("a damaged archive is deleted", File(tmp.root, "model_downloads/m.tar.bz2").exists())
    }

    @Test fun aMissingOrEmptyNeededFileIsRefused() {
        val noJoiner = voskEntries().filterNot { it.name.endsWith("joiner.int8.onnx") }
        assertEquals(ModelDownloader.BAD_ARCHIVE, refused(tarBz2(noJoiner)).code)
        val emptyJoiner = noJoiner + Entry("$top/joiner.int8.onnx", ByteArray(0))
        assertEquals(ModelDownloader.BAD_ARCHIVE, refused(tarBz2(emptyJoiner)).code)
    }

    @Test fun moreThanTheModelTakesIsRefused() {
        val big = voskEntries().map { if (it.name.endsWith("encoder.int8.onnx")) Entry(it.name, ByteArray(20_000)) else it }
        assertEquals(ModelDownloader.BAD_ARCHIVE, refused(tarBz2(big)).code)
    }

    @Test fun somethingThatIsNotATarBz2IsRefused() {
        assertEquals(ModelDownloader.BAD_ARCHIVE, refused("not an archive at all".toByteArray()).code)
    }

    @Test fun notEnoughSpaceWritesNothing() {
        val bytes = tarBz2(voskEntries())
        val archive = archiveFile(bytes)
        try {
            ModelUnpacker.unpack(archive, sha(bytes), contents, target, freeSpace = { 1_000L })
            fail("no space")
        } catch (e: ModelDownloader.Failure.NotEnoughSpace) {
            assertEquals(ModelDownloader.NO_SPACE, e.code)
        }
        assertFalse(target.exists())
        // Kept: with more room the same archive is unpacked without a new download.
        assertTrue(archive.exists())
    }

    @Test fun aNewModelReplacesTheOldFolderAsAWhole() {
        target.mkdirs()
        File(target, "model.onnx").writeBytes(ByteArray(10) { 9 })
        File(target, "tokens.txt").writeText("old")
        val bytes = tarBz2(voskEntries())
        ModelUnpacker.unpack(archiveFile(bytes), sha(bytes), contents, target)
        assertFalse("the other recognizer's file is gone", File(target, "model.onnx").exists())
        assertEquals("<blk> 0\n", File(target, "tokens.txt").readText())
        assertFalse(File(target.parentFile, ".ru.old").exists())
    }

    @Test fun safePathKeepsOnlyNamesInsideTheFolder() {
        assertEquals(listOf("a", "b.onnx"), ModelUnpacker.safePath("a/b.onnx"))
        assertEquals(listOf("a", "b"), ModelUnpacker.safePath("./a//b"))
        assertEquals(listOf("a"), ModelUnpacker.safePath("a/"))
        for (bad in listOf("", "/a", "\\a", "C:a", "c:/a", "a/../b", "..", "a/..", "a\\b", "a\u0000b", ".", "./")) {
            assertNull(bad, ModelUnpacker.safePath(bad))
        }
    }
}
