package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The themes: how the app is laid out. The colour and the appearance are settings of their own, and every theme works with each of them. */
enum class Style(val about: String) {
    Classic("The first look of Sonora"),
    Cinema("A large cover at the top, floating player"),
    Dusk("Calm, with large tiles and upright sliders"),
    Studio("Slim sidebar, lists and large genre cards"),
    Gallery("Covers and pictures on every page"),
    Quiet("Flat and plain, no picture behind it");

    /** The cover of the song that is on lies behind the screens. */
    val scenic get() = this == Cinema || this == Dusk || this == Studio || this == Gallery
    /** The equalizer stands up. */
    val upright get() = this == Dusk || this == Gallery
}

val LocalStyle = staticCompositionLocalOf { Style.Classic }
val classic @Composable get() = LocalStyle.current == Style.Classic

/** The themes as small drawings of the app. */
@Composable
fun StylePicker(now: Style, pick: (Style) -> Unit) = Section("Theme") {
    val c = MaterialTheme.colorScheme
    Style.entries.forEach { s ->
        val on = s == now
        val red = c.primary
        val paper = if (s.scenic) Color(0xFF15151B) else Color.Black
        val line = Color.White.copy(alpha = 0.16f)
        Column(Modifier.width(148.dp).clip(RoundedCornerShape(10.dp)).clickable { pick(s) }.border(2.dp, if (on) c.primary else c.onSurface.copy(alpha = 0.15f), RoundedCornerShape(10.dp)).padding(8.dp)) {
            Row(Modifier.fillMaxWidth().height(78.dp).clip(RoundedCornerShape(6.dp)).background(paper)) {
                Column(Modifier.width(if (s == Style.Studio) 14.dp else 28.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.05f)).padding(3.dp), Arrangement.spacedBy(4.dp)) {
                    repeat(4) { i -> Box(Modifier.fillMaxWidth().height(if (s == Style.Studio) 8.dp else 5.dp).clip(RoundedCornerShape(2.dp)).background(if (i == 0) red.copy(alpha = 0.8f) else line)) }
                    if (s == Style.Gallery) { Spacer(Modifier.weight(1f)); Box(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF8A4A86))) }
                }
                Column(Modifier.weight(1f)) {
                    val sky = when (s) { Style.Cinema -> listOf(Color(0xFFC2543C), paper); Style.Dusk -> listOf(Color(0xFF55557A), paper); Style.Studio -> listOf(Color(0xFF7A4F8F), paper); Style.Gallery -> listOf(Color(0xFF8A4A86), Color(0xFF3A2A55)); Style.Classic -> listOf(Color(0xFF4A1018), paper); else -> listOf(paper, paper) }
                    Box(Modifier.fillMaxWidth().height(if (s == Style.Cinema || s == Style.Studio) 34.dp else 22.dp).background(Brush.verticalGradient(sky))) { Box(Modifier.padding(5.dp, 8.dp).size(38.dp, 5.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.85f))) }
                    Row(Modifier.weight(1f).padding(horizontal = 5.dp, vertical = 3.dp), Arrangement.spacedBy(4.dp)) { repeat(3) { Box(Modifier.weight(1f).height(if (s == Style.Dusk) 24.dp else 17.dp).clip(RoundedCornerShape(3.dp)).background(paint("$it$s"))) } }
                    val bar = if (s == Style.Cinema) Modifier.padding(horizontal = 4.dp, vertical = 2.dp).clip(RoundedCornerShape(3.dp)) else Modifier
                    Box(bar.fillMaxWidth().height(10.dp).background(Color.White.copy(alpha = 0.12f))) { Box(Modifier.fillMaxWidth(0.45f).height(1.5.dp).background(red)) }
                }
            }
            Text(s.name, Modifier.padding(top = 8.dp), if (on) c.primary else c.onSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            Text(s.about, color = c.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, minLines = 2, maxLines = 2)
        }
    }
}
