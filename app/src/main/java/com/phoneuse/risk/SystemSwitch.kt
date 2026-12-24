package com.phoneuse.risk

import com.phoneuse.screen.UiNode

/**
 * System switches and the lock screen (GOLOS K35, owner's report from a realme GT 6: a local model, lost in Settings,
 * tapped "Связь с Windows" and the lock screen's "проведите пальцем"). A touch on a switch in a settings app, or on a
 * system feature (Wi-Fi, Bluetooth, airplane mode, Phone Link, mobile data, hotspot, debugging, accessibility, app
 * permissions) in a settings app or the quick settings panel, always asks on a SECURITY card. The lock screen is never
 * touched. Independent of the AI risk judge, which can never clear it.
 */
object SystemSwitch {
    /** Settings apps of the vendors the owner's phones run (AOSP, Google, Samsung, OPPO/realme/OnePlus, Xiaomi, Huawei). */
    private val settingsPackages = setOf(
        "com.android.settings", "com.android.settings.intelligence", "com.google.android.settings",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.phone", // mobile network settings
        "com.oplus.wirelesssettings", "com.coloros.wirelesssettings", "com.oplus.battery",
        "com.miui.securitycenter", "com.huawei.systemmanager",
    )

    private val settingsVendors = listOf("com.android.", "com.google.android.", "com.samsung.", "com.sec.", "com.oplus.", "com.coloros.",
        "com.oneplus.", "com.heytap.", "com.realme.", "com.miui.", "com.xiaomi.", "com.huawei.", "com.hihonor.", "com.motorola.")

    const val SYSTEM_UI = "com.android.systemui"

    /** Whether [packageName] is a settings app ("com.oplus.settings", "com.samsung.android.settings.x", "com.coloros.settings"). */
    fun isSettingsPackage(packageName: String?): Boolean {
        val pkg = packageName?.lowercase() ?: return false
        if (pkg in settingsPackages) return true
        return "settings" in pkg && settingsVendors.any { pkg.startsWith(it) }
    }

    /** System features whose row or tile is a switch, in the owner's languages (ru, uk, bg, es, en). Lowercased text. */
    private val features = listOf(
        "wi-fi", "wifi", "wi‑fi", "wlan", "bluetooth", "блютуз", "nfc",
        "режим полёта", "режим полета", "авиарежим", "в самолёте", "в самолете", "airplane", "aeroplane", "flight mode", "режим польоту", "самолетен режим", "modo avión", "modo avion",
        "связь с windows", "связь с виндовс", "phone link", "link to windows", "зв'язок з windows", "enlace a windows",
        "мобильные данные", "мобильный интернет", "передача данных", "mobile data", "cellular data", "мобільні дані", "мобилни данни", "datos móviles", "datos moviles",
        "точка доступа", "точку доступа", "модем", "hotspot", "tethering", "точка доступу", "punto de acceso", "anclaje",
        "отладк", "для разработчиков", "debugging", "developer options", "налагодж", "для розробників", "depuración", "depuracion",
        "специальные возможности", "спец. возможности", "спецвозможности", "accessibility", "спеціальні можливості", "достъпност", "accesibilidad",
        "разрешени", "permission", "дозвол", "разрешения", "permiso",
        "геолокац", "местоположен", "location", "геодан", "ubicación", "ubicacion",
        "vpn", "впн",
    )

    /** The lock screen's own words: an unlock prompt is never touched. */
    private val lockWords = listOf(
        "проведите пальцем", "проведите вверх", "проведите по экрану", "чтобы разблокировать", "для разблокировки", "разблокируйте",
        "swipe up to unlock", "swipe to unlock", "swipe up to open", "slide to unlock", "проведіть пальцем", "плъзнете", "desliza para desbloquear",
        "чтобы использовать устройство",
    )

    private val switchClasses = listOf("switch", "togglebutton", "checkbox", "compoundbutton", "radiobutton")

    /** Whether [label] names a system feature that is a switch. */
    fun isFeature(label: String?): Boolean {
        val t = label?.lowercase()?.replace('ё', 'е') ?: return false
        return features.any { t.contains(it.replace('ё', 'е')) }
    }

    /** Whether [label] (in any app) is the lock screen's unlock prompt, or the tap is on the keyguard itself. */
    fun isLockScreen(packageName: String?, label: String?, viewId: String? = null): Boolean {
        val id = viewId?.lowercase().orEmpty()
        if (packageName == SYSTEM_UI && ("keyguard" in id || "lock_icon" in id || "lockscreen" in id)) return true
        val t = label?.lowercase() ?: return false
        return lockWords.any { t.contains(it) }
    }

    /** Whether [node] is a switch itself: checkable, or a switch class. */
    fun isSwitchNode(node: UiNode): Boolean {
        if (node.checkable) return true
        val cls = node.className?.lowercase() ?: return false
        return switchClasses.any { cls.substringAfterLast('.').contains(it) }
    }

    /**
     * Whether touching [node] (labelled [label]; [inside] are the elements within its bounds, e.g. a settings row's
     * own switch) in [packageName] changes a system switch: a switch in a settings app, or a system feature's row in a
     * settings app or the quick settings panel.
     */
    fun isSystemSwitch(packageName: String?, node: UiNode?, label: String?, inside: List<UiNode> = emptyList()): Boolean {
        val settings = isSettingsPackage(packageName)
        if (settings && node != null && (isSwitchNode(node) || inside.any(::isSwitchNode))) return true
        // K94: «Разрешения приложений» is a page of lists; every switch on it asks by itself (above).
        if (RiskGuard.isPermissionPage(label, packageName)) return false
        val words = listOfNotNull(label, node?.contentDescription, node?.text).joinToString(" ")
        return (settings || packageName == SYSTEM_UI) && isFeature(words)
    }

    /** What the model reads when it tried to touch the lock screen. */
    const val LOCK_REFUSAL = "REFUSED: this is the lock screen. The assistant never touches it. Nothing was done; " +
        "finish with success false and tell the user to unlock the phone."
}
