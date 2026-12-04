package com.phoneuse.model.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.phoneuse.voice.LocalVoiceModels
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File

/** The catalog's entries are complete where they are downloadable, and nothing without a hash can be (K11-3). */
class ModelCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pinned = Regex("""^https://huggingface\.co/litert-community/[A-Za-z0-9._-]+/resolve/[0-9a-f]{40}/[A-Za-z0-9._-]+$""")

    @Test fun gemma4E2bAndE4bAreDownloadableFromPinnedRevisions() {
        for (m in listOf(ModelCatalog.GEMMA4_E2B, ModelCatalog.GEMMA4_E4B)) {
            assertTrue(m.id, m.downloadable)
            assertEquals(ModelPurpose.LLM, m.purpose)
            assertTrue(m.url!!, pinned.matches(m.url))
            assertTrue("${m.id}: the file name is the URL's last part", m.url.endsWith("/" + m.fileName))
            assertTrue(m.fileName.endsWith(".litertlm"))
            assertTrue(m.sizeBytes!! > 1_000_000_000L)
            assertEquals(64, m.sha256!!.length)
            assertEquals("Apache-2.0", m.license)
        }
        assertEquals(8, ModelCatalog.GEMMA4_E2B.minRamGb)
        assertEquals(12, ModelCatalog.GEMMA4_E4B.minRamGb)
    }

    private val sherpaRelease =
        Regex("""^https://github\.com/k2-fsa/sherpa-onnx/releases/download/(asr|tts)-models/[A-Za-z0-9._-]+\.tar\.bz2$""")

    /** K12-2 (+ K41 GigaAM): the voice models are complete: address, size, SHA-256, license, and what to unpack where. */
    @Test fun theVoiceModelsHaveEveryDetail() {
        assertEquals(
            listOf(ModelCatalog.STT_VOSK_RU, ModelCatalog.STT_TONE_RU, ModelCatalog.STT_GIGAAM_RU, ModelCatalog.TTS_SUPERTONIC),
            ModelCatalog.voice,
        )
        for (m in ModelCatalog.voice) {
            assertTrue(m in ModelCatalog.all)
            assertTrue(m.id, m.downloadable)
            assertTrue(m.url!!, sherpaRelease.matches(m.url))
            assertTrue("${m.id}: the file name is the URL's last part", m.url.endsWith("/" + m.fileName))
            assertTrue(m.sizeBytes!! > 10_000_000L)
            assertTrue(m.sha256!!.matches(Regex("[0-9a-f]{64}")))
            assertTrue(m.id, !m.license.isNullOrBlank())
            assertTrue(m.id, ModelDownloader.isModelSource(m.url.toHttpUrl()))
            val a = m.archive!!
            assertTrue(a.files.isNotEmpty())
            assertTrue(a.unpackedBytes > m.sizeBytes)
            assertTrue(a.installDir.startsWith(LocalVoiceModels.ROOT_DIR + "/"))
            assertEquals(ModelStatus.NotDownloaded(), ModelStatuses.of(m, ready = false, partBytes = 0, work = null))
        }
        // The hashes the K10 report took from GitHub's asset digests, checked against the downloaded archives.
        assertEquals("6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8", ModelCatalog.STT_VOSK_RU.sha256)
        assertEquals("b9c907450e99a6e5049e279bf18368a17db0bdc5e63b7fa978943138debbe3ae", ModelCatalog.STT_TONE_RU.sha256)
        assertEquals("82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427", ModelCatalog.TTS_SUPERTONIC.sha256)
        assertEquals(ModelPurpose.SPEECH_TO_TEXT, ModelCatalog.STT_VOSK_RU.purpose)
        assertEquals(ModelPurpose.SPEECH_TO_TEXT, ModelCatalog.STT_TONE_RU.purpose)
        assertEquals(ModelPurpose.TEXT_TO_SPEECH, ModelCatalog.TTS_SUPERTONIC.purpose)
    }

    /**
     * K12-2: Supertonic's weights are under OpenRAIL-M: marked as a license with limits, with a link to its text.
     * Every other model is Apache-2.0, except GigaAM (K41): MIT, also without limits on use.
     */
    @Test fun onlySupertonicHasALicenseWithRestrictions() {
        val voice = ModelCatalog.TTS_SUPERTONIC
        assertEquals("OpenRAIL-M", voice.license)
        assertTrue(voice.licenseRestricted)
        assertEquals("https://huggingface.co/Supertone/supertonic-3/blob/main/LICENSE", voice.licenseUrl)
        for (m in ModelCatalog.all - voice) {
            assertFalse(m.id, m.licenseRestricted)
            assertEquals(m.id, if (m == ModelCatalog.STT_GIGAAM_RU) "MIT" else "Apache-2.0", m.license)
        }
    }

    /**
     * K41: GigaAM v3 RNN-T, the second pass. Its address, size and SHA-256 are those the K32 bench checked the archive
     * against (bench/voice/engines.json, id gigaam-v3-rnnt); MIT; meant for 8 GB phones; unpacked into its own folder
     * (refine/ru), so it sits beside Vosk or T-one instead of replacing it, with the files LocalVoiceModels.refiner reads.
     */
    @Test fun gigaamIsTheSecondPassWithTheBenchsHashAndItsOwnFolder() {
        val m = ModelCatalog.STT_GIGAAM_RU
        assertEquals(listOf(m), ModelCatalog.secondPass)
        assertEquals(ModelPurpose.SPEECH_TO_TEXT, m.purpose)
        assertEquals(listOf("ru"), m.languages)
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-transducer-giga-am-v3-russian-2025-12-16.tar.bz2",
            m.url,
        )
        assertEquals(167_388_020L, m.sizeBytes)
        assertEquals("20a439491904b839f35eb8efaa3d99cbfaaad0c6dcba22d06ff218bb0056772d", m.sha256)
        assertTrue(m.downloadable)
        assertEquals("MIT", m.license)
        assertFalse(m.licenseRestricted)
        assertEquals(8, m.minRamGb)
        // A 6 GB phone gets the memory warning in the download dialog; an 8 GB one does not.
        val six = DeviceProfile(6L shl 30, 10L shl 30, listOf("arm64-v8a"), 34)
        val eight = DeviceProfile(8L shl 30, 10L shl 30, listOf("arm64-v8a"), 34)
        assertTrue(FitWarning.LOW_MEMORY in six.fit(m).warnings)
        assertTrue(eight.fit(m).warnings.isEmpty())
        // Not an LLM: the language model suggestion is unchanged.
        assertEquals(ModelCatalog.GEMMA4_E2B, eight.recommend().model)

        val a = m.archive!!
        assertEquals("${LocalVoiceModels.ROOT_DIR}/${LocalVoiceModels.REFINE_DIR}/ru", a.installDir)
        assertEquals(listOf("tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.onnx"), a.files)
        assertEquals(229_344_179L, a.unpackedBytes)
        val root = File(tmp.root, LocalVoiceModels.ROOT_DIR)
        assertNull(LocalVoiceModels.refiner(root, "ru"))
        val dir = File(tmp.root, a.installDir).apply { mkdirs() }
        a.files.forEach { File(dir, it).writeBytes(byteArrayOf(1)) }
        val refiner = LocalVoiceModels.refiner(root, "ru-RU")!!
        assertEquals("encoder.int8.onnx", refiner.encoder.name)
        assertEquals("ru", refiner.language)
        // It is not a streaming recognizer: on its own it does not make the phone listen locally.
        assertNull(LocalVoiceModels.stt(root, "ru"))
    }

    /** The unpacked folders are the ones voice/LocalVoiceModels reads, with the files it needs. */
    @Test fun theVoiceModelsUnpackWhereTheVoiceEnginesLook() {
        val stt = "${LocalVoiceModels.ROOT_DIR}/${LocalVoiceModels.STT_DIR}/ru"
        assertEquals(stt, ModelCatalog.STT_VOSK_RU.archive!!.installDir)
        assertEquals(stt, ModelCatalog.STT_TONE_RU.archive!!.installDir)
        assertEquals("${LocalVoiceModels.ROOT_DIR}/${LocalVoiceModels.TTS_DIR}", ModelCatalog.TTS_SUPERTONIC.archive!!.installDir)
        assertEquals(LocalVoiceModels.SUPERTONIC_FILES.sorted(), ModelCatalog.TTS_SUPERTONIC.archive!!.files.sorted())

        val root = tmp.root
        for (m in ModelCatalog.voice) {
            val a = m.archive!!
            val dir = File(root, a.installDir)
            dir.deleteRecursively()
            dir.mkdirs()
            a.files.forEach { File(dir, it).writeBytes(byteArrayOf(1)) }
            when (m.purpose) {
                ModelPurpose.SPEECH_TO_TEXT -> if (m in ModelCatalog.secondPass) {
                    assertTrue(m.id, LocalVoiceModels.refiner(File(root, LocalVoiceModels.ROOT_DIR), "ru") != null)
                } else {
                    assertTrue(m.id, LocalVoiceModels.stt(File(root, LocalVoiceModels.ROOT_DIR), "ru") != null)
                }
                ModelPurpose.TEXT_TO_SPEECH -> assertTrue(m.id, LocalVoiceModels.tts(File(root, LocalVoiceModels.ROOT_DIR)) != null)
                ModelPurpose.LLM -> fail()
            }
        }
        val last = LocalVoiceModels.stt(File(root, LocalVoiceModels.ROOT_DIR), "ru")
        assertTrue("the last one unpacked (T-one) is the one there", last!!.kind is com.phoneuse.voice.SttModel.Kind.ToneCtc)
    }

    @Test fun aSpeechModelWithoutAHashIsListedButNotDownloadable() {
        for (m in ModelCatalog.voice.map { it.copy(sha256 = null) }) {
            assertFalse(m.downloadable)
            assertEquals(ModelStatus.Unavailable, ModelStatuses.of(m, ready = false, partBytes = 0, work = null))
        }
    }

    @Test fun anyMissingDetailMakesAModelNotDownloadable() {
        val m = ModelCatalog.GEMMA4_E2B
        assertFalse(m.copy(sha256 = null).downloadable)
        assertFalse(m.copy(sha256 = m.sha256!!.uppercase()).downloadable)
        assertFalse(m.copy(sha256 = m.sha256.drop(1)).downloadable)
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
