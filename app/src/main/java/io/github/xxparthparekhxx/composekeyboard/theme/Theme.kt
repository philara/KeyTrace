package io.github.xxparthparekhxx.composekeyboard.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType

@Immutable
data class KeyboardColors(
    val background: Color,
    val keyBackground: Color,
    val keyTextColor: Color,
    val accentKeyBackground: Color,
    val accentKeyTextColor: Color,
    val actionKeyBackground: Color,
    val actionKeyTextColor: Color,
    val headerBackground: Color,
    val headerIconColor: Color,
    val keyShadow: Color,
    val popupBackground: Color,
    val popupTextColor: Color,
    val spaceBarText: Color
) {
    /**
     * Colour for selection markers, highlights, carets and links drawn straight
     * on [background] or [keyBackground]. It is the action-key colour when that
     * already stands out from both, otherwise a lighter (dark themes) or darker
     * (light themes) shade of it. Dark Slate's action colour is only 1.3:1
     * against its own background, so using it directly made markers vanish.
     */
    val indicator: Color = indicatorFor(actionKeyBackground, background, keyBackground)

    /**
     * Secondary text and icons drawn straight on the board: [background] and
     * [headerBackground], which every theme sets to the same colour. Panel
     * labels, empty states and header controls use it. [accentKeyTextColor] is
     * chosen for the accent key only, so on a light board with a dark accent it
     * came out white on white (R2R-1).
     */
    val secondaryOnBoard: Color = readableOn(accentKeyTextColor, background)

    /**
     * Secondary text and icons drawn on [keyBackground]: clip rows and
     * quick-settings rows. Same reason as [secondaryOnBoard].
     */
    val secondaryOnKey: Color = readableOn(accentKeyTextColor, keyBackground)
}

/** Themes safe to offer on the given API level. Material You dynamic themes need API 31+. */
fun availableThemeTypes(apiLevel: Int = Build.VERSION.SDK_INT): List<KeyboardThemeType> {
    return KeyboardThemeType.entries.filter { theme ->
        val isDynamic = theme == KeyboardThemeType.DYNAMIC_DARK || theme == KeyboardThemeType.DYNAMIC_LIGHT
        !isDynamic || apiLevel >= Build.VERSION_CODES.S
    }
}

/** WCAG 2.x contrast ratio between two opaque colours, from 1 to 21. */
fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/** Text-level contrast (WCAG AA for normal text), which also covers icons and borders. */
const val MIN_INDICATOR_CONTRAST = 4.5f

/** Picks white or near-black, whichever contrasts more with [background]. */
fun contrastingText(background: Color): Color {
    val nearBlack = Color(0xFF1A1A1A)
    return if (contrastRatio(Color.White, background) >= contrastRatio(nearBlack, background)) {
        Color.White
    } else {
        nearBlack
    }
}

private fun indicatorFor(base: Color, background: Color, keyBackground: Color): Color {
    val towards = if (background.luminance() < 0.5f) Color.White else Color.Black
    var shade = base
    var step = 0
    while (step < 20 &&
        (contrastRatio(shade, background) < MIN_INDICATOR_CONTRAST ||
            contrastRatio(shade, keyBackground) < MIN_INDICATOR_CONTRAST)
    ) {
        step++
        shade = lerp(base, towards, step / 20f)
    }
    return shade
}

/**
 * [preferred] when it reaches text-level contrast on [surface], otherwise
 * [contrastingText]. On mid greys (about #767676 to #828282) neither white nor
 * its near-black reaches 4.5:1 but pure black does, so that is the last resort.
 */
internal fun readableOn(preferred: Color, surface: Color): Color {
    if (contrastRatio(preferred, surface) >= MIN_INDICATOR_CONTRAST) return preferred
    val fallback = contrastingText(surface)
    if (contrastRatio(fallback, surface) >= MIN_INDICATOR_CONTRAST) return fallback
    return if (contrastRatio(Color.Black, surface) > contrastRatio(fallback, surface)) Color.Black else fallback
}

/**
 * [color] at the smallest alpha from [alpha] up (in steps of [FADE_STEP])
 * whose blend over [surface] still reaches text-level contrast, or opaque if
 * none does. [secondaryOnBoard][KeyboardColors.secondaryOnBoard] and
 * [secondaryOnKey][KeyboardColors.secondaryOnKey] reach 4.5:1 only when
 * opaque; faded to 60 % for body text on a mid-grey board they fell to about
 * 3:1 (R3R-4). A colour that already passes keeps the requested alpha.
 */
internal fun fadedTextOn(color: Color, surface: Color, alpha: Float): Color {
    var a = alpha
    while (a < 1f) {
        val faded = color.copy(alpha = a)
        if (contrastRatio(faded.compositeOver(surface), surface) >= MIN_INDICATOR_CONTRAST) return faded
        a += FADE_STEP
    }
    return color.copy(alpha = 1f)
}

private const val FADE_STEP = 0.05f

val LocalKeyboardColors = staticCompositionLocalOf {
    KeyboardColors(
        background = DarkBg,
        keyBackground = DarkKeyBg,
        keyTextColor = DarkKeyText,
        accentKeyBackground = DarkAccentKeyBg,
        accentKeyTextColor = DarkAccentKeyText,
        actionKeyBackground = DarkActionKeyBg,
        actionKeyTextColor = DarkActionKeyText,
        headerBackground = DarkBg,
        headerIconColor = DarkAccentKeyText,
        keyShadow = Color.Black.copy(alpha = 0.3f),
        popupBackground = DarkKeyBg,
        popupTextColor = DarkKeyText,
        spaceBarText = DarkAccentKeyText.copy(alpha = 0.6f)
    )
}

/**
 * Builds [KeyboardColors] for a theme without reading [LocalContext], so it can be
 * called from plain JVM tests. The dynamic themes resolve their scheme from the
 * system in [getKeyboardColors]; here they fall back to the dark/light preset.
 */
fun buildKeyboardColors(
    themeType: KeyboardThemeType,
    customColors: CustomThemeColors = CustomThemeColors()
): KeyboardColors {
    return when (themeType) {
        KeyboardThemeType.CUSTOM -> {
            val bg = Color(customColors.background)
            val keyBg = Color(customColors.keyBackground)
            val keyText = Color(customColors.keyTextColor)
            val accentBg = Color(customColors.accentKeyBackground)
            val accentText = Color(customColors.accentKeyTextColor)
            val actionBg = Color(customColors.actionKeyBackground)
            val actionText = Color(customColors.actionKeyTextColor)

            KeyboardColors(
                background = bg,
                keyBackground = keyBg,
                keyTextColor = keyText,
                accentKeyBackground = accentBg,
                accentKeyTextColor = accentText,
                actionKeyBackground = actionBg,
                actionKeyTextColor = actionText,
                headerBackground = bg,
                // The accent text is derived against the accent key, but these two
                // sit on the board and on the plain keys (U3).
                headerIconColor = readableOn(accentText, bg),
                keyShadow = Color.Black.copy(alpha = 0.25f),
                popupBackground = accentBg,
                popupTextColor = keyText,
                spaceBarText = readableOn(accentText, keyBg)
            )
        }
        KeyboardThemeType.MATERIAL_DARK -> getDarkColors()
        KeyboardThemeType.MATERIAL_LIGHT -> getLightColors()
        KeyboardThemeType.AMOLED -> KeyboardColors(
            background = AmoledBg,
            keyBackground = AmoledKeyBg,
            keyTextColor = AmoledKeyText,
            accentKeyBackground = AmoledAccentKeyBg,
            accentKeyTextColor = AmoledAccentKeyText,
            actionKeyBackground = AmoledActionKeyBg,
            actionKeyTextColor = AmoledActionKeyText,
            headerBackground = AmoledBg,
            headerIconColor = AmoledAccentKeyText,
            keyShadow = Color.Transparent,
            popupBackground = Color(0xFF222222),
            popupTextColor = AmoledKeyText,
            spaceBarText = AmoledAccentKeyText
        )
        KeyboardThemeType.NORD -> KeyboardColors(
            background = NordBg,
            keyBackground = NordKeyBg,
            keyTextColor = NordKeyText,
            accentKeyBackground = NordAccentKeyBg,
            accentKeyTextColor = NordAccentKeyText,
            actionKeyBackground = NordActionKeyBg,
            actionKeyTextColor = NordActionKeyText,
            headerBackground = NordBg,
            headerIconColor = NordAccentKeyText,
            keyShadow = Color.Black.copy(alpha = 0.25f),
            popupBackground = NordAccentKeyBg,
            popupTextColor = NordKeyText,
            spaceBarText = NordAccentKeyText
        )
        KeyboardThemeType.SUNSET -> KeyboardColors(
            background = SunsetBg,
            keyBackground = SunsetKeyBg,
            keyTextColor = SunsetKeyText,
            accentKeyBackground = SunsetAccentKeyBg,
            accentKeyTextColor = SunsetAccentKeyText,
            actionKeyBackground = SunsetActionKeyBg,
            actionKeyTextColor = SunsetActionKeyText,
            headerBackground = SunsetBg,
            headerIconColor = SunsetAccentKeyText,
            keyShadow = Color.Black.copy(alpha = 0.3f),
            popupBackground = SunsetAccentKeyBg,
            popupTextColor = SunsetKeyText,
            spaceBarText = SunsetAccentKeyText
        )
        KeyboardThemeType.CYBERPUNK -> KeyboardColors(
            background = CyberBg,
            keyBackground = CyberKeyBg,
            keyTextColor = CyberKeyText,
            accentKeyBackground = CyberAccentKeyBg,
            accentKeyTextColor = Color.White,
            actionKeyBackground = CyberActionKeyBg,
            actionKeyTextColor = CyberActionKeyText,
            headerBackground = CyberBg,
            headerIconColor = CyberKeyText,
            keyShadow = Color(0xFF00F0FF).copy(alpha = 0.15f),
            popupBackground = CyberAccentKeyBg,
            popupTextColor = CyberKeyText,
            spaceBarText = CyberAccentKeyText
        )
        // Dynamic themes need the system color extraction; without LocalContext we
        // fall back to the dark/light preset (the real scheme is resolved below).
        KeyboardThemeType.DYNAMIC_DARK -> getDarkColors()
        KeyboardThemeType.DYNAMIC_LIGHT -> getLightColors()
    }
}

@Composable
fun getKeyboardColors(
    themeType: KeyboardThemeType,
    customColors: CustomThemeColors = CustomThemeColors()
): KeyboardColors {
    if (themeType == KeyboardThemeType.DYNAMIC_DARK || themeType == KeyboardThemeType.DYNAMIC_LIGHT) {
        val context = LocalContext.current
        val isDark = themeType == KeyboardThemeType.DYNAMIC_DARK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Building a dynamic scheme hits the system's color extraction;
            // cache it so grid tiles and recompositions don't re-run it.
            val dynamicScheme = remember(context, isDark) {
                if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            return dynamicKeyboardColors(dynamicScheme, isDark)
        }
        // API < 31: dynamic themes are not offered (G8); fall back to dark/light.
    }
    return buildKeyboardColors(themeType, customColors)
}

/** Maps a Material You [scheme] onto the keyboard's colour roles. */
internal fun dynamicKeyboardColors(scheme: ColorScheme, isDark: Boolean): KeyboardColors = KeyboardColors(
    background = scheme.surfaceContainer,
    keyBackground = scheme.surfaceContainerHigh,
    keyTextColor = scheme.onSurface,
    accentKeyBackground = scheme.surfaceContainerHighest,
    accentKeyTextColor = scheme.onSurfaceVariant,
    actionKeyBackground = scheme.primary,
    actionKeyTextColor = scheme.onPrimary,
    headerBackground = scheme.surfaceContainer,
    headerIconColor = scheme.onSurfaceVariant,
    keyShadow = Color.Black.copy(alpha = if (isDark) 0.3f else 0.12f),
    popupBackground = scheme.inverseSurface,
    popupTextColor = scheme.inverseOnSurface,
    // Full strength: at 60% the label fell to about 4.0:1 (dark) and 2.9:1
    // (light) on the Material 3 baseline tones (U9).
    spaceBarText = scheme.onSurfaceVariant
)

private fun getDarkColors() = KeyboardColors(
    background = DarkBg,
    keyBackground = DarkKeyBg,
    keyTextColor = DarkKeyText,
    accentKeyBackground = DarkAccentKeyBg,
    accentKeyTextColor = DarkAccentKeyText,
    actionKeyBackground = DarkActionKeyBg,
    actionKeyTextColor = DarkActionKeyText,
    headerBackground = DarkBg,
    headerIconColor = DarkAccentKeyText,
    keyShadow = Color.Black.copy(alpha = 0.35f),
    popupBackground = Color(0xFF38384A),
    popupTextColor = DarkKeyText,
    spaceBarText = DarkAccentKeyText
)

private fun getLightColors() = KeyboardColors(
    background = LightBg,
    keyBackground = LightKeyBg,
    keyTextColor = LightKeyText,
    accentKeyBackground = LightAccentKeyBg,
    accentKeyTextColor = LightAccentKeyText,
    actionKeyBackground = LightActionKeyBg,
    actionKeyTextColor = LightActionKeyText,
    headerBackground = LightBg,
    headerIconColor = LightAccentKeyText,
    keyShadow = Color.Black.copy(alpha = 0.1f),
    popupBackground = Color(0xFFFFFFFF),
    popupTextColor = LightKeyText,
    spaceBarText = LightAccentKeyText
)

/**
 * Material theme for the companion app chrome. Kept independent from the
 * keyboard palette so the settings UI stays readable while theme tiles
 * still preview the live keyboard colors.
 */
@Composable
fun CompanionTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF8B8DFF),
            onPrimary = Color(0xFF1A1B4B),
            surface = Color(0xFF121318)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF4F46E5),
            onPrimary = Color.White,
            surface = Color(0xFFF7F7FB)
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

@Composable
fun ComposeKeyboardTheme(
    themeType: KeyboardThemeType = KeyboardThemeType.MATERIAL_DARK,
    customColors: CustomThemeColors = CustomThemeColors(),
    content: @Composable () -> Unit
) {
    val keyboardColors = getKeyboardColors(themeType, customColors)
    val isLight = themeType == KeyboardThemeType.MATERIAL_LIGHT ||
            themeType == KeyboardThemeType.DYNAMIC_LIGHT

    val colorScheme = if (isLight) {
        lightColorScheme(
            primary = keyboardColors.actionKeyBackground,
            onPrimary = keyboardColors.actionKeyTextColor,
            surface = keyboardColors.background,
            onSurface = keyboardColors.keyTextColor
        )
    } else {
        darkColorScheme(
            primary = keyboardColors.actionKeyBackground,
            onPrimary = keyboardColors.actionKeyTextColor,
            surface = keyboardColors.background,
            onSurface = keyboardColors.keyTextColor
        )
    }

    CompositionLocalProvider(LocalKeyboardColors provides keyboardColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
