package com.phoneuse.app

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import com.phoneuse.agent.DeviceLevels
import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.phone.AndroidControlsSource

/**
 * The phone as the self-check report names it (GOLOS K49) and the quick «какая версия андроида» tells it (K56): the maker,
 * the model, Android and its SDK, the maker's skin (ColorOS, realme UI, MIUI, One UI) from the system properties when
 * they are there, and the firmware's build name. Nothing leaves the phone.
 */
object PhoneFacts {
    fun read(): PhoneInfo {
        val skins = listOfNotNull(
            prop("ro.build.version.oplusrom")?.let { "ColorOS $it" } ?: prop("ro.build.version.opporom")?.let { "ColorOS $it" },
            prop("ro.build.version.realmeui")?.let { "realme UI $it" },
            prop("ro.miui.ui.version.name")?.let { "MIUI $it" },
            prop("ro.build.version.oneui")?.let { "One UI $it" },
            prop("ro.build.version.emui"),
        )
        return PhoneInfo(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            android = Build.VERSION.RELEASE.orEmpty(),
            sdk = Build.VERSION.SDK_INT,
            skin = skins.joinToString(" · ").ifEmpty { null },
            build = Build.DISPLAY,
        )
    }

    /**
     * GOLOS K84: the levels the quick «сколько свободной памяти», «сколько заряда», «сколько оперативки» tell. Storage:
     * StorageStatsManager (free as the Storage page counts it, the size as the phone is sold: 256 GB, not 238), else
     * StatFs of /data; the battery as device_status reads it; RAM from ActivityManager.MemoryInfo. No permission is
     * needed for any of them; a part that cannot be read is null.
     */
    fun levels(context: Context): DeviceLevels {
        val stats = runCatching { context.getSystemService(StorageStatsManager::class.java) }.getOrNull()
        val statFs = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val free = runCatching { stats?.getFreeBytes(StorageManager.UUID_DEFAULT) }.getOrNull() ?: statFs?.availableBytes
        val total = runCatching { stats?.getTotalBytes(StorageManager.UUID_DEFAULT) }.getOrNull() ?: statFs?.totalBytes
        val battery = runCatching { AndroidControlsSource(context).battery() }.getOrNull()
        val memory = runCatching {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info) ?: return@runCatching null
            info
        }.getOrNull()
        return DeviceLevels(
            storageFreeBytes = free,
            storageTotalBytes = total,
            batteryPercent = battery?.percent,
            charging = battery?.charging,
            ramAvailableBytes = memory?.availMem,
            ramTotalBytes = memory?.totalMem,
        )
    }

    /** A system property by reflection (android.os.SystemProperties is hidden), or null. */
    private fun prop(name: String): String? = runCatching {
        val c = Class.forName("android.os.SystemProperties")
        (c.getMethod("get", String::class.java).invoke(null, name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
