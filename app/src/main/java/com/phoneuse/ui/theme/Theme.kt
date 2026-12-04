package com.phoneuse.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.unit.sp
import com.phoneuse.R
import com.phoneuse.app.ThemeMode

/** Design tokens for the light and dark themes. */
@Immutable
data class PuColors(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val line: Color,
    val lineSoft: Color,
    val inputBorder: Color,
    val text: Color,
    val textSub: Color,
    /** Secondary body text (step lines, card bodies). */
    val text2: Color,
    val bubble: Color,
    /** Fill of primary buttons, send/stop and switches: the text colour. */
    val primary: Color,
    val onPrimary: Color,
    val accent: Color,
    val accentText: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    val danger: Color,
    val dangerSoft: Color,
    val dangerBorder: Color,
    val money: Color,
    val moneySoft: Color,
    val moneyBorder: Color,
    val secure: Color,
    val secureSoft: Color,
    val secureBorder: Color,
    val success: Color,
    /** Sunken boxes inside cards (file lists, quoted content). */
    val sunken: Color,
    val chip: Color,
    val segmentBg: Color,
    val segmentOn: Color,
    val switchOff: Color,
    val radioOff: Color,
    val scrim: Color,
    val glow: Color,
    val agentDot: Color,
    val liveBg: Color,
    val liveBorder: Color,
    val liveText: Color,
    /** Memory purple: used-memory chips, the "기억했어요" line. */
    val memory: Color,
    val memorySoft: Color,
    val memoryText: Color,
    /** Background of a memory the app is not sure about ("맞나요?"). */
    val guessBg: Color,
)

/** GOLOS K36: the palette is GOLOS's own ([GolosPalette]); the token names stay those of OpenPhoneUse's screens. */
fun puColors(t: GolosPalette.Tokens): PuColors = PuColors(
    dark = t.dark,
    bg = Color(t.bg), surface = Color(t.surface), line = Color(t.line), lineSoft = Color(t.lineSoft),
    inputBorder = Color(t.inputBorder), text = Color(t.text), textSub = Color(t.textSub), text2 = Color(t.text2),
    bubble = Color(t.bubble), primary = Color(t.primary), onPrimary = Color(t.onPrimary),
    accent = Color(t.accent), accentText = Color(t.accentText), accentSoft = Color(t.accentSoft), accentBorder = Color(t.accentBorder),
    danger = Color(t.danger), dangerSoft = Color(t.dangerSoft), dangerBorder = Color(t.dangerBorder),
    money = Color(t.money), moneySoft = Color(t.moneySoft), moneyBorder = Color(t.moneyBorder),
    secure = Color(t.secure), secureSoft = Color(t.secureSoft), secureBorder = Color(t.secureBorder),
    success = Color(t.success), sunken = Color(t.sunken), chip = Color(t.chip), segmentBg = Color(t.segmentBg),
    segmentOn = Color(t.segmentOn), switchOff = Color(t.switchOff), radioOff = Color(t.radioOff), scrim = Color(t.scrim),
    glow = Color(t.glow), agentDot = Color(t.agentDot), liveBg = Color(t.liveBg), liveBorder = Color(t.liveBorder),
    liveText = Color(t.liveText), memory = Color(t.memory), memorySoft = Color(t.memorySoft), memoryText = Color(t.memoryText),
    guessBg = Color(t.guessBg),
)

val LightPu = puColors(GolosPalette.light)

val DarkPu = puColors(GolosPalette.dark)

val LocalPu = staticCompositionLocalOf { LightPu }

/** Shorthand for the current palette. */
val pu: PuColors
    @Composable get() = LocalPu.current

private val fontProvider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs,
)

/** IBM Plex Sans KR, downloaded on demand; text falls back to the system sans-serif until (or unless) it loads. */
val PlexSans = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { w ->
        Font(GoogleFont("IBM Plex Sans KR"), fontProvider, w)
    },
)

/** IBM Plex Mono for times, distances and counts. */
val PlexMono = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { w ->
        Font(GoogleFont("IBM Plex Mono"), fontProvider, w)
    },
)

/** Tabular figures, as the boards' `.mono` class. */
val MonoStyle = TextStyle(fontFamily = PlexMono, fontFeatureSettings = "tnum")

// GOLOS K36: 17sp body (OpenPhoneUse: 15sp); the whole app is drawn GolosSizes.TEXT_SCALE larger on top (PhoneUseTheme).
private val BaseText = TextStyle(fontFamily = PlexSans, fontSize = GolosSizes.BODY_SP.sp, lineHeight = 26.sp)

private val PuTypography = Typography().let { t ->
    Typography(
        displayLarge = t.displayLarge.copy(fontFamily = PlexSans),
        displayMedium = t.displayMedium.copy(fontFamily = PlexSans),
        displaySmall = t.displaySmall.copy(fontFamily = PlexSans),
        headlineLarge = t.headlineLarge.copy(fontFamily = PlexSans),
        headlineMedium = t.headlineMedium.copy(fontFamily = PlexSans),
        headlineSmall = t.headlineSmall.copy(fontFamily = PlexSans),
        titleLarge = t.titleLarge.copy(fontFamily = PlexSans),
        titleMedium = t.titleMedium.copy(fontFamily = PlexSans),
        titleSmall = t.titleSmall.copy(fontFamily = PlexSans),
        bodyLarge = BaseText,
        bodyMedium = BaseText,
        bodySmall = t.bodySmall.copy(fontFamily = PlexSans),
        labelLarge = t.labelLarge.copy(fontFamily = PlexSans),
        labelMedium = t.labelMedium.copy(fontFamily = PlexSans),
        labelSmall = t.labelSmall.copy(fontFamily = PlexSans),
    )
}

@Composable
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * [fontScale]: Settings "글자 크기", on top of the system font size. [golosText]: GOLOS's own larger text
 * ([GolosSizes.TEXT_SCALE]) for the app's screens (MainActivity); the overlay and the widgets keep their sizes.
 */
@Composable
fun PhoneUseTheme(dark: Boolean, fontScale: Float = 1f, golosText: Boolean = false, content: @Composable () -> Unit) {
    val c = if (dark) DarkPu else LightPu
    val scheme = if (dark) {
        darkColorScheme(
            primary = c.primary, onPrimary = c.onPrimary, background = c.bg, onBackground = c.text,
            surface = c.surface, onSurface = c.text, onSurfaceVariant = c.textSub, outline = c.inputBorder,
            outlineVariant = c.line, error = c.danger, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
            surfaceContainerHigh = c.surface, surfaceContainerHighest = c.surface, scrim = Color.Black,
        )
    } else {
        lightColorScheme(
            primary = c.primary, onPrimary = c.onPrimary, background = c.bg, onBackground = c.text,
            surface = c.surface, onSurface = c.text, onSurfaceVariant = c.textSub, outline = c.inputBorder,
            outlineVariant = c.line, error = c.danger, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
            surfaceContainerHigh = c.surface, surfaceContainerHighest = c.surface, scrim = Color.Black,
        )
    }
    val selection = TextSelectionColors(handleColor = c.accent, backgroundColor = c.accent.copy(alpha = 0.3f))
    MaterialTheme(colorScheme = scheme, typography = PuTypography) {
        CompositionLocalProvider(
            LocalPu provides c,
            androidx.compose.foundation.text.selection.LocalTextSelectionColors provides selection,
        ) {
            // The system font size (d.fontScale), GOLOS's larger text and Settings "Text size", multiplied.
            val d = LocalDensity.current
            val scale = if (golosText) GolosSizes.fontScale(d.fontScale, fontScale) else d.fontScale * fontScale
            if (scale == d.fontScale) {
                content()
            } else {
                CompositionLocalProvider(LocalDensity provides Density(d.density, scale), content = content)
            }
        }
    }
}
