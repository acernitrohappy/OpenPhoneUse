package com.phoneuse.crash

import com.phoneuse.i18n.tr

/** What the accessibility service is doing now, for the status line of the check screen (this process only). */
data class ServiceStatus(val connected: Boolean, val connections: Int, val lastEventAt: Long)

/** The words of the "Crash journal" part of Settings → "Check model and voice" (GOLOS K28). */
object CrashText {
    val title: String get() = tr("Crash journal", "오류 기록")
    val intro: String get() = tr(
        "Kept only on this phone: the time, place and kind of each error, the app version and the phone model. " +
            "No screen text and no messages. It leaves the phone only if you share it.",
        "이 휴대폰에만 저장돼요: 오류마다 시각, 위치, 종류, 앱 버전과 휴대폰 모델. 화면 글자나 메시지는 없어요. 공유할 때만 휴대폰 밖으로 나가요.",
    )
    val empty: String get() = tr("No records: nothing has failed since the journal was cleared", "기록 없음: 기록을 지운 뒤로 오류가 없었어요")
    val copy: String get() = tr("Copy the journal", "기록 복사")
    val share: String get() = tr("Share the journal", "기록 공유")
    val clear: String get() = tr("Clear the journal", "기록 지우기")
    val copied: String get() = tr("The journal is copied", "기록을 복사했어요")
    val cleared: String get() = tr("The journal is cleared", "기록을 지웠어요")
    val shareTitle: String get() = tr("Lucirion Voice crash journal", "Lucirion Voice 오류 기록")
    val crash: String get() = tr("the app closed", "앱이 닫힘")
    val caught: String get() = tr("caught, the app went on", "잡힘, 앱은 계속 동작")
    val exited: String get() = tr("reported by the system at the next start", "다음 시작 때 시스템이 알려 줌")

    /** K53: the «Last» line's room: the reason, the task, the library, the signal and the abort message (up to 240). */
    const val MAX_LAST = 460

    fun count(n: Int): String = tr("Records: $n", "기록: ${n}개")

    fun last(e: CrashEntry): String =
        if (e.kind == CrashJournal.KIND_EXIT) {
            // K47: the error line is already words, not a class name. K51: a native crash shows its library too.
            tr("Last: ", "마지막: ") + CrashJournal.time(e.at) + " — " + ExitReasons.journalLine(e.where, e.error, e.stack).take(MAX_LAST) +
                " (" + exited + ")"
        } else {
            tr("Last: ", "마지막: ") + CrashJournal.time(e.at) + " — " + short(e.error) + " (" + e.where + ", " +
                (if (e.kind == CrashJournal.KIND_CRASH) crash else caught) + ")"
        }

    /** "java.lang.SecurityException: Permission Denial…" → "SecurityException: Permission Denial…", at most 120 chars. */
    fun short(error: String): String {
        val name = error.substringBefore(": ")
        val rest = error.substringAfter(": ", "")
        val simple = name.substringAfterLast('.')
        return (if (rest.isEmpty()) simple else "$simple: $rest").take(120)
    }

    fun service(s: ServiceStatus): String =
        tr("Accessibility service: ", "접근성 서비스: ") +
            (if (s.connected) tr("connected", "연결됨") else tr("not connected", "연결 안 됨")) + " · " +
            connections(s.connections) + " · " +
            if (s.lastEventAt > 0) lastEvent(CrashJournal.time(s.lastEventAt)) else tr("no events yet", "아직 이벤트 없음")

    private fun connections(n: Int): String = tr("connections since the app started: $n", "앱 시작 후 연결: ${n}회")

    private fun lastEvent(time: String): String = tr("last event: $time", "마지막 이벤트: $time")

    /** What is copied or shared: the status line, then every record, newest first. */
    fun report(entries: List<CrashEntry>, status: ServiceStatus): String = buildString {
        appendLine(shareTitle)
        appendLine(service(status))
        appendLine(count(entries.size))
        for (e in entries.asReversed()) {
            appendLine()
            appendLine(CrashJournal.format(e))
        }
    }.trimEnd()

    /** The labels above, for the accessibility test. */
    fun labels(): List<String> = listOf(title, intro, empty, copy, share, clear, copied, cleared, shareTitle, crash, caught, exited)
}
