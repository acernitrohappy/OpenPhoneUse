package com.phoneuse.model.manager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** K11-2 and K11-3: the downloader against a stand-in server (resume, wrong SHA-256, cancel, no space, no hash). */
class ModelDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val ranges: MutableList<String?> = Collections.synchronizedList(mutableListOf())

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun bytes(n: Int) = Random(n).nextBytes(n)

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun model(data: ByteArray, sha256: String? = sha(data), path: String = "/m.litertlm") = CatalogModel(
        id = "test-model",
        purpose = ModelPurpose.LLM,
        title = "Test",
        languages = listOf("ru"),
        fileName = "test.litertlm",
        sizeBytes = data.size.toLong(),
        url = server.url(path).toString(),
        sha256 = sha256,
        license = null,
        minRamGb = 0,
        source = "test",
    )

    /** The stand-in server is plain HTTP on localhost; only it counts as a source here. */
    private fun downloader(free: Long = Long.MAX_VALUE) = ModelDownloader(
        ModelDownloader.client(OkHttpClient()),
        tmp.root,
        allowed = { it.host == server.hostName && it.port == server.port },
        freeSpace = { free },
    )

    private fun full(data: ByteArray) = MockResponse().setBody(Buffer().write(data))

    private fun partial(data: ByteArray, from: Int) = MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
        .setBody(Buffer().write(data, from, data.size - from))

    /** Whole file, but the connection drops halfway the first time; a Range request gets the rest. */
    private fun breaksOnce(data: ByteArray) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range")
            ranges += range
            if (range == null) return full(data).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            return partial(data, range.removePrefix("bytes=").removeSuffix("-").toInt())
        }
    }

    @Test fun aBrokenDownloadResumesWhereItStopped() = runBlocking {
        val data = bytes(600_000)
        val m = model(data)
        server.dispatcher = breaksOnce(data)
        val d = downloader()

        try {
            d.download(m)
            fail("the first try should break")
        } catch (e: IOException) {
            // expected: the connection dropped
        }
        val kept = d.partBytes(m)
        assertTrue("part kept: $kept", kept in 1 until data.size)
        assertFalse(d.doneFile(m).exists())

        val file = d.download(m)
        assertArrayEquals(data, file.readBytes())
        assertEquals(listOf(null, "bytes=$kept-"), ranges.toList())
        assertFalse("the part became the file", d.partFile(m).exists())
    }

    @Test fun aServerThatIgnoresRangeSendsTheWholeFileAgain() = runBlocking {
        val data = bytes(300_000)
        val m = model(data)
        val d = downloader()
        tmp.root.mkdirs()
        d.partFile(m).writeBytes(data.copyOf(1000))
        server.enqueue(full(data))
        assertArrayEquals(data, d.download(m).readBytes())
        assertEquals("bytes=1000-", server.takeRequest().getHeader("Range"))
    }

    /** GOLOS K39: "Continue" after a stall: the kept part is asked for with Range and the result is the right file. */
    @Test fun continueAfterAStallAsksOnlyForTheRest() = runBlocking {
        val data = bytes(400_000)
        val m = model(data)
        val d = downloader()
        tmp.root.mkdirs()
        d.partFile(m).writeBytes(data.copyOf(123_456))
        server.enqueue(partial(data, 123_456))
        assertArrayEquals(data, d.download(m).readBytes())
        val r = server.takeRequest()
        assertEquals("bytes=123456-", r.getHeader("Range"))
        assertFalse(d.partFile(m).exists())
    }

    /** GOLOS K39: a resumed download is checked whole: a damaged kept part is caught by the SHA-256 and removed. */
    @Test fun aResumedDownloadIsStillCheckedWhole() = runBlocking {
        val data = bytes(200_000)
        val m = model(data)
        val d = downloader()
        tmp.root.mkdirs()
        val damaged = data.copyOf(50_000).also { it[10] = (it[10] + 1).toByte() }
        d.partFile(m).writeBytes(damaged)
        server.enqueue(partial(data, 50_000))
        try {
            d.download(m)
            fail("a damaged part must not pass")
        } catch (e: ModelDownloader.Failure.ChecksumMismatch) {
            assertEquals(ModelDownloader.CHECKSUM, e.code)
        }
        assertFalse(d.partFile(m).exists())
        assertFalse(d.doneFile(m).exists())
    }

    @Test fun aWrongSha256DeletesTheFile() = runBlocking {
        val data = bytes(200_000)
        val m = model(data, sha256 = sha(bytes(1234)))
        server.enqueue(full(data))
        val d = downloader()
        try {
            d.download(m)
            fail("a different SHA-256 must fail")
        } catch (e: ModelDownloader.Failure.ChecksumMismatch) {
            assertEquals(m.sha256, e.expected)
            assertEquals(sha(data), e.actual)
            assertFalse(e.retryable)
        }
        assertFalse("the bad file is deleted", d.partFile(m).exists())
        assertFalse("nothing is kept under the model's name", d.doneFile(m).exists())
    }

    @Test fun cancellingStopsTheDownloadAndDiscardRemovesThePart() = runBlocking {
        val data = bytes(2_000_000)
        val m = model(data)
        server.enqueue(full(data).throttleBody(32 * 1024, 50, TimeUnit.MILLISECONDS))
        val d = downloader()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            d.download(m) { if (it.done > 0) started.complete(Unit) }
        }
        withTimeout(10_000) { started.await() }
        withTimeout(10_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertFalse(d.doneFile(m).exists())
        assertTrue("stopped before the end", d.partBytes(m) < data.size)
        d.discard(m)
        assertFalse(d.partFile(m).exists())
        assertEquals(0L, d.partBytes(m))
    }

    @Test fun notEnoughSpaceRequestsNothing() = runBlocking {
        val data = bytes(100_000)
        val m = model(data)
        try {
            downloader(free = 50_000).download(m)
            fail("no space must fail")
        } catch (e: ModelDownloader.Failure.NotEnoughSpace) {
            assertEquals(50_000L, e.free)
            assertEquals(data.size + DeviceProfile.SPARE_BYTES, e.needed)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun theSpaceCheckCountsOnlyWhatIsStillMissing() = runBlocking {
        val data = bytes(100_000)
        val m = model(data)
        val d = downloader(free = DeviceProfile.SPARE_BYTES + 40_000)
        tmp.root.mkdirs()
        d.partFile(m).writeBytes(data.copyOf(60_000))
        server.enqueue(partial(data, 60_000))
        assertArrayEquals(data, d.download(m).readBytes())
    }

    @Test fun aModelWithoutSha256CannotBeDownloaded() = runBlocking {
        val data = bytes(10_000)
        for (m in listOf(model(data, sha256 = null), model(data, sha256 = "not-a-hash"), ModelCatalog.STT_VOSK_RU.copy(sha256 = null), ModelCatalog.TTS_SUPERTONIC.copy(sha256 = null))) {
            assertFalse(m.id, m.downloadable)
            try {
                downloader().download(m)
                fail("${m.id} has no SHA-256")
            } catch (e: ModelDownloader.Failure.NotDownloadable) {
                assertEquals(ModelDownloader.NOT_DOWNLOADABLE, e.code)
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun redirectsAreFollowedOnlyToAllowedSources() = runBlocking {
        val data = bytes(50_000)
        val m = model(data, path = "/resolve/m")
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/cdn/m?sig=1"))
        server.enqueue(full(data))
        assertArrayEquals(data, downloader().download(m).readBytes())
        assertEquals("/resolve/m", server.takeRequest().path)
        assertEquals("/cdn/m?sig=1", server.takeRequest().path)

        val other = model(data).copy(id = "other", fileName = "other.litertlm")
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example/m"))
        try {
            downloader().download(other)
            fail("a redirect elsewhere must stop")
        } catch (e: ModelDownloader.Failure.BadSource) {
            assertEquals("elsewhere.example", e.host)
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun aFileOfTheWrongSizeIsRefused() = runBlocking {
        val data = bytes(80_000)
        val m = model(data)
        server.enqueue(full(bytes(90_000)))
        val d = downloader()
        try {
            d.download(m)
            fail("the wrong size must fail")
        } catch (e: ModelDownloader.Failure.WrongSize) {
            assertEquals(80_000L, e.expected)
        }
        assertFalse(d.partFile(m).exists())
    }

    @Test fun theRequestCarriesNothingButTheAddress() = runBlocking {
        val data = bytes(20_000)
        server.enqueue(full(data))
        downloader().download(model(data))
        val r = server.takeRequest()
        assertEquals("GET", r.method)
        assertNull(r.getHeader("Cookie"))
        assertNull(r.getHeader("Authorization"))
        assertNull(r.getHeader("Range"))
        assertEquals("identity", r.getHeader("Accept-Encoding"))
        assertEquals(0L, r.bodySize)
    }

    @Test fun onlyHuggingFaceOverHttpsIsAModelSource() {
        assertTrue(ModelDownloader.isModelSource("https://huggingface.co/litert-community/x/resolve/abc/f".toHttpUrl()))
        assertTrue(ModelDownloader.isModelSource("https://cas-bridge.xethub.hf.co/xet-bridge-us/f?sig=1".toHttpUrl()))
        assertTrue(ModelDownloader.isModelSource("https://cdn-lfs.huggingface.co/f".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("http://huggingface.co/f".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://huggingface.co.example.com/f".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://example.com/huggingface.co".toHttpUrl()))
    }

    /** K12: the sherpa-onnx release downloads and the hosts GitHub sends them to; nothing else on GitHub. */
    @Test fun onlyTheSherpaOnnxReleasesOnGitHubAreAModelSource() {
        val asset = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/m.tar.bz2"
        assertTrue(ModelDownloader.isModelSource(asset.toHttpUrl()))
        // The redirect GitHub answers with today (checked 2026-12-02), and the host it used before.
        assertTrue(ModelDownloader.isModelSource("https://release-assets.githubusercontent.com/github-production-release-asset/531380835/x?sig=1".toHttpUrl()))
        assertTrue(ModelDownloader.isModelSource("https://objects.githubusercontent.com/github-production-release-asset-2e65be/x?sig=1".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource(asset.replace("https://", "http://").toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://github.com/someone/else/releases/download/v1/m.tar.bz2".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://github.com/k2-fsa/sherpa-onnx/archive/refs/heads/master.zip".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/x".toHttpUrl()))
        assertFalse(ModelDownloader.isModelSource("https://github.com.example.com/k2-fsa/sherpa-onnx/releases/download/x".toHttpUrl()))
    }

    @Test fun catalogModelsPassTheSourceCheck() {
        for (m in ModelCatalog.all.filter { it.downloadable }) assertTrue(m.id, ModelDownloader.isModelSource(m.url!!.toHttpUrl()))
    }
}
