package com.phoneuse.phone

import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.provider.AlarmClock
import com.phoneuse.agent.ExtraDevice
import com.phoneuse.agent.QuickExtras
import com.phoneuse.routine.Reminder
import com.phoneuse.routine.RoutineSystem
import com.phoneuse.voice.SpeechPace
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** GOLOS K100: [ExtraDevice] by Android's own intents: an alarm called off, a new note; and the kept speech rate. */
class AndroidExtras private constructor(private val context: Context) : ExtraDevice {
    override fun nextAlarm(): ExtraDevice.NextAlarm? {
        val info = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock ?: return null
        val owner = info.showIntent?.creatorPackage
        val clock = Intent(AlarmClock.ACTION_DISMISS_ALARM).resolveActivity(context.packageManager)?.packageName
        return ExtraDevice.NextAlarm(Instant.ofEpochMilli(info.triggerTime).atZone(ZoneId.systemDefault()), owner != null && owner == clock)
    }

    override fun alarmRings(): Boolean =
        context.getSystemService(AudioManager::class.java)?.activePlaybackConfigurations.orEmpty().any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    override fun dismissAlarm(at: ZonedDateTime?): Boolean {
        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
        if (at == null) {
            // The one that rings.
            intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
        } else {
            intent.putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                .putExtra(AlarmClock.EXTRA_HOUR, at.hour % 12)
                .putExtra(AlarmClock.EXTRA_MINUTES, at.minute)
                .putExtra(AlarmClock.EXTRA_IS_PM, at.hour >= 12)
        }
        return open(intent)
    }

    override fun reminders(): List<Reminder> = RoutineSystem.get(context).reminders()

    override fun removeReminders(ids: Set<Long>) = RoutineSystem.get(context).removeReminders(ids)

    override fun caller(): String? = PhoneUseNotificationListener.callerNow()

    override fun phoneRings(): Boolean = context.getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_RINGTONE

    override fun openNote(text: String): String? {
        // The «create a note» intent of Android's common intents (NoteIntents); Google Keep and others take it.
        val intent = Intent(CREATE_NOTE).setType("text/plain").putExtra(NOTE_TEXT, text).putExtra(Intent.EXTRA_TEXT, text)
        val app = intent.resolveActivity(context.packageManager)?.packageName ?: return null
        val label = runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString() } }.getOrDefault(app)
        return if (open(intent)) label else null
    }

    private fun open(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    companion object {
        private const val CREATE_NOTE = "com.google.android.gms.actions.CREATE_NOTE"
        private const val NOTE_TEXT = "com.google.android.gms.actions.extra.TEXT"
        private const val FILE = "speech_pace"
        private const val RATE = "rate"

        /** Called once when the app starts. */
        fun install(context: Context) {
            val app = context.applicationContext
            QuickExtras.device = AndroidExtras(app)
            val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            SpeechPace.restore(prefs.getFloat(RATE, 1f))
            SpeechPace.save = { prefs.edit().putFloat(RATE, it).apply() }
        }
    }
}
