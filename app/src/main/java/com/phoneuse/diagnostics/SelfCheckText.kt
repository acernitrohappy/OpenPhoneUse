package com.phoneuse.diagnostics

import com.phoneuse.i18n.tr

/** The words of Settings › Check and log › Self-check (GOLOS K49). */
object SelfCheckText {
    val title: String get() = tr("Self-check", "자체 점검")
    val entrySub: String get() = tr("Lucirion Voice tries itself on this phone and writes a report", "Lucirion Voice가 이 휴대폰에서 스스로 점검하고 보고서를 써요")
    val intro: String
        get() = tr(
            "Lucirion Voice goes through the scenarios below on this phone by itself: it opens Settings and Telegram, reads their screens and stops before sending anything. While it runs, your touches are blocked; the Stop button ends it. The report holds no message text, chat names, contacts or numbers and stays on the phone until you share it.",
            "Lucirion Voice가 이 휴대폰에서 아래 시나리오를 스스로 해 봐요: 설정과 텔레그램을 열고 화면을 읽고, 무언가 보내기 전에 멈춰요. 실행 중에는 화면 터치가 막히고, 중지 버튼으로 끝낼 수 있어요. 보고서에는 메시지 내용, 채팅 이름, 연락처, 번호가 없고, 공유하기 전까지 휴대폰에만 있어요.",
        )
    val start: String get() = tr("Run", "실행")
    val again: String get() = tr("Run again", "다시 실행")
    val stop: String get() = tr("Stop", "중지")
    val copy: String get() = tr("Copy the report", "보고서 복사")
    val copied: String get() = tr("Report copied", "보고서를 복사했어요")
    val share: String get() = tr("Share", "공유")
    val shareTitle: String get() = tr("Lucirion Voice self-check report", "Lucirion Voice 자체 점검 보고서")
    val back: String get() = tr("Back", "뒤로")
    val waiting: String get() = tr("waiting", "대기")
    val running: String get() = tr("running…", "실행 중…")
    val busy: String get() = tr("A task is running now. Wait for it to end or stop it, then run the self-check.", "지금 작업이 실행 중이에요. 끝나거나 멈춘 뒤에 자체 점검을 실행해 주세요.")
    val lastReport: String get() = tr("Last report", "마지막 보고서")

    /** K51: S5 alone on the CPU without vision, to compare with the usual engine (the GPU). */
    val cpuModel: String get() = tr("S5 on the processor", "S5 프로세서에서")
    val cpuModelSub: String
        get() = tr(
            "Runs only S5, with the model on the processor (no GPU, no vision), to compare with the usual run. The model is loaded again for the next task.",
            "S5만 모델을 프로세서에서(GPU·비전 없이) 실행해 평소 실행과 비교해요. 다음 작업 때 모델을 다시 불러와요.",
        )

    /** K53: S5 alone with the vision part on a synthetic picture of the whole screen, to reproduce a crash on a picture. */
    /** GOLOS K62: «S8 Скорость», the sandbox task with the model and with code, and the model's first-token time. */
    val speed: String get() = tr("S8 Speed", "S8 속도")
    val speedSub: String
        get() = tr(
            "The sandbox task with the model at every step and with code without the model; the model's first token and tokens per second. Nothing on the phone is touched.",
            "샌드박스 작업을 단계마다 모델로, 그리고 모델 없는 코드로 해 보고 모델의 첫 토큰과 초당 토큰을 재요. 휴대폰은 건드리지 않아요.",
        )
    /** GOLOS K77: «S9 Голос», the local recognition on recordings the local voice makes in memory. */
    val voice: String get() = tr("S9 Voice", "S9 음성")
    val voiceSub: String
        get() = tr(
            "The local voice says test phrases into memory and the local recognizer hears them the microphone's way: what was lost at the beginning or the end, and which way is more accurate. The microphone and the speaker are not used; nothing is saved.",
            "로컬 음성이 시험 문장을 메모리에 말하고 로컬 인식기가 마이크와 같은 방식으로 들어요: 앞이나 끝에서 무엇이 빠졌는지, 어느 방식이 더 정확한지 봐요. 마이크와 스피커는 쓰지 않고 아무것도 저장하지 않아요.",
        )
    val visionModel: String get() = tr("S5 with vision", "S5 비전으로")
    val visionModelSub: String
        get() = tr(
            "Runs only S5, with the model reading a one-colour picture of the whole screen made in code. May close the app: it checks whether the model crashes on a picture on this phone.",
            "S5만 실행하고, 모델이 코드로 만든 화면 크기 단색 그림을 읽어요. 앱이 닫힐 수 있어요: 이 휴대폰에서 모델이 그림에서 멈추는지 확인해요.",
        )

    /** K53: the note when the app did not survive «S5 со зрением». */
    val visionCrashed: String get() = tr("S5 with vision: the app closed (a crash on the picture).", "S5 비전으로: 앱이 닫혔어요 (그림에서 멈춤).")

    /** K53: how the step journal names a scenario run with vision. */
    const val VISION_STEP = ":vision"

    /** K53: the step journal's line for [s] ([vision]: «S5 со зрением»). */
    fun stepName(s: Scenario, vision: Boolean): String = s.name + if (vision) VISION_STEP else ""

    /** K53: the scenario of a step journal's line and whether it ran with vision; null when it names none. */
    fun parseStep(text: String): Pair<Scenario, Boolean>? {
        val t = text.trim()
        val s = Scenario.entries.firstOrNull { it.name == t.substringBefore(':') } ?: return null
        return s to t.endsWith(VISION_STEP)
    }

    /** K53: the note of a self-check the app did not survive: «S5 со зрением» has its own words. */
    fun stopNote(s: Scenario, vision: Boolean): String = if (vision && s == Scenario.MODEL) visionCrashed else previousStop(s)

    fun previousStop(s: Scenario): String = tr(
        "The last self-check stopped without finishing at ${s.code} (the app closed). It is in the next report.",
        "지난 자체 점검이 ${s.code}에서 끝나지 못했어요 (앱이 닫혔어요). 다음 보고서에 적혀요.",
    )

    /** A scenario's row for TalkBack: its code, title, status and time. */
    fun row(s: Scenario, r: ScenarioResult?, current: Boolean): String = when {
        r != null -> "${s.code} ${s.title}: ${r.mark.sign} ${SelfCheckReport.seconds(r.ms)}. ${r.summary}"
        current -> "${s.code} ${s.title}: $running"
        else -> "${s.code} ${s.title}: $waiting"
    }
}
