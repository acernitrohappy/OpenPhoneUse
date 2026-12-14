package com.phoneuse.routine

import com.phoneuse.i18n.tr
import com.phoneuse.cards.PermissionCard

/**
 * The runtime permissions a routine needs to fire, in the order to ask for them, as the generic [권한 허용]
 * card. The required permission of a need is the one that must be granted; the card may ask for more (coarse
 * with fine).
 *
 * This build asks for no background location (ACCESS_BACKGROUND_LOCATION), so place routines cannot fire
 * ([RoutineGeofences.available] is false, [PLACES_OFF] says why) and a Wi-Fi name may not be readable while the
 * app is in the background ([WIFI_NAME_HINT]).
 */
object RoutinePermissions {
    const val FINE = "android.permission.ACCESS_FINE_LOCATION"
    const val COARSE = "android.permission.ACCESS_COARSE_LOCATION"
    const val BLUETOOTH = "android.permission.BLUETOOTH_CONNECT"
    const val CALENDAR = "android.permission.READ_CALENDAR"
    const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /** Not a runtime permission: notification access (Settings › 알림 읽기), which notification triggers read. */
    const val LISTENER = "phoneuse:notification_listener"

    /** Why a place routine cannot work: shown on its row, its preview card and in the builder. */
    val PLACES_OFF: String get() = tr(
        "Not available in this version · place routines need background location, which this app doesn't ask for",
        "이 버전에서 못 씀 · 장소 루틴은 백그라운드 위치 권한이 필요한데 이 앱은 요청하지 않아요",
    )

    /** A Wi-Fi routine with a network name: the name is location data, hidden from an app in the background. */
    val WIFI_NAME_HINT: String get() = tr(
        "The Wi-Fi name may stay hidden while the app is in the background, and then this routine won't run. Leave the name blank to run on any Wi-Fi.",
        "앱이 백그라운드에 있으면 Wi-Fi 이름을 못 볼 수 있고, 그러면 이 루틴은 실행되지 않아요. 이름을 비우면 아무 Wi-Fi에서나 실행돼요.",
    )

    data class Need(val required: String, val card: PermissionCard)

    private val location get() = Need(FINE, PermissionCard(tr("Location", "위치"), listOf(FINE, COARSE)))

    fun needs(routine: Routine, sdk: Int): List<Need> = buildList {
        when (val t = routine.trigger) {
            // Cannot fire in this build (see PLACES_OFF): nothing to ask for.
            is Trigger.Place -> Unit
            is Trigger.Device -> when (t.kind) {
                DeviceKind.BLUETOOTH_CONNECTED -> if (sdk >= 31) add(Need(BLUETOOTH, PermissionCard(tr("Nearby devices", "근처 기기"), listOf(BLUETOOTH))))
                // The Wi-Fi name is location data: precise location (see WIFI_NAME_HINT for the background).
                DeviceKind.WIFI_CONNECTED -> if (t.detail != null) add(location)
                else -> Unit
            }
            is Trigger.BeforeEvent -> add(Need(CALENDAR, PermissionCard(tr("Calendar", "캘린더"), listOf(CALENDAR))))
            is Trigger.Notification -> add(Need(LISTENER, PermissionCard(tr("Notification access", "알림 읽기"), emptyList(), PermissionCard.SETTINGS_NOTIFICATION_LISTENER)))
            else -> Unit
        }
        // Results and "잠금 해제 후 실행" are notifications.
        if (sdk >= 33) add(Need(NOTIFICATIONS, PermissionCard(tr("Notifications", "알림"), listOf(NOTIFICATIONS), PermissionCard.SETTINGS_NOTIFICATIONS)))
    }

    /**
     * Why a routine that has every permission still cannot work, shown on its row and preview card; null when
     * nothing is in the way. A place routine never works in this build ([PLACES_OFF]). Device triggers are watched
     * by the accessibility service, and operating apps needs it too. [placesPaused] (Play services dropped the
     * geofences because location was off) is kept for when place routines come back.
     */
    @Suppress("UNUSED_PARAMETER")
    fun warning(routine: Routine, accessibilityOn: Boolean, placesPaused: Boolean): String? = when {
        routine.trigger is Trigger.Place -> PLACES_OFF
        !accessibilityOn && routine.trigger is Trigger.Device -> tr("Won't run because the accessibility service is off. Turn on Lucirion Voice in Settings › Accessibility.", "접근성 서비스가 꺼져 있어 실행되지 않아요. 설정 › 접근성에서 Lucirion Voice를 켜 주세요.")
        !accessibilityOn && routine.needsDevice -> tr("Can't operate apps because the accessibility service is off. Turn on Lucirion Voice in Settings › Accessibility.", "접근성 서비스가 꺼져 있어 앱을 조작할 수 없어요. 설정 › 접근성에서 Lucirion Voice를 켜 주세요.")
        (routine.trigger as? Trigger.Device)?.let { it.kind == DeviceKind.WIFI_CONNECTED && it.detail != null } == true -> WIFI_NAME_HINT
        else -> null
    }

    /** The card for the first permission still missing, or null when the routine can fire. */
    fun firstMissing(routine: Routine, sdk: Int, granted: (String) -> Boolean): PermissionCard? =
        needs(routine, sdk).firstOrNull { !granted(it.required) }?.card
}
