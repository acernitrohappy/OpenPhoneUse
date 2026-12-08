package com.phoneuse.speed

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * GOLOS K62: the last [MAX] task profiles, on the phone only (one line each in [file], newest first). Nothing is
 * sent: the report leaves the phone only through the share sheet, on the owner's press. [file] is set once at the
 * app's start ([attach]); before that (and in tests without it) the profiles are kept in memory only.
 */
object SpeedLog {
    const val MAX = 50
    const val FILE = "speed_profiles.txt"

    /** A voice reply that starts this long after the task ended is not counted as the task's. */
    const val TTS_WINDOW_MS = 60_000L

    @Volatile private var file: File? = null
    private val _profiles = MutableStateFlow<List<TaskProfile>>(emptyList())

    /** Newest first. */
    val profiles: StateFlow<List<TaskProfile>> = _profiles.asStateFlow()

    /** Reads [f] (filesDir/[FILE]) and keeps writing there. */
    @Synchronized fun attach(f: File) {
        file = f
        _profiles.value = read(f)
    }

    /** Adds [p] in front, keeps [MAX]. */
    @Synchronized fun add(p: TaskProfile) {
        _profiles.value = (listOf(p) + _profiles.value).take(MAX)
        save()
    }

    /**
     * The voice reply of the newest task began [ms] after it was asked for: added as its [Stage.TTS] when it was asked
     * for after that task ended, at most [TTS_WINDOW_MS] after, and the task has no voice reply yet. Returns whether
     * it was added.
     */
    @Synchronized fun attachTts(ms: Long, now: Long = System.currentTimeMillis()): Boolean {
        val list = _profiles.value
        val newest = list.firstOrNull() ?: return false
        // Only a reading asked for after the task ended (a question read aloud during a run is not its reply).
        if (Stage.TTS in newest.stages || ms < 0 || now - ms < newest.at || now - newest.at > TTS_WINDOW_MS) return false
        _profiles.value = listOf(newest.copy(stages = newest.stages + (Stage.TTS to ms))) + list.drop(1)
        save()
        return true
    }

    /** Forgets every profile (the screen's «Очистить»). */
    @Synchronized fun clear() {
        _profiles.value = emptyList()
        save()
    }

    /** For tests: back to an empty log in memory, without a file. */
    @Synchronized fun reset() {
        file = null
        _profiles.value = emptyList()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(_profiles.value.joinToString("\n") { it.encode() })
            if (!tmp.renameTo(f)) {
                f.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    /** The profiles in [f], newest first; a line that cannot be read is skipped. */
    fun read(f: File): List<TaskProfile> = runCatching {
        if (!f.isFile) emptyList() else f.readLines().mapNotNull { TaskProfile.decode(it) }.take(MAX)
    }.getOrDefault(emptyList())
}

/**
 * GOLOS K62: moments measured outside the run, handed to the next profile: speech recognition (from the end of
 * speech to the text, [heard]) and the voice reply (from the request to the start of speech, [speakAsked] and
 * [speaking]). The voice code calls these; nothing of what was said is kept.
 */
object SpeedMarks {
    /** A recognition is the task's only when the task starts this soon after it. */
    const val ASR_WINDOW_MS = 20_000L

    @Volatile private var asrMs: Long? = null
    @Volatile private var asrAt = 0L
    @Volatile private var speakAt: Long? = null

    /** Recognition ended at [now]: [endOfSpeech] was when the speaker stopped (null = unknown, nothing kept). */
    fun heard(endOfSpeech: Long?, now: Long = System.currentTimeMillis()) {
        if (endOfSpeech == null || endOfSpeech > now) return
        asrMs = now - endOfSpeech
        asrAt = now
    }

    /** The recognition of the task starting at [now], once; null when there was none just before. */
    fun takeAsr(now: Long = System.currentTimeMillis()): Long? {
        val ms = asrMs ?: return null
        asrMs = null
        return if (now - asrAt in 0..ASR_WINDOW_MS) ms else null
    }

    /** A reply is to be read aloud from [now]. */
    fun speakAsked(now: Long = System.currentTimeMillis()) {
        speakAt = now
    }

    /** The voice began at [now]: its delay goes to the newest task's profile ([SpeedLog.attachTts]). */
    fun speaking(now: Long = System.currentTimeMillis()) {
        val asked = speakAt ?: return
        speakAt = null
        SpeedLog.attachTts(now - asked, now)
    }
}
