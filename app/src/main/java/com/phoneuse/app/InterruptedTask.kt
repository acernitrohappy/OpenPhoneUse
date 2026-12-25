package com.phoneuse.app

import android.content.Context
import com.phoneuse.i18n.tr
import com.phoneuse.notify.Notifier
import kotlinx.coroutines.flow.first
import java.time.LocalTime

/**
 * K101: the phone ended the app in the middle of a task (ColorOS does that) and it has just started again. The note in the
 * chat ([ConversationStart.markInterrupted]) is seen only by who opens it, so the user is told: a notification, and speech
 * outside the quiet hours. The words do not name the task: the phone may be locked, with other people near.
 */
object InterruptedTask {
    /** Later than this the user has long noticed, and a voice out of nowhere would only frighten. */
    const val FRESH_MS = 10 * 60_000L

    val TEXT: String
        get() = tr(
            "The phone closed Lucirion Voice in the middle of your last task, so it may not be finished. Say it again if you still need it.",
            "마지막 작업 중에 휴대폰이 Lucirion Voice를 닫아서 끝나지 않았을 수 있어요. 필요하면 다시 말해 주세요.",
        )

    /** [askedAt]: when the newest request without an answer was made. Pure. */
    fun fresh(askedAt: Long, now: Long): Boolean = now - askedAt in 0..FRESH_MS

    suspend fun tell(context: Context, conversationId: Long) {
        val quiet = AppGraph.settings.quietHours.first().contains(LocalTime.now().let { it.hour * 60 + it.minute })
        val posted = Notifier.result(context, conversationId, null, TEXT, quiet)
        // TalkBack reads the notification; the app's voice would speak over it.
        if (quiet || (posted && ScreenReader.on(context))) return
        AppVoice.say(context, TEXT, always = true)
    }
}
