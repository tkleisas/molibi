package gr.molibi.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import gr.molibi.core.ColorScheme
import gr.molibi.core.ThemeKind

data class MolibiColors(
    val background: Color,
    val ink: Color,
    val barBackground: Color,
    val barForeground: Color,
    val caret: Color,
    val selection: Color,
    val dimmedInk: Color,
    val spellError: Color,
)

fun rgbColor(rgb: Long): Color = Color(0xFF000000L or rgb)

fun ColorScheme.toMolibiColors(): MolibiColors = MolibiColors(
    background = rgbColor(background),
    ink = rgbColor(ink),
    barBackground = rgbColor(statusBarBackground),
    barForeground = rgbColor(statusBarForeground),
    caret = rgbColor(caret),
    selection = rgbColor(selection),
    dimmedInk = rgbColor(dimmedInk),
    spellError = rgbColor(spellError),
)

@Composable
fun MolibiTheme(scheme: ColorScheme, content: @Composable () -> Unit) {
    val c = scheme.toMolibiColors()
    val material = if (scheme.kind == ThemeKind.DARK) {
        darkColorScheme(
            primary = c.ink,
            onPrimary = c.background,
            primaryContainer = c.selection,
            onPrimaryContainer = c.ink,
            secondary = c.barForeground,
            onSecondary = c.background,
            secondaryContainer = c.selection,
            onSecondaryContainer = c.ink,
            tertiary = c.ink,
            onTertiary = c.background,
            background = c.background,
            onBackground = c.ink,
            surface = c.background,
            onSurface = c.ink,
            surfaceVariant = c.barBackground,
            onSurfaceVariant = c.barForeground,
            surfaceContainer = c.barBackground,
            surfaceContainerLow = c.barBackground,
            surfaceContainerHigh = c.barBackground,
            surfaceContainerHighest = c.barBackground,
            outline = c.barForeground,
            error = c.spellError,
            onError = c.background,
        )
    } else {
        lightColorScheme(
            primary = c.ink,
            onPrimary = c.background,
            primaryContainer = c.selection,
            onPrimaryContainer = c.ink,
            secondary = c.barForeground,
            onSecondary = c.background,
            secondaryContainer = c.selection,
            onSecondaryContainer = c.ink,
            tertiary = c.ink,
            onTertiary = c.background,
            background = c.background,
            onBackground = c.ink,
            surface = c.background,
            onSurface = c.ink,
            surfaceVariant = c.barBackground,
            onSurfaceVariant = c.barForeground,
            surfaceContainer = c.barBackground,
            surfaceContainerLow = c.barBackground,
            surfaceContainerHigh = c.barBackground,
            surfaceContainerHighest = c.barBackground,
            outline = c.barForeground,
            error = c.spellError,
            onError = c.background,
        )
    }
    MaterialTheme(colorScheme = material, content = content)
}
