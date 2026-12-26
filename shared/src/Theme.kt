package app.sonora.player

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle

private val RED = Color(0xFFFF0033)
val ACCENTS = listOf(
    "Violet" to Color(0xFF8B5CF6), "Ocean" to Color(0xFF0EA5E9), "Emerald" to Color(0xFF10B981), "Sunset" to Color(0xFFF97316),
    "Rose" to Color(0xFFF43F5E), "Gold" to Color(0xFFEAB308), "Mono" to Color(0xFF94A3B8),
    "Spotify green" to Color(0xFF1DB954),
) + (if (Platform.wallpaperColours) listOf("Wallpaper" to Color.Unspecified) else emptyList()) + listOf("YouTube red" to RED)

val MODES = listOf("System", "Dark", "Light", "Black")

private val TYPE = type(FONT)
private val CLASSIC = type(CLASSIC_FONT)
private fun type(font: androidx.compose.ui.text.font.FontFamily) = Typography().run {
    fun TextStyle.own() = copy(fontFamily = font)
    copy(displayLarge.own(), displayMedium.own(), displaySmall.own(), headlineLarge.own(), headlineMedium.own(), headlineSmall.own(), titleLarge.own(), titleMedium.own(), titleSmall.own(),
        bodyLarge.own(), bodyMedium.own(), bodySmall.own(), labelLarge.own(), labelMedium.own(), labelSmall.own())
}

@Composable
fun AppTheme(accent: Int, mode: Int, style: Style, content: @Composable () -> Unit) {
    val dark = when (mode) { 0 -> isSystemInDarkTheme(); 2 -> false; else -> true }
    val seed = ACCENTS.getOrElse(accent) { ACCENTS.last() }.second
    var c = when {
        seed == Color.Unspecified -> wallpaperScheme(dark)
        dark -> {
            val bg = lerp(Color(0xFF0E0E12), seed, 0.05f)
            fun up(f: Float) = lerp(bg, lerp(Color.White, seed, 0.4f), f)
            darkColorScheme(
                // Red turns pink when it is mixed with white.
                primary = lerp(seed, Color.White, if (seed == RED) 0.06f else 0.25f), onPrimary = if (seed == RED) Color.White else Color.Black, primaryContainer = lerp(bg, seed, 0.4f), onPrimaryContainer = Color.White,
                secondary = lerp(seed, Color.White, 0.45f), secondaryContainer = lerp(bg, seed, 0.3f), onSecondaryContainer = Color.White,
                background = bg, surface = bg, surfaceVariant = up(0.12f), surfaceContainerLow = up(0.04f), surfaceContainer = up(0.07f),
                surfaceContainerHigh = up(0.10f), surfaceContainerHighest = up(0.14f),
            )
        }
        else -> {
            val bg = lerp(Color.White, seed, 0.03f)
            fun up(f: Float) = lerp(bg, seed, f)
            lightColorScheme(
                primary = lerp(seed, Color.Black, 0.35f), primaryContainer = up(0.3f), onPrimaryContainer = Color.Black,
                secondary = lerp(seed, Color.Black, 0.45f), secondaryContainer = up(0.2f), onSecondaryContainer = Color.Black,
                background = bg, surface = bg, surfaceVariant = up(0.12f), surfaceContainerLow = up(0.04f), surfaceContainer = up(0.07f),
                surfaceContainerHigh = up(0.10f), surfaceContainerHighest = up(0.14f),
            )
        }
    }
    if (mode == 3) c = c.copy(background = Color.Black, surface = Color.Black, surfaceContainerLow = Color(0xFF0A0A0A), surfaceContainer = Color(0xFF101010),
        surfaceContainerHigh = Color(0xFF1E1E1E), surfaceContainerHighest = Color(0xFF2B2B2B), surfaceVariant = Color(0xFF242424), onSurface = Color(0xFFF1F1F1), onSurfaceVariant = Color(0xFFAAAAAA), outlineVariant = Color(0xFF333333))
    SystemBars(dark)
    androidx.compose.runtime.CompositionLocalProvider(LocalStyle provides style) { MaterialTheme(colorScheme = c, typography = if (style == Style.Classic) CLASSIC else TYPE, content = content) }
}
