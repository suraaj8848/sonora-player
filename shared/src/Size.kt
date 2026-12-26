package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** The size of everything in the app, in percent. It makes a new layout, unlike the magnifying glass (`Lens`). */
object Zoom {
    /** The sizes of a browser. A phone has less room, so it leaves out the extremes. */
    val STEPS = if (Platform.phone) listOf(75, 80, 90, 100, 110, 125, 150) else listOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200)
    private val prefs = Platform.settings("ui")
    var percent by mutableIntStateOf(prefs.int("zoom", 100).coerceIn(STEPS.first(), STEPS.last())); private set

    fun to(p: Int) {
        val n = p.coerceIn(STEPS.first(), STEPS.last())
        if (n != percent) { percent = n; prefs["zoom"] = "$n" }
    }
    fun larger() = to(STEPS.firstOrNull { it > percent } ?: STEPS.last())
    fun smaller() = to(STEPS.lastOrNull { it < percent } ?: STEPS.first())
}

/** A slider for the size. The app changes when the finger lets go; until then a sample shows it, so the slider stays where the finger is. */
@Composable
fun SizeSlider() {
    var at by remember(Zoom.percent) { mutableIntStateOf(Zoom.percent) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row { Text("Size of the app", Modifier.weight(1f)); Text("$at%", color = MaterialTheme.colorScheme.primary) }
        // Catches on the normal size, which is hard to hit otherwise.
        Bar(at.toFloat(), { v -> at = if (abs(v - 100) < 5) 100 else (v / 5).roundToInt() * 5 }, range = Zoom.STEPS.first().toFloat()..Zoom.STEPS.last().toFloat(), done = { Zoom.to(at) })
        if (at != Zoom.percent) {
            val d = LocalDensity.current; val f = at / Zoom.percent.toFloat()
            CompositionLocalProvider(LocalDensity provides Density(d.density * f, d.fontScale)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))); Spacer(Modifier.width(12.dp))
                    Column { Text("A song looks like this", maxLines = 1, overflow = TextOverflow.Ellipsis); Text("Let go to use this size", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}
