package com.phoneuse.app

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import com.phoneuse.diagnostics.Diagnostics
import com.phoneuse.privacy.RunPlace
import com.phoneuse.speed.RouteKind
import com.phoneuse.speed.SpeedLog
import com.phoneuse.speed.SpeedMarks
import com.phoneuse.speed.TaskProfile
import com.phoneuse.speed.TaskProfiler
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * GOLOS K62: the runner's few points of measuring ([AgentRunner] calls these): a [TaskProfiler] at the start of a task
 * with the phone's memory and battery readers, and its [TaskProfile] into [SpeedLog] at the end. Never throws: a
 * measurement that fails costs the profile, never the task.
 */
internal object SpeedRun {
    private const val TAG = "PhoneUse"

    /** Opens the log in filesDir once (the runner and the «Скорость» screen both may be first). */
    fun attach(context: Context) {
        runCatching { SpeedLog.attach(File(context.applicationContext.filesDir, SpeedLog.FILE)) }
    }

    @Volatile private var attached = false

    /** A profiler for the task starting now; a recognition that just ended makes it a spoken task. */
    fun begin(context: Context): TaskProfiler? = runCatching {
        if (!attached) {
            attach(context)
            attached = true
        }
        val app = context.applicationContext
        TaskProfiler(memoryMb = ::rssMb, chargeUah = { charge(app) }).also { it.asr(SpeedMarks.takeAsr()) }
    }.getOrNull()

    /** Who did the task: the code ([quick]), or the brain of [place]; nobody when no brain was found. */
    fun route(quick: Boolean, place: RunPlace?): RouteKind = when {
        quick -> RouteKind.QUICK
        place == RunPlace.PHONE -> RouteKind.PHONE
        place == RunPlace.COMPUTER -> RouteKind.COMPUTER
        place == RunPlace.CLOUD -> RouteKind.CLOUD
        else -> RouteKind.NONE
    }

    /** Stores [profiler]'s profile of the task [text] (its first characters only with «включать формулировку» on). */
    suspend fun end(settings: SettingsStore, profiler: TaskProfiler?, route: RouteKind, cancelled: Boolean, text: String) {
        profiler ?: return
        try {
            val phrase = if (settings.speedPhrase.first()) TaskProfile.phraseOf(text) else null
            if (route == RouteKind.PHONE) profiler.brain(com.phoneuse.model.local.LocalModel.lastBackend)
            val profile = profiler.finish(route, cancelled, phrase)
            SpeedLog.add(profile)
            Log.i(TAG, "speed route=${route.code} end=${profile.end.code} total=${profile.totalMs}ms slowest=${profile.slowest?.code}")
        } catch (e: Exception) {
            Log.w(TAG, "speed profile failed: ${e.javaClass.simpleName}")
        }
    }

    private fun rssMb(): Long? = runCatching { Diagnostics.rssMb(File("/proc/self/status").readText()) }.getOrNull()

    /** The battery's charge counter in µAh, or null where the phone does not report it. */
    private fun charge(app: Context): Long? = runCatching {
        val v = app.getSystemService(BatteryManager::class.java)?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        v?.takeIf { it > 0 && it != Long.MIN_VALUE }
    }.getOrNull()
}
