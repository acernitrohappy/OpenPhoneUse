package com.phoneuse.diagnostics

import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.skills.ReactPhrases
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.eyesfree.EyesFreeCommand
import com.phoneuse.i18n.tr
import com.phoneuse.voice.ListenOptions
import com.phoneuse.voice.PhraseAudio
import com.phoneuse.voice.PhrasePipeline
import com.phoneuse.voice.SecondPass
import com.phoneuse.voice.SherpaAudio
import com.phoneuse.voice.VoiceTrace
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/**
 * GOLOS K77 «S9 Голос по записи»: the local recognition checks itself, with nobody speaking. Each of Dima's test
 * phrases ([PHRASES]) is said by the local voice (the same that reads the answers) into memory, at 16 kHz, with
 * silence around it (0.5 s before: the pre-roll and the first word; one phrase with 0.8 s in the middle: an early end
 * of the phrase), and goes through the microphone's own way ([PhrasePipeline]: the first pass, the end-of-phrase
 * rules on the recording's own time, the second pass, [SecondPass.choose], the screen's join). Then the text is
 * compared with what was said: word errors, a lost beginning, a lost end, an end of the phrase before the last word;
 * and parsed as a task would be (only parsed: nothing is run).
 *
 * Three ways ([Way]) on the same recordings: as now (first + second pass), the first pass alone, the second pass alone
 * over the whole recording, to see which is more accurate on this phone. No microphone, no speaker, nothing written:
 * the audio lives in memory only. The phrases are our own test text, so the report shows them. Pure apart from the
 * parts given in; tested on the JVM with fakes.
 */
class VoiceLoopback(
    /** The local voice saying a text, as 16 kHz mono samples; null when it gave nothing. */
    private val speak: (String) -> FloatArray?,
    /** A new first-pass stream for one phrase. */
    private val firstPass: () -> PhrasePipeline.Stream,
    private val release: (PhrasePipeline.Stream) -> Unit = {},
    /** The second pass as the microphone uses it, or null (no GigaAM). */
    private val secondPass: SecondPass? = null,
    /** The second pass's recognizer on a whole recording (way [Way.SECOND]), or null. */
    private val whole: SecondPass.PhraseRecognizer? = null,
    private val options: ListenOptions = ListenOptions(),
    /** The phone's clock (ms), for how long the passes took. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** K77: what is heard after a stop; 0 is how it was before K77 (the tests' «before»). */
    private val stopTail: Int = PhrasePipeline.STOP_TAIL_SAMPLES,
) {
    /**
     * One test phrase: [shown] as Dima says it (the report and the parse), [parts] as the voice says them (Cyrillic
     * for app names, so the voice reads them as he does), with [MID_PAUSE_S] between parts. [release]: the mic is held
     * and let go this many seconds before the sound ends (the last syllable), instead of the pause ending it.
     */
    data class Phrase(val shown: String, val parts: List<String>, val release: Double? = null) {
        val said: String get() = parts.joinToString(" ")
    }

    /** The ways S9 compares. */
    enum class Way { BOTH, FIRST, SECOND }

    /** A recording: its samples and where the speech in it begins and ends (by loudness). */
    class Recording(val samples: FloatArray, val speechStart: Int, val speechEnd: Int)

    /**
     * A text heard against the text said: word error rate (substitutions, deletions and insertions over the words
     * said), the words lost, and whether the first or the last word said is missing ([score]).
     */
    data class Score(val words: Int, val errors: Int, val lost: Int, val lostStart: Boolean, val lostEnd: Boolean) {
        val wer: Double get() = if (words == 0) 0.0 else errors.toDouble() / words
        val lostShare: Double get() = if (words == 0) 0.0 else lost.toDouble() / words
    }

    /** One phrase heard one way: the text, its score, which pass was taken and how listening ended. */
    data class Heard(
        val phrase: Phrase,
        val way: Way,
        val text: String,
        val score: Score,
        val taken: SecondPass.Source? = null,
        val end: VoiceTrace.End? = null,
        /** The end of the phrase was decided before the last word was over. */
        val earlyEnd: Boolean = false,
        val routeOk: Boolean = true,
        val route: String = "",
    ) {
        val clean: Boolean get() = !score.lostStart && !score.lostEnd
    }

    /** A way's totals over the phrases. */
    data class Totals(val way: Way, val phrases: Int, val clean: Int, val wer: Double, val routes: Int, val early: Int)

    /** Runs S9: every phrase said once, heard the three ways. */
    suspend fun run(phrases: List<Phrase> = PHRASES): ScenarioResult {
        val started = clock()
        val heard = LinkedHashMap<Way, MutableList<Heard>>()
        var spoken = 0
        var firstMs = 0L
        var firstAudioMs = 0L
        for (p in phrases) {
            currentCoroutineContext().ensureActive()
            val rec = record(p) ?: continue
            spoken++
            val t0 = clock()
            val both = hear(p, rec, Way.BOTH)
            heard.getOrPut(Way.BOTH) { ArrayList() } += both
            if (secondPass != null) {
                val t1 = clock()
                heard.getOrPut(Way.FIRST) { ArrayList() } += hear(p, rec, Way.FIRST)
                firstMs += clock() - t1
            } else {
                firstMs += clock() - t0
            }
            firstAudioMs += PhrasePipeline.sampleMs(rec.samples.size.toLong())
            whole?.let { w -> heard.getOrPut(Way.SECOND) { ArrayList() } += wholeHeard(p, rec, w) }
        }
        val ms = clock() - started
        if (spoken == 0) return ScenarioResult(Scenario.VOICE, CheckMark.FAIL, ms, tr("The local voice said nothing: nothing to hear", "로컬 음성이 아무것도 말하지 않았어요: 들을 것이 없어요"))
        return result(heard, ms, firstMs, firstAudioMs)
    }

    /** [p] said by the local voice, with the silences around and between its parts; null when the voice gave nothing. */
    fun record(p: Phrase): Recording? {
        val parts = p.parts.map { speak(it) ?: return null }
        if (parts.any { it.isEmpty() }) return null
        return assemble(parts)
    }

    private fun hear(p: Phrase, rec: Recording, way: Way): Heard {
        val stream = firstPass()
        try {
            val pass = if (way == Way.BOTH) secondPass else null
            val audio = pass?.let { PhraseAudio() }
            val feed = PhrasePipeline.ArrayFeed(rec.samples)
            val releaseAt = p.release?.let { rec.speechEnd - (it * SherpaAudio.SAMPLE_RATE).toInt() }
            val hold = releaseAt != null
            val session = object : PhrasePipeline.Session {
                override fun stopAsked(): Boolean = releaseAt != null && feed.position >= releaseAt
            }
            val heard = PhrasePipeline.hear(stream, feed, options.copy(hold = hold), session, PhrasePipeline::sampleMs, audio, stopTail = stopTail)
            val phrase = PhrasePipeline.finish(stream, pass, audio)
            val text = PhrasePipeline.joined(phrase, heard).orEmpty()
            val early = !hold && heard.end == VoiceTrace.End.PAUSE && heard.fedSamples < rec.speechEnd
            return scored(p, way, text, phrase.taken, heard.end, early)
        } finally {
            runCatching { release(stream) }
        }
    }

    private fun wholeHeard(p: Phrase, rec: Recording, w: SecondPass.PhraseRecognizer): Heard {
        val text = runCatching { w.recognize(rec.samples, SherpaAudio.SAMPLE_RATE).trim() }.getOrDefault("")
        return scored(p, Way.SECOND, text, null, null, false)
    }

    private fun scored(p: Phrase, way: Way, text: String, taken: SecondPass.Source?, end: VoiceTrace.End?, early: Boolean): Heard {
        val expected = route(p.shown)
        val got = route(text)
        return Heard(p, way, text, score(p.said, text), taken, end, early, routeOk = got == expected, route = got)
    }

    private fun result(heard: Map<Way, List<Heard>>, ms: Long, firstMs: Long, firstAudioMs: Long): ScenarioResult {
        val main = heard[Way.BOTH].orEmpty()
        val totals = Way.entries.mapNotNull { w -> heard[w]?.takeIf { it.isNotEmpty() }?.let { totals(w, it) } }
        val mainTotals = totals.first { it.way == Way.BOTH }
        val mark = verdict(mainTotals)
        val lines = ArrayList<CheckLine>()
        val pause = "%.1f".format(options.endPause.silenceMs / 1000.0)
        lines += CheckLine(tr("The local voice said ${main.size} phrases into memory; pause at the end of a phrase: $pause s", "로컬 음성이 문장 ${main.size}개를 메모리에 말했어요; 말 끝의 멈춤: ${pause}초"))
        if (firstAudioMs > 0) {
            val rtf = "%.2f".format(firstMs.toDouble() / firstAudioMs)
            lines += CheckLine(tr("First pass: ${firstMs} ms for ${firstAudioMs} ms of audio (×$rtf of real time)", "1차: 오디오 ${firstAudioMs}ms에 ${firstMs}ms (실시간의 ×$rtf)"))
        }
        if (secondPass == null) lines += CheckLine(tr("No second pass (GigaAM) on the phone: ways «first pass only» and «second pass only» are not compared", "휴대폰에 2차(GigaAM)가 없어요: «1차만»과 «2차만»은 비교하지 않아요"), CheckMark.WARN)
        for (h in main) lines += line(h, detailed = true)
        for (t in totals) lines += CheckLine(totalsText(t), verdict(t))
        best(totals)?.let { lines += CheckLine(tr("More accurate on these phrases: ${wayName(it)}", "이 문장들에서 더 정확한 방식: ${wayName(it)}")) }
        for (w in listOf(Way.FIRST, Way.SECOND)) for (h in heard[w].orEmpty()) lines += line(h, detailed = false)
        val summary = tr(
            "Without a lost beginning or end: ${mainTotals.clean} of ${mainTotals.phrases} · word errors ${percent(mainTotals.wer)}",
            "앞뒤 손실 없음: ${mainTotals.phrases}개 중 ${mainTotals.clean} · 단어 오류 ${percent(mainTotals.wer)}",
        )
        return ScenarioResult(Scenario.VOICE, mark, ms, summary, lines)
    }

    private fun line(h: Heard, detailed: Boolean): CheckLine {
        val parts = ArrayList<String>()
        parts += tr("WER ${percent(h.score.wer)}", "WER ${percent(h.score.wer)}")
        if (h.score.lostStart) parts += tr("beginning lost", "앞부분 손실")
        if (h.score.lostEnd) parts += tr("end lost", "끝부분 손실")
        if (h.earlyEnd) parts += tr("the phrase ended before the last word", "마지막 단어 전에 문장이 끝남")
        if (detailed) {
            h.taken?.let { parts += taken(it) }
            if (h.end == VoiceTrace.End.STOPPED) parts += tr("the pause did not end it", "멈춤으로 끝나지 않음")
            parts += (if (h.routeOk) tr("right way", "맞는 경로") else tr("wrong way", "틀린 경로")) + ": " + h.route
        }
        val mark = when {
            !h.clean || h.earlyEnd -> CheckMark.FAIL
            h.score.wer > 0 || !h.routeOk -> CheckMark.WARN
            else -> CheckMark.OK
        }
        val prefix = if (detailed) "" else "${wayLetter(h.way)} "
        return CheckLine("$prefix«${h.phrase.shown}» → «${h.text}» · " + parts.joinToString(" · "), mark)
    }

    private fun totalsText(t: Totals): String = tr(
        "${wayName(t.way)}: without losses ${t.clean} of ${t.phrases} · word errors ${percent(t.wer)} · right way ${t.routes} of ${t.phrases} · early end ${t.early}",
        "${wayName(t.way)}: 손실 없음 ${t.phrases}개 중 ${t.clean} · 단어 오류 ${percent(t.wer)} · 맞는 경로 ${t.phrases}개 중 ${t.routes} · 이른 끝 ${t.early}",
    )

    companion object {
        /** Silence before the phrase: the pre-roll and the first word. */
        const val LEAD_S = 0.5

        /** Silence between the parts of a phrase: a pause that must not end it. */
        const val MID_PAUSE_S = 0.8

        /** Silence after: room for the end-of-phrase rules (rule 2 and the longest pause, [com.phoneuse.voice.EndPause.LONG]). */
        const val TRAIL_S = 4.5

        /** ✅ from this share of phrases without a lost beginning or end. */
        const val OK_SHARE = 0.8

        /** ⚠️ from this share, ❌ below. */
        const val WARN_SHARE = 0.5

        /** Dima's phrases (GOLOS K77); one with a pause in the middle, one with the held mic let go on its last syllable. */
        val PHRASES = listOf(
            Phrase("открой WhatsApp Бизнес", listOf("открой ватсап бизнес")),
            Phrase("ответь на сообщение", listOf("ответь на сообщение")),
            Phrase("открой мой инстаграм копию и поставь три лайка", listOf("открой мой инстаграм копию", "и поставь три лайка")),
            Phrase("найди в ютубе кофе и включи", listOf("найди в ютубе кофе и включи")),
            Phrase("позвони маме", listOf("позвони маме")),
            Phrase("какая версия андроида", listOf("какая версия андроида")),
            Phrase("открой настройки и найди яркость", listOf("открой настройки и найди яркость")),
            Phrase("кто мне написал сегодня", listOf("кто мне написал сегодня")),
            Phrase("поставь таймер на десять минут", listOf("поставь таймер на десять минут")),
            Phrase("прочитай всё", listOf("прочитай всё")),
            Phrase("что на экране", listOf("что на экране")),
            Phrase("открой второй инстаграм", listOf("открой второй инстаграм")),
            Phrase("открой телеграм", listOf("открой телеграм")),
            Phrase("сколько сейчас времени", listOf("сколько сейчас времени")),
            Phrase("открой мой инстаграм копию и поставь лайки", listOf("открой мой инстаграм копию и поставь лайки"), release = 0.25),
        )

        /** The recording of [parts]: [LEAD_S] of silence, the parts with [MID_PAUSE_S] between them, [TRAIL_S] after. */
        fun assemble(parts: List<FloatArray>, rate: Int = SherpaAudio.SAMPLE_RATE): Recording {
            fun silence(s: Double) = FloatArray((s * rate).toInt())
            val pieces = ArrayList<FloatArray>()
            pieces += silence(LEAD_S)
            parts.forEachIndexed { i, p ->
                if (i > 0) pieces += silence(MID_PAUSE_S)
                pieces += p
            }
            pieces += silence(TRAIL_S)
            val all = FloatArray(pieces.sumOf { it.size })
            var at = 0
            for (p in pieces) {
                p.copyInto(all, at)
                at += p.size
            }
            val (start, end) = speech(all)
            return Recording(all, start, end)
        }

        /** Where the speech in [samples] begins and ends: the first and last sample above a tenth of the peak. */
        fun speech(samples: FloatArray): Pair<Int, Int> {
            var peak = 0f
            for (s in samples) peak = maxOf(peak, abs(s))
            if (peak <= 0f) return 0 to 0
            val level = peak * 0.1f
            val first = samples.indexOfFirst { abs(it) >= level }
            val last = samples.indexOfLast { abs(it) >= level }
            return first to last + 1
        }

        // ---- the score -------------------------------------------------------------------------------------------

        fun score(said: String, heard: String): Score {
            val r = words(said)
            val h = words(heard)
            val n = r.size
            val m = h.size
            val d = Array(n + 1) { IntArray(m + 1) }
            for (i in 0..n) d[i][0] = i
            for (j in 0..m) d[0][j] = j
            for (i in 1..n) for (j in 1..m) {
                val sub = if (same(r[i - 1], h[j - 1])) 0 else 1
                d[i][j] = minOf(d[i - 1][j - 1] + sub, d[i - 1][j] + 1, d[i][j - 1] + 1)
            }
            // Back from the end: a word said is matched (or replaced), deleted, or a word heard was inserted.
            val deleted = BooleanArray(n)
            var i = n
            var j = m
            while (i > 0 || j > 0) {
                when {
                    i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + (if (same(r[i - 1], h[j - 1])) 0 else 1) -> { i--; j-- }
                    i > 0 && d[i][j] == d[i - 1][j] + 1 -> { deleted[i - 1] = true; i-- }
                    else -> j--
                }
            }
            return Score(n, d[n][m], deleted.count { it }, n > 0 && deleted.first(), n > 0 && deleted.last())
        }

        /** Words for the score: lower case, ё as е, digits as their Russian words, nothing but letters and digits. */
        fun words(text: String): List<String> =
            text.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.map { NUMBERS[it] ?: it }

        /** The same word: equal, the same name in [ALIASES], or (five letters and more) one letter apart. */
        fun same(a: String, b: String): Boolean {
            if (a == b) return true
            val ga = ALIASES.indexOfFirst { a in it }
            if (ga >= 0 && b in ALIASES[ga]) return true
            return minOf(a.length, b.length) >= 5 && oneApart(a, b)
        }

        private fun oneApart(a: String, b: String): Boolean {
            if (abs(a.length - b.length) > 1) return false
            var i = 0
            var j = 0
            var edits = 0
            while (i < a.length && j < b.length) {
                if (a[i] == b[j]) {
                    i++; j++
                    continue
                }
                if (++edits > 1) return false
                when {
                    a.length > b.length -> i++
                    a.length < b.length -> j++
                    else -> { i++; j++ }
                }
            }
            return edits + (a.length - i) + (b.length - j) <= 1
        }

        /** How the recognizers write the app names Dima says. */
        private val ALIASES = listOf(
            setOf("ватсап", "вотсап", "вацап", "воцап", "ватсапп", "вотсапп", "whatsapp"),
            setOf("инстаграм", "инстаграмм", "инстограм", "instagram"),
            setOf("ютубе", "ютуб", "ютюбе", "ютюб", "youtube"),
            setOf("телеграм", "телеграмм", "telegram"),
            setOf("андроида", "андроид", "android"),
        )

        private val NUMBERS = mapOf("3" to "три", "10" to "десять", "2" to "два", "1" to "один", "5" to "пять")

        // ---- the parse (nothing is run) -------------------------------------------------------------------------

        /** Which way [text] would go in a task, by parsing only: the code's own paths first, the model last. */
        fun route(text: String): String {
            val t = text.trim()
            if (t.isEmpty()) return tr("nothing heard", "들은 것 없음")
            return when {
                runCatching { HalfPhrase.cut(t) }.getOrNull() != null -> tr("cut short: asks first", "덜 끝남: 먼저 물어봄")
                runCatching { EyesFreeCommand.parse(t) }.getOrNull() != null -> tr("screen command", "화면 명령")
                runCatching { ReactPhrases.parse(t) }.getOrNull() != null -> tr("likes skill", "좋아요 기술")
                runCatching { SkillPhrases.parse(t) }.getOrNull() != null -> tr("skill", "기술")
                else -> runCatching { QuickIntent.parse(t) }.getOrNull()?.let { tr("quick command: ${SelfCheck.kind(it)}", "빠른 명령: ${SelfCheck.kind(it)}") }
                    ?: runCatching { QuickIntent.compound(t) }.getOrNull()?.let { tr("quick command, two steps", "빠른 명령, 두 단계") }
                    ?: runCatching { FuzzyIntent.understand(t) }.getOrNull()?.let { tr("fuzzy: ${it.kind.name.lowercase()}", "유사 인식: ${it.kind.name.lowercase()}") }
                    ?: tr("the model", "모델")
            }
        }

        // ---- the totals ------------------------------------------------------------------------------------------

        fun totals(way: Way, heard: List<Heard>): Totals = Totals(
            way, heard.size, heard.count { it.clean },
            if (heard.isEmpty()) 0.0 else heard.sumOf { it.score.errors }.toDouble() / maxOf(1, heard.sumOf { it.score.words }),
            heard.count { it.routeOk }, heard.count { it.earlyEnd },
        )

        /** ✅ at [OK_SHARE] of phrases without a lost beginning or end, ⚠️ at [WARN_SHARE], ❌ below. */
        fun verdict(t: Totals): CheckMark {
            if (t.phrases == 0) return CheckMark.SKIP
            val share = t.clean.toDouble() / t.phrases
            return when {
                share >= OK_SHARE -> CheckMark.OK
                share >= WARN_SHARE -> CheckMark.WARN
                else -> CheckMark.FAIL
            }
        }

        /** The most accurate way: most phrases without losses, then the fewest word errors; null with one way only. */
        fun best(totals: List<Totals>): Way? {
            if (totals.size < 2) return null
            return totals.sortedWith(compareByDescending<Totals> { it.clean }.thenBy { it.wer }.thenByDescending { it.routes }).first().way
        }

        fun wayName(w: Way): String = when (w) {
            Way.BOTH -> tr("(a) first + second pass", "(a) 1차 + 2차")
            Way.FIRST -> tr("(b) first pass only", "(b) 1차만")
            Way.SECOND -> tr("(c) second pass only, whole recording", "(c) 2차만, 녹음 전체")
        }

        private fun wayLetter(w: Way): String = when (w) {
            Way.BOTH -> tr("(a)", "(a)")
            Way.FIRST -> tr("(b)", "(b)")
            Way.SECOND -> tr("(c)", "(c)")
        }

        /** Which pass's text a phrase got, and why, in words. */
        fun taken(source: SecondPass.Source): String = when (source) {
            SecondPass.Source.SECOND_PASS -> tr("2nd pass taken", "2차 사용")
            SecondPass.Source.FIRST_PASS_LONGER -> tr("1st pass taken: the 2nd was shorter", "1차 사용: 2차가 더 짧음")
            SecondPass.Source.FIRST_PASS_TIMEOUT -> tr("1st pass taken: the 2nd was late", "1차 사용: 2차가 늦음")
            SecondPass.Source.FIRST_PASS_BUSY -> tr("1st pass taken: the 2nd was busy", "1차 사용: 2차가 바쁨")
            SecondPass.Source.FIRST_PASS_FAILED -> tr("1st pass taken: the 2nd failed", "1차 사용: 2차 실패")
            SecondPass.Source.FIRST_PASS_EMPTY -> tr("1st pass taken: the 2nd heard nothing", "1차 사용: 2차가 못 들음")
            SecondPass.Source.FIRST_PASS_NO_AUDIO, SecondPass.Source.FIRST_PASS_TOO_LONG -> tr("1st pass taken: no audio for the 2nd", "1차 사용: 2차에 줄 오디오 없음")
        }

        fun percent(x: Double): String = "${Math.round(x * 100)}%"
    }
}
