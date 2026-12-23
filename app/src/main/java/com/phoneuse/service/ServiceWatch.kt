package com.phoneuse.service

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.phoneuse.app.AppGraph
import com.phoneuse.app.AppVoice
import com.phoneuse.app.ReadAloud
import com.phoneuse.app.ScreenReader
import com.phoneuse.i18n.tr
import com.phoneuse.notify.Notifier
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalTime

/** GOLOS K92 (UX-03): the accessibility service as the phone has it now. */
enum class AccessState {
    ON,

    /** On in the phone's settings; its connection is still coming up (a restart takes a second or two). */
    STARTING,
    OFF,

    /** On in the phone's settings but not connected for [AccessTracker.GRACE_MS]: only off and on again helps. */
    NOT_ANSWERING,
    ;

    /** Shown as a problem: a restart in progress is none. */
    val broken: Boolean get() = this == OFF || this == NOT_ANSWERING
}

/** Tells a service that is starting from one that is on but does not answer. Pure. */
class AccessTracker(private val graceMs: Long = GRACE_MS) {
    private var waitingSince: Long? = null

    @Synchronized
    fun state(enabled: Boolean, connected: Boolean, now: Long): AccessState {
        if (connected || !enabled) {
            waitingSince = null
            return if (connected) AccessState.ON else AccessState.OFF
        }
        val since = waitingSince ?: now.also { waitingSince = it }
        return if (now - since >= graceMs) AccessState.NOT_ANSWERING else AccessState.STARTING
    }

    companion object {
        const val GRACE_MS = 10_000L
    }
}

/** The words about a service that is off or does not answer: spoken, in the notification, the banner and a task's reply. */
object ServiceText {
    val OFF: String
        get() = tr(
            "The accessibility service is off. Without it Lucirion Voice can't press for you. Open the settings and turn on Lucirion Voice.",
            "접근성 서비스가 꺼졌어요. 이게 없으면 Lucirion Voice가 대신 누를 수 없어요. 설정을 열고 Lucirion Voice를 켜 주세요.",
        )
    val NOT_ANSWERING: String
        get() = tr(
            "The accessibility service is on but does not answer. Open the settings, turn Lucirion Voice off and on again.",
            "접근성 서비스가 켜져 있지만 응답하지 않아요. 설정을 열고 Lucirion Voice를 껐다가 다시 켜 주세요.",
        )
    val TITLE: String get() = tr("Lucirion Voice can't press for you", "Lucirion Voice가 대신 누를 수 없어요")
    val OPEN: String get() = tr("Open accessibility settings", "접근성 설정 열기")

    /** What is wrong, or null while the service works or is starting. */
    fun problem(state: AccessState): String? = when (state) {
        AccessState.OFF -> OFF
        AccessState.NOT_ANSWERING -> NOT_ANSWERING
        AccessState.ON, AccessState.STARTING -> null
    }
}

/**
 * GOLOS K92 (UX-02): some phones (ColorOS, realme UI) turn the accessibility service off by themselves, and nothing said
 * so. After the connection goes away this waits [CHECK_MS] and looks again; a normal restart is back by then and nothing
 * is said. Still gone: a notification that opens the settings, and speech (not in the quiet hours). Once for each
 * loss: [KEY_WAS_ON] is set again only when the service connects. The same check runs when the process starts, since
 * such a phone may end the process together with the service.
 */
object ServiceWatch {
    const val CHECK_MS = 10_500L

    /** After a start of the process (a reboot too) the system may need longer to connect the service. */
    const val START_CHECK_MS = 30_000L

    private const val TAG = "ServiceWatch"
    private const val FILE = "golos_service_watch"
    private const val KEY_WAS_ON = "was_on"
    private const val NOTIFICATION_TAG = "service_off"
    private const val WAIT_SPEECH_MS = 30_000L

    private val tracker = AccessTracker()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.w(TAG, "check failed: ${e.javaClass.simpleName}") },
    )

    @Volatile private var check: Job? = null

    /** Whether to tell the user now: the service had worked, and it is off or silent after the wait. Pure. */
    fun tell(wasOn: Boolean, after: AccessState): Boolean = wasOn && after.broken

    fun state(context: Context): AccessState =
        tracker.state(enabled(context), PhoneUseAccessibilityService.connected.value, SystemClock.elapsedRealtime())

    /** Lucirion Voice is switched on in the phone's accessibility settings (whether or not it is connected). */
    fun enabled(context: Context): Boolean {
        val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(context, PhoneUseAccessibilityService::class.java)
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun connected(context: Context) {
        check?.cancel()
        val app = context.applicationContext
        val p = prefs(app)
        if (!p.getBoolean(KEY_WAS_ON, false)) p.edit().putBoolean(KEY_WAS_ON, true).apply()
        Notifier.cancel(app, NOTIFICATION_TAG, 0)
    }

    fun disconnected(context: Context) = checkAfter(context, CHECK_MS)

    fun processStarted(context: Context) {
        if (prefs(context.applicationContext).getBoolean(KEY_WAS_ON, false)) checkAfter(context, START_CHECK_MS)
    }

    private fun checkAfter(context: Context, waitMs: Long) {
        val app = context.applicationContext
        check?.cancel()
        check = scope.launch {
            state(app) // the wait for a service that is on in the settings starts now
            delay(waitMs)
            val now = state(app)
            if (tell(prefs(app).getBoolean(KEY_WAS_ON, false), now)) {
                prefs(app).edit().putBoolean(KEY_WAS_ON, false).apply()
                ServiceText.problem(now)?.let { say(app, it) }
            }
        }
    }

    private suspend fun say(app: Context, text: String) {
        val quiet = AppGraph.settings.quietHours.first().contains(LocalTime.now().let { it.hour * 60 + it.minute })
        val tap = PendingIntent.getActivity(
            app, 0, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val posted = Notifier.post(
            app, NOTIFICATION_TAG, 0,
            Notifier.builder(app, Notifier.Channel.NEEDS_OK, quiet)
                .setContentTitle(ServiceText.TITLE)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_ERROR)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build(),
        )
        // TalkBack reads the notification; the app's voice would speak over it.
        if (quiet || (posted && ScreenReader.on(app))) return
        withTimeoutOrNull(WAIT_SPEECH_MS) { ReadAloud.speaking.first { !it } }
        AppVoice.say(app, text, always = true)
    }

    private fun prefs(app: Context) = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
