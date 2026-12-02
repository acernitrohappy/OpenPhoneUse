package com.phoneuse.model.manager

import com.phoneuse.mcp.callCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Downloads one catalog model into [dir] and checks it. Only what the request line needs goes out: the file's
 * address, plus a `Range` header when it resumes. No cookies, no sign-in, nothing about the user or the phone.
 *
 * - The model must be [CatalogModel.downloadable] (a known SHA-256), else nothing is requested.
 * - Free space is checked first ([freeSpace]); the file grows in `<id>.part` and a broken download resumes from
 *   where it stopped (HTTP Range), so only the rest is fetched again.
 * - Redirects are followed by hand, and only to [allowed] addresses (by default Hugging Face and its file CDN, and
 *   the sherpa-onnx release downloads on GitHub and GitHub's release-file host, see [isModelSource]).
 * - After the last byte the whole file is hashed; a different SHA-256 deletes it ([Failure.ChecksumMismatch]).
 *   Only a matching file is renamed to its final name.
 * - Cancelling the calling coroutine stops at once and keeps the part for a later resume; [discard] removes it.
 */
class ModelDownloader(
    private val http: OkHttpClient,
    private val dir: File,
    private val allowed: (HttpUrl) -> Boolean = ::isModelSource,
    private val freeSpace: (File) -> Long = { it.usableSpace },
) {
    enum class Phase { DOWNLOADING, VERIFYING }

    data class Progress(val phase: Phase, val done: Long, val total: Long) {
        val percent: Int get() = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)
    }

    /** Why a download stopped. [code] is stable (kept in WorkManager data); [retryable]: trying again may work. */
    sealed class Failure(val code: String, val retryable: Boolean, message: String) : IOException(message) {
        class NotDownloadable(id: String) : Failure(NOT_DOWNLOADABLE, false, "$id has no SHA-256 in the catalog")
        class NotEnoughSpace(val needed: Long, val free: Long) : Failure(NO_SPACE, false, "needs $needed bytes, $free free")
        class ChecksumMismatch(val expected: String, val actual: String) : Failure(CHECKSUM, false, "SHA-256 $actual, expected $expected")
        class WrongSize(val expected: Long, val got: Long) : Failure(WRONG_SIZE, false, "size $got, expected $expected")
        class BadSource(val host: String) : Failure(BAD_SOURCE, false, "not a model source: $host")
        class Http(val status: Int) : Failure(HTTP, status >= 500 || status == 408 || status == 429, "HTTP $status")
        class Interrupted(got: Long, expected: Long) : Failure(NETWORK, true, "stopped at $got of $expected bytes")
        /** An archive that is damaged, lacks a file, or has a path leaving its folder ([ModelUnpacker]). */
        class BadArchive(val reason: String) : Failure(BAD_ARCHIVE, false, "archive refused: $reason")
    }

    fun partFile(model: CatalogModel) = File(dir, "${model.id}.part")
    fun doneFile(model: CatalogModel) = File(dir, model.fileName)

    /** Bytes already downloaded towards [model] (0 when nothing is kept). */
    fun partBytes(model: CatalogModel): Long = partFile(model).takeIf { it.isFile }?.length() ?: 0L

    /** Removes the partial file of [model] (the user cancelled). */
    fun discard(model: CatalogModel) {
        partFile(model).delete()
    }

    /** Downloads and verifies [model]; returns the verified file. [onProgress] is called on the IO thread. */
    suspend fun download(model: CatalogModel, onProgress: (Progress) -> Unit = {}): File = withContext(Dispatchers.IO) {
        if (!model.downloadable) throw Failure.NotDownloadable(model.id)
        val size = model.sizeBytes!!
        val expected = model.sha256!!
        val address = model.url!!
        var url = address.toHttpUrlOrNull() ?: throw Failure.BadSource(address)
        if (!allowed(url)) throw Failure.BadSource(url.host)
        // Verified earlier but not moved on yet (e.g. connecting it failed): nothing to fetch again.
        doneFile(model).takeIf { it.isFile && it.length() == size }?.let { return@withContext it }

        dir.mkdirs()
        val part = partFile(model)
        if (part.length() > size) part.delete()
        val needed = size - part.length() + DeviceProfile.SPARE_BYTES
        val free = freeSpace(dir)
        if (free < needed) throw Failure.NotEnoughSpace(needed, free)

        var hops = 0
        var restarted = false
        while (part.length() < size) {
            when (val r = fetch(url, part, size, onProgress)) {
                is Step.Redirect -> {
                    if (++hops > MAX_REDIRECTS) throw Failure.BadSource(r.url.host)
                    if (!allowed(r.url)) throw Failure.BadSource(r.url.host)
                    url = r.url
                }
                Step.Restart -> {
                    part.delete()
                    if (restarted) throw Failure.Http(416)
                    restarted = true
                }
                Step.BodyEnded -> if (part.length() < size) throw Failure.Interrupted(part.length(), size)
            }
        }

        val actual = sha256(part, size, onProgress)
        if (actual != expected) {
            part.delete()
            throw Failure.ChecksumMismatch(expected, actual)
        }
        val target = doneFile(model)
        target.delete()
        if (!part.renameTo(target)) throw IOException("The model file could not be saved")
        target
    }

    private sealed interface Step {
        data class Redirect(val url: HttpUrl) : Step
        data object Restart : Step
        data object BodyEnded : Step
    }

    /** One request from the part's current length; appends what comes. */
    private suspend fun fetch(url: HttpUrl, part: File, size: Long, onProgress: (Progress) -> Unit): Step {
        val from = part.length()
        val request = Request.Builder().url(url).get()
            // No transparent gzip: byte offsets must be those of the file itself.
            .header("Accept-Encoding", "identity")
            .apply { if (from > 0) header("Range", "bytes=$from-") }
            .build()
        return http.callCancellable(request) { response, active ->
            when (val status = response.code) {
                301, 302, 303, 307, 308 -> {
                    val next = response.header("Location")?.let { response.request.url.resolve(it) }
                        ?: throw Failure.Http(status)
                    Step.Redirect(next)
                }
                416 -> Step.Restart
                200, 206 -> {
                    var offset = from
                    if (status == 206) {
                        val range = CONTENT_RANGE.find(response.header("Content-Range").orEmpty())
                            ?: return@callCancellable Step.Restart
                        if (range.groupValues[1].toLong() != from) return@callCancellable Step.Restart
                        range.groupValues[3].toLongOrNull()?.let { if (it != size) throw wrongSize(part, size, it) }
                    } else {
                        // The server sent the whole file (it ignored Range): start over.
                        offset = 0
                        val length = response.body.contentLength()
                        if (length >= 0 && length != size) throw wrongSize(part, size, length)
                    }
                    val source = response.body.source()
                    FileOutputStream(part, offset > 0).use { out ->
                        val buf = ByteArray(BUFFER)
                        var done = offset
                        var reported = -1L
                        while (true) {
                            if (!active()) throw IOException("Download stopped")
                            val n = source.read(buf)
                            if (n < 0) break
                            if (done + n > size) throw wrongSize(part, size, done + n)
                            out.write(buf, 0, n)
                            done += n
                            if (reported < 0 || done - reported >= REPORT_EVERY || done == size) {
                                onProgress(Progress(Phase.DOWNLOADING, done, size))
                                reported = done
                            }
                        }
                    }
                    Step.BodyEnded
                }
                else -> throw Failure.Http(status)
            }
        }
    }

    private fun wrongSize(part: File, expected: Long, got: Long): Failure {
        part.delete()
        return Failure.WrongSize(expected, got)
    }

    private suspend fun sha256(file: File, size: Long, onProgress: (Progress) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val context = kotlinx.coroutines.currentCoroutineContext()
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            var done = 0L
            var reported = -1L
            onProgress(Progress(Phase.VERIFYING, 0, size))
            while (true) {
                context.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                done += n
                if (done - reported >= REPORT_EVERY) {
                    onProgress(Progress(Phase.VERIFYING, done, size))
                    reported = done
                }
            }
            onProgress(Progress(Phase.VERIFYING, done, size))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val NOT_DOWNLOADABLE = "not_downloadable"
        const val NO_SPACE = "no_space"
        const val CHECKSUM = "checksum"
        const val WRONG_SIZE = "wrong_size"
        const val BAD_SOURCE = "bad_source"
        const val HTTP = "http"
        const val NETWORK = "network"
        const val BAD_ARCHIVE = "bad_archive"

        private const val BUFFER = 256 * 1024
        private const val REPORT_EVERY = 4L shl 20
        private const val MAX_REDIRECTS = 5
        private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")

        /** The only GitHub releases models come from (sherpa-onnx voice models, GOLOS K12). */
        const val GITHUB_RELEASES = "/k2-fsa/sherpa-onnx/releases/download/"

        /**
         * HTTPS only, and only: Hugging Face and its file CDN (resolve links redirect to a signed address under
         * hf.co); the sherpa-onnx release downloads on github.com and the hosts GitHub sends them to
         * (release-assets.githubusercontent.com, formerly objects.githubusercontent.com, both signed addresses).
         */
        fun isModelSource(url: HttpUrl): Boolean {
            if (!url.isHttps) return false
            val host = url.host.lowercase()
            return host == "huggingface.co" || host.endsWith(".huggingface.co") || host == "hf.co" || host.endsWith(".hf.co") ||
                (host == "github.com" && url.encodedPath.startsWith(GITHUB_RELEASES)) ||
                host in GITHUB_FILE_HOSTS
        }

        private val GITHUB_FILE_HOSTS = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

        /**
         * The app's client for model files: same pool as [base], but no redirects of its own (they are checked
         * here), no cookies, no time limit on the whole call (gigabytes), a minute of silence at most.
         */
        fun client(base: OkHttpClient): OkHttpClient = base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .cache(null)
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .apply {
                interceptors().clear()
                networkInterceptors().clear()
            }
            .build()
    }
}
