package com.phoneuse.ui.theme

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * GOLOS K36: the colours of GOLOS itself (the K25 icon: a sound wave in a ring, navy #0E1A2B, green #3DDC97), as
 * plain ARGB numbers so the JVM tests can check every text and control pair against WCAG 2.1 AA without Compose.
 * [Theme.kt] turns them into [PuColors]; every screen of the app draws with these.
 */
object GolosPalette {
    const val NAVY = 0xFF0E1A2BL
    const val GREEN = 0xFF3DDC97L

    /** One theme's tokens; the names follow [PuColors]. */
    data class Tokens(
        val dark: Boolean,
        val bg: Long, val surface: Long, val sunken: Long, val line: Long, val lineSoft: Long, val inputBorder: Long,
        val text: Long, val textSub: Long, val text2: Long, val bubble: Long,
        val primary: Long, val onPrimary: Long,
        val accent: Long, val accentText: Long, val accentSoft: Long, val accentBorder: Long,
        val danger: Long, val dangerSoft: Long, val dangerBorder: Long,
        val money: Long, val moneySoft: Long, val moneyBorder: Long,
        val secure: Long, val secureSoft: Long, val secureBorder: Long,
        val success: Long, val chip: Long, val segmentBg: Long, val segmentOn: Long,
        val switchOff: Long, val radioOff: Long, val scrim: Long, val glow: Long, val agentDot: Long,
        val liveBg: Long, val liveBorder: Long, val liveText: Long,
        val memory: Long, val memorySoft: Long, val memoryText: Long, val guessBg: Long,
    )

    val light = Tokens(
        dark = false,
        bg = 0xFFF3F6F9, surface = 0xFFFFFFFF, sunken = 0xFFEBF0F5, line = 0xFFD6DEE7, lineSoft = 0xFFE4EAF0,
        inputBorder = 0xFF7A8BA0,
        text = NAVY, textSub = 0xFF4A5A6E, text2 = 0xFF23344A, bubble = 0xFFE3EAF1,
        // The big buttons (mic, send, stop) are the icon's navy disc; green marks what is live or done.
        primary = NAVY, onPrimary = 0xFFFFFFFF,
        accent = 0xFF0E8A5C, accentText = 0xFF0A6B47, accentSoft = 0xFFE2F7EE, accentBorder = 0xFFA8E6CB,
        danger = 0xFFB42318, dangerSoft = 0xFFFEF0EE, dangerBorder = 0xFFF3C9C3,
        money = 0xFF9A4A00, moneySoft = 0xFFFFF1E0, moneyBorder = 0xFFF2CFA0,
        secure = NAVY, secureSoft = 0xFFEEF2F6, secureBorder = 0xFFD6DEE7,
        success = 0xFF0A6B47, chip = 0xFFEEF2F6, segmentBg = 0xFFE4EAF0, segmentOn = 0xFFFFFFFF,
        switchOff = 0xFF7A8BA0, radioOff = 0xFF6B7B8F, scrim = 0x520E1A2B, glow = GREEN, agentDot = 0xFF0E8A5C,
        liveBg = 0xFFE2F7EE, liveBorder = 0xFFA8E6CB, liveText = 0xFF0A6B47,
        memory = 0xFF4A5A6E, memorySoft = 0xFFE4EAF0, memoryText = NAVY, guessBg = 0xFFFFF8E8,
    )

    val dark = Tokens(
        dark = true,
        bg = NAVY, surface = 0xFF16263B, sunken = 0xFF0B1522, line = 0xFF2A3B52, lineSoft = 0xFF22334A,
        inputBorder = 0xFF5B7090,
        text = 0xFFEEF3F8, textSub = 0xFFA9B8CA, text2 = 0xFFCFDAE6, bubble = 0xFF1E3048,
        // The icon's green disc with navy marks.
        primary = GREEN, onPrimary = NAVY,
        accent = GREEN, accentText = 0xFF5BE6A8, accentSoft = 0xFF143A33, accentBorder = 0xFF1F5C4A,
        danger = 0xFFFF8A7A, dangerSoft = 0xFF3A1E24, dangerBorder = 0xFF6A2E34,
        money = 0xFFFFC27A, moneySoft = 0xFF3A2C18, moneyBorder = 0xFF6A4E22,
        secure = 0xFFEEF3F8, secureSoft = 0xFF1B2C42, secureBorder = 0xFF2A3B52,
        success = GREEN, chip = 0xFF1B2C42, segmentBg = 0xFF1B2C42, segmentOn = 0xFF2C4260,
        switchOff = 0xFF5B7090, radioOff = 0xFF7C8DA3, scrim = 0x99000000, glow = GREEN, agentDot = GREEN,
        liveBg = 0xFF143A33, liveBorder = 0xFF1F5C4A, liveText = 0xFF7BEDB9,
        memory = 0xFFA9B8CA, memorySoft = 0xFF1B2C42, memoryText = 0xFFEEF3F8, guessBg = 0xFF2A2A1C,
    )

    /** WCAG 2.1 relative luminance of an opaque ARGB colour. */
    fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF).toDouble() / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** WCAG contrast ratio, 1..21. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** AA for body text. */
    const val AA_TEXT = 4.5

    /** AA for the parts of controls and icons (WCAG 1.4.11). */
    const val AA_UI = 3.0
}

/**
 * GOLOS K36: the sizes of GOLOS's own screens. Text is larger than OpenPhoneUse's (17sp body), every tap target at
 * least [MIN_TOUCH_DP] and the main action ([MAIN_ACTION_DP], the mic) much more. All text is in sp, so the system
 * font size (and Settings "Text size" on top of it) scales it.
 */
object GolosSizes {
    const val MIN_TOUCH_DP = 48
    const val MAIN_ACTION_DP = 72

    /** The mic on the home screen and in the setup check. */
    const val MIC_DP = 132

    /** The stop button of a running task. */
    const val STOP_DP = 72

    const val BODY_SP = 17
    const val TITLE_SP = 26

    /** How much larger every text of the app is drawn than OpenPhoneUse drew it, before the user's own scales. */
    const val TEXT_SCALE = 1.1f

    /** The font scale the app draws with: the system's [system] font size, [TEXT_SCALE], Settings' "Text size" [setting]. */
    fun fontScale(system: Float, setting: Float): Float = system * TEXT_SCALE * setting
}
