package com.phoneuse.model.manager

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.phoneuse.app.AppGraph
import com.phoneuse.model.local.LocalModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * The app side of the model manager: one WorkManager job per model download (unique by model), the files in
 * filesDir/model_downloads, connecting a verified LLM as the app's local model, and unpacking a verified voice model
 * archive into the folder the voice engines read ([ModelUnpacker], filesDir/[ArchiveContents.installDir]).
 *
 * Why WorkManager and not a foreground service: it needs no new permission (a dataSync foreground service would
 * need FOREGROUND_SERVICE and FOREGROUND_SERVICE_DATA_SYNC in the manifest), it waits for Wi-Fi by itself, keeps
 * the job across reboots and process death, and retries with backoff. The system stops a background job after
 * about ten minutes; the download then resumes from its part file on the next run, so a large model may arrive in
 * a few runs.
 */
object ModelManager {
    const val KEY_ID = "model_id"
    const val KEY_PHASE = "phase"
    const val KEY_DONE = "done"
    const val KEY_TOTAL = "total"
    const val KEY_ERROR = "error"
    private const val TAG = "model-download"
    private const val RECORD = "installed.properties"
    private const val LLM_KEY = "llm"

    fun dir(context: Context): File = File(context.applicationContext.filesDir, "model_downloads")

    @Volatile private var cached: ModelDownloader? = null

    fun downloader(context: Context): ModelDownloader = cached ?: synchronized(this) {
        cached ?: ModelDownloader(ModelDownloader.client(AppGraph.http), dir(context)).also { cached = it }
    }

    fun workName(model: CatalogModel) = "model-download-${model.id}"

    /**
     * Queues the download of [model] (after the user agreed to it). [wifiOnly]: waits for an unmetered network.
     * A model without SHA-256 is refused here as well as in the downloader.
     */
    fun start(context: Context, model: CatalogModel, wifiOnly: Boolean) {
        require(model.downloadable) { "${model.id} cannot be downloaded: no SHA-256 in the catalog" }
        cancelMark(context, model).delete()
        saveRecord(context) { setProperty("wifiOnly.${model.id}", wifiOnly.toString()) }
        WorkManager.getInstance(context).enqueueUniqueWork(workName(model), ExistingWorkPolicy.KEEP, request(model, wifiOnly))
    }

    private fun request(model: CatalogModel, wifiOnly: Boolean) = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
        .setInputData(workDataOf(KEY_ID to model.id))
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresStorageNotLow(true)
                .build(),
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .addTag(TAG)
        .build()

    /**
     * GOLOS K39: "Continue" on a download that stopped growing ([StallWatch]): the job is replaced by a new one with
     * the same network choice. The part file is kept (no cancel mark), so the new run asks for the rest with a Range
     * request; a server that ignores Range sends the whole file and the download starts over. The SHA-256 check at
     * the end is the same as for any download.
     */
    fun resume(context: Context, model: CatalogModel) {
        require(model.downloadable) { "${model.id} cannot be downloaded: no SHA-256 in the catalog" }
        val wifiOnly = record(context).getProperty("wifiOnly.${model.id}") != "false"
        cancelMark(context, model).delete()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(model), ExistingWorkPolicy.REPLACE, request(model, wifiOnly))
    }

    /**
     * GOLOS K39: the phone model's download while it is queued, running or being checked (the first such language
     * model of the catalog), else null. For the "not ready" messages of a task and of the home screen.
     */
    suspend fun llmDownload(context: Context): ModelStatus? = withContext(Dispatchers.IO) {
        ModelCatalog.all.filter { it.purpose == ModelPurpose.LLM && it.downloadable }.firstNotNullOfOrNull { m ->
            val work = runCatching { work(context, m).first() }.getOrNull()
            status(context, m, work).takeIf { it is ModelStatus.Downloading || it is ModelStatus.Waiting || it is ModelStatus.Verifying }
        }
    }

    /** Stops the download of [model] and removes what was downloaded so far. */
    fun cancel(context: Context, model: CatalogModel) {
        val mark = cancelMark(context, model)
        mark.parentFile?.mkdirs()
        runCatching { mark.createNewFile() }
        WorkManager.getInstance(context).cancelUniqueWork(workName(model))
        // Not running (waiting for Wi-Fi): nothing else will remove it. Running: the worker removes it too.
        downloader(context).discard(model)
    }

    /** Removes [model] from the phone: the connected LLM or unpacked voice model, a verified file, a kept part; forgets a failed try. */
    suspend fun delete(context: Context, model: CatalogModel, work: WorkSnapshot?): Unit = withContext(Dispatchers.IO) {
        if (model.purpose == ModelPurpose.LLM && isReady(context, model)) {
            LocalModel.unload()
            LocalModel.files(context).remove()
            saveRecord(context) { remove(LLM_KEY) }
        }
        // Two recognizers of one language share a folder: only the one whose files are there removes it.
        model.archive?.let { a -> if (isReady(context, model)) installDir(context, a).deleteRecursively() }
        val d = downloader(context)
        d.discard(model)
        d.doneFile(model).delete()
        val id = work?.id
        if (id != null) saveRecord(context) { setProperty("dismissed.${model.id}", id) }
    }

    /**
     * Whether [model] is in place: an LLM connected as the local model; a voice model unpacked, every file it needs
     * there and not empty (as voice/LocalVoiceModels checks).
     */
    fun isReady(context: Context, model: CatalogModel): Boolean {
        model.archive?.let { a -> return ModelUnpacker.unpacked(installDir(context, a), a) }
        return when (model.purpose) {
            ModelPurpose.LLM -> record(context).getProperty(LLM_KEY) == model.id &&
                LocalModel.files(context).installed()?.bytes == model.sizeBytes
            else -> downloader(context).doneFile(model).let { it.isFile && it.length() == model.sizeBytes }
        }
    }

    /** Where an archive model's files go: filesDir/[ArchiveContents.installDir]. */
    fun installDir(context: Context, archive: ArchiveContents): File = File(context.applicationContext.filesDir, archive.installDir)

    /** The catalog LLM connected as the local model, or null (none, or a file the user brought). */
    fun installedLlm(context: Context): CatalogModel? =
        ModelCatalog.all.firstOrNull { it.purpose == ModelPurpose.LLM && isReady(context, it) }

    fun status(context: Context, model: CatalogModel, work: WorkSnapshot?): ModelStatus {
        val rec = record(context)
        val shown = work
            ?.takeIf { it.id == null || it.id != rec.getProperty("dismissed.${model.id}") }
            ?.copy(wifiOnly = rec.getProperty("wifiOnly.${model.id}") != "false")
        return ModelStatuses.of(model, isReady(context, model), downloader(context).partBytes(model), shown)
    }

    /** The download job of [model] as it changes (null: none was ever queued). */
    fun work(context: Context, model: CatalogModel): Flow<WorkSnapshot?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName(model)).map { infos ->
            infos.firstOrNull()?.let(::snapshot)
        }

    /**
     * Makes the verified LLM [file] the app's local model, like LocalModelScreen's copy but moved, not copied (no
     * second 2.6 GB on the disk). The model in use is unloaded and replaced.
     */
    suspend fun connect(context: Context, model: CatalogModel, file: File) {
        if (model.purpose != ModelPurpose.LLM) return
        LocalModel.unload()
        // Settings then shows the model's own file name, not "model.litertlm".
        LocalModel.files(context).adopt(file, model.fileName)
        saveRecord(context) { setProperty(LLM_KEY, model.id) }
    }

    /**
     * Puts the verified download of [model] to use: an LLM is connected ([connect]); a voice model archive is checked
     * again, unpacked into its folder and deleted ([ModelUnpacker]). The voice engines pick it up at their next use.
     */
    suspend fun install(context: Context, model: CatalogModel, file: File) {
        val archive = model.archive
        if (archive == null) {
            connect(context, model, file)
            return
        }
        val sha = model.sha256 ?: throw ModelDownloader.Failure.NotDownloadable(model.id)
        val target = installDir(context, archive)
        runInterruptible(Dispatchers.IO) { ModelUnpacker.unpack(file, sha, archive, target) }
    }

    internal fun cancelRequested(context: Context, model: CatalogModel): Boolean = cancelMark(context, model).isFile

    internal fun clearCancel(context: Context, model: CatalogModel) {
        cancelMark(context, model).delete()
    }

    private fun cancelMark(context: Context, model: CatalogModel) = File(dir(context), "${model.id}.cancelled")

    private fun snapshot(info: WorkInfo): WorkSnapshot {
        val state = when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> WorkSnapshot.State.QUEUED
            WorkInfo.State.RUNNING -> WorkSnapshot.State.RUNNING
            WorkInfo.State.SUCCEEDED -> WorkSnapshot.State.SUCCEEDED
            WorkInfo.State.FAILED -> WorkSnapshot.State.FAILED
            WorkInfo.State.CANCELLED -> WorkSnapshot.State.CANCELLED
        }
        return WorkSnapshot(
            state = state,
            phase = info.progress.getString(KEY_PHASE),
            done = info.progress.getLong(KEY_DONE, 0),
            total = info.progress.getLong(KEY_TOTAL, 0),
            error = info.outputData.getString(KEY_ERROR),
            id = info.id.toString(),
        )
    }

    private fun record(context: Context): Properties = Properties().apply {
        val f = File(dir(context), RECORD)
        if (f.isFile) runCatching { f.inputStream().use { load(it) } }
    }

    @Synchronized
    private fun saveRecord(context: Context, change: Properties.() -> Unit) {
        val d = dir(context).apply { mkdirs() }
        val p = record(context).apply(change)
        File(d, RECORD).outputStream().use { p.store(it, null) }
    }
}

/** Downloads, verifies and connects one catalog model (input [ModelManager.KEY_ID]); see [ModelManager]. */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val model = ModelCatalog.byId(inputData.getString(ModelManager.KEY_ID))
        if (model == null || !model.downloadable) return Result.failure(error(ModelDownloader.NOT_DOWNLOADABLE))
        val downloader = ModelManager.downloader(app)
        var last = ""
        return try {
            val file = downloader.download(model) { p ->
                val phase = if (p.phase == ModelDownloader.Phase.DOWNLOADING) WorkSnapshot.PHASE_DOWNLOAD else WorkSnapshot.PHASE_VERIFY
                val key = "$phase:${p.percent}"
                if (key != last) {
                    last = key
                    setProgressAsync(progress(phase, p.done, p.total))
                }
            }
            val size = model.sizeBytes ?: 0L
            setProgress(progress(WorkSnapshot.PHASE_CONNECT, size, size))
            ModelManager.install(app, model, file)
            Result.success()
        } catch (e: CancellationException) {
            // Cancelled by the user: drop the part. Stopped by the system (time limit, Wi-Fi lost): keep it to resume.
            if (ModelManager.cancelRequested(app, model)) {
                downloader.discard(model)
                ModelManager.clearCancel(app, model)
            }
            throw e
        } catch (e: ModelDownloader.Failure) {
            if (e.retryable && runAttemptCount < MAX_TRIES) Result.retry() else Result.failure(error(e.code))
        } catch (e: IOException) {
            if (runAttemptCount < MAX_TRIES) Result.retry() else Result.failure(error(ModelDownloader.NETWORK))
        }
    }

    private fun progress(phase: String, done: Long, total: Long): Data =
        workDataOf(ModelManager.KEY_PHASE to phase, ModelManager.KEY_DONE to done, ModelManager.KEY_TOTAL to total)

    private fun error(code: String): Data = workDataOf(ModelManager.KEY_ERROR to code)

    private companion object {
        const val MAX_TRIES = 8
    }
}
