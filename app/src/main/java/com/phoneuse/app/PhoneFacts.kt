package com.phoneuse.app

import android.os.Build
import com.phoneuse.diagnostics.PhoneInfo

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

    /** A system property by reflection (android.os.SystemProperties is hidden), or null. */
    private fun prop(name: String): String? = runCatching {
        val c = Class.forName("android.os.SystemProperties")
        (c.getMethod("get", String::class.java).invoke(null, name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
