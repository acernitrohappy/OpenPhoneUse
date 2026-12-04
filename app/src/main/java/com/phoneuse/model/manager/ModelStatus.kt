package com.phoneuse.model.manager

/** What the model manager screen shows for one catalog model. Percentages are 0..100. */
sealed interface ModelStatus {
    /** The catalog lacks the file's details (no SHA-256): it cannot be downloaded. */
    data object Unavailable : ModelStatus
    /** Not on the phone; [partPercent] > 0 when a stopped download is kept and will resume. */
    data class NotDownloaded(val partPercent: Int = 0) : ModelStatus
    /** Queued: waiting for Wi-Fi ([wifiOnly]) or any network, or for the next try after a break. */
    data class Waiting(val wifiOnly: Boolean, val percent: Int) : ModelStatus
    data class Downloading(val percent: Int) : ModelStatus
    /** Checking the SHA-256 (and then connecting the model). */
    data class Verifying(val percent: Int) : ModelStatus
    data object Ready : ModelStatus
    /** [code] is a [ModelDownloader] failure code. */
    data class Failed(val code: String, val partPercent: Int = 0) : ModelStatus
}

/** The download work as the status needs it (built from a WorkManager WorkInfo on the phone). */
data class WorkSnapshot(
    val state: State,
    val wifiOnly: Boolean = true,
    /** [PHASE_DOWNLOAD], [PHASE_VERIFY] or [PHASE_CONNECT] while running. */
    val phase: String? = null,
    val done: Long = 0,
    val total: Long = 0,
    val error: String? = null,
    /** The job's id, to forget a finished one the user dismissed. */
    val id: String? = null,
) {
    enum class State { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    companion object {
        const val PHASE_DOWNLOAD = "download"
        const val PHASE_VERIFY = "verify"
        const val PHASE_CONNECT = "connect"
    }
}

object ModelStatuses {
    /** The status of [model]: [ready] = its verified file is in place, [partBytes] = a kept partial download. */
    fun of(model: CatalogModel, ready: Boolean, partBytes: Long, work: WorkSnapshot?): ModelStatus {
        if (!model.downloadable) return ModelStatus.Unavailable
        val size = model.sizeBytes ?: 0L
        val part = percent(partBytes, size)
        if (work != null && work.state == WorkSnapshot.State.RUNNING) {
            return when (work.phase) {
                WorkSnapshot.PHASE_VERIFY -> ModelStatus.Verifying(percent(work.done, work.total))
                WorkSnapshot.PHASE_CONNECT -> ModelStatus.Verifying(100)
                else -> ModelStatus.Downloading(if (work.total > 0) percent(work.done, work.total) else part)
            }
        }
        if (work != null && work.state == WorkSnapshot.State.QUEUED) return ModelStatus.Waiting(work.wifiOnly, part)
        return when {
            ready -> ModelStatus.Ready
            work != null && work.state == WorkSnapshot.State.FAILED -> ModelStatus.Failed(work.error ?: "unknown", part)
            else -> ModelStatus.NotDownloaded(part)
        }
    }

    private fun percent(done: Long, total: Long): Int = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)
}

/**
 * Turns a running percentage into the steps worth saying aloud: one each time it reaches the next multiple of
 * [step] (0, 10, 20 … 100). Repeats and smaller changes give null, so TalkBack is not flooded.
 */
class ProgressSteps(private val step: Int = 10) {
    private var last = -1

    fun next(percent: Int): Int? {
        val reached = percent.coerceIn(0, 100) / step * step
        if (reached == last) return null
        last = reached
        return reached
    }

    fun reset() {
        last = -1
    }
}

/**
 * GOLOS K39: a download that stopped growing. Fed the part file's size now and then while the status is
 * [ModelStatus.Downloading]; [stalled] once the size has not changed for more than [limitMs] (a minute by default).
 * The size is read from the part file itself, not from the job's progress, which moves only every percent (26 MB of
 * a 2.6 GB model). Any growth starts the minute again.
 */
class StallWatch(private val limitMs: Long = STALL_MS) {
    private var bytes = -1L
    private var since = 0L

    /** [size] bytes seen at [nowMs]; true when they have not grown for longer than the limit. */
    fun stalled(size: Long, nowMs: Long): Boolean {
        if (size != bytes) {
            bytes = size
            since = nowMs
            return false
        }
        return nowMs - since > limitMs
    }

    /** Forgets what was seen (the download moved on to another phase, or was continued). */
    fun reset() {
        bytes = -1L
        since = 0L
    }

    companion object {
        const val STALL_MS = 60_000L

        /** How often the model manager looks at the part file while a download runs. */
        const val POLL_MS = 5_000L
    }
}
