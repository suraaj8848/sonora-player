package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The players of the Classic theme. */
@Composable
fun ClassicMini(vm: PlayerVm, wide: Boolean, open: () -> Unit) {
    val m = vm.now.item ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) { Swipe(Icons.Default.SkipPrevious, vm::previous, vm::next, Icons.Default.SkipNext) {
        Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(m.art, 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Line(m.title)
                Line(m.artist, MaterialTheme.typography.bodySmall)
            }
            if (wide) {
                Box(Modifier.weight(1.4f)) { Seek(vm) }
                IconButton(vm::toggleShuffle) { Icon(Icons.Default.Shuffle, "Shuffle", tint = if (vm.now.shuffle) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
                IconButton(vm::previous) { Icon(Icons.Default.SkipPrevious, "Previous") }
            }
            if (vm.now.loading) CircularProgressIndicator(Modifier.size(24.dp)) else IconButton(vm::toggle) { Icon(if (vm.now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.now.playing) "Pause" else "Play") }
            IconButton(vm::next) { Icon(Icons.Default.SkipNext, "Next") }
            if (wide) {
                vm.byKey[m.key]?.takeIf { it.online }?.let { Heart(vm, it); DownloadButton(vm, it) }
                IconButton(open) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Lyrics, video and queue") }
                Volume(vm)
            }
        }
    } }
}

@Composable
fun ClassicPlayer(vm: PlayerVm, top: androidx.compose.ui.unit.Dp = 0.dp, close: (() -> Unit)? = null) {
    val n = vm.now
    val m = n.item ?: return
    val tint = MaterialTheme.colorScheme.primary
    val song = n.key?.let { vm.byKey[it] }
    var lyrics by rememberSaveable { mutableStateOf(false) }
    val long = Places.long(vm.duration)
    val state = rememberLazyListState()
    val order = rememberQueue(vm, state)
    val about = rememberAbout(song)
    LazyColumn(Modifier.fillMaxWidth().padding(top = top), state, horizontalAlignment = Alignment.CenterHorizontally) {
        item {
            PlayerTop(vm, song, if (close != null) Modifier.statusBarsPadding() else Modifier, close = close)
            when {
                n.video -> Video(vm)
                lyrics && song != null -> Lyrics(vm, song)
                else -> Art(m.art, 280.dp)
            }
            Row(Modifier.padding(EDGE, 20.dp, EDGE, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Line(listOfNotNull(m.artist, about?.views?.takeIf { it >= 0 }?.let(::views)).joinToString(" • "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (song != null) Heart(vm, song, Modifier.offset(x = 12.dp))
            }
            Actions(vm, song, about, lyrics, Modifier.padding(top = 14.dp, bottom = 8.dp)) { lyrics = it }
            SeekLine(vm, Modifier.padding(horizontal = EDGE))
            Row(Modifier.fillMaxWidth().padding(EDGE - 12.dp, 4.dp, EDGE - 12.dp, 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconButton(vm::toggleShuffle) { Icon(Icons.Default.Shuffle, "Shuffle", tint = if (n.shuffle) tint else LocalContentColor.current) }
                IconButton(vm::previous) { Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(36.dp)) }
                if (long) Jump(Icons.Default.Replay, "15", "15 seconds back", vm::back15)
                FilledIconButton(vm::toggle, Modifier.size(64.dp), colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface)) { if (n.loading) CircularProgressIndicator(Modifier.size(32.dp), LocalContentColor.current) else Icon(if (n.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (n.playing) "Pause" else "Play", Modifier.size(38.dp)) }
                if (long) Jump(Icons.Default.Refresh, "30", "30 seconds forward", vm::on30)
                IconButton(vm::next) { Icon(Icons.Default.SkipNext, "Next", Modifier.size(36.dp)) }
                IconButton(vm::cycleRepeat) {
                    Icon(if (n.repeat == Repeat.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat", tint = if (n.repeat == Repeat.OFF) LocalContentColor.current else tint)
                }
            }
            Text("Queue", Modifier.fillMaxWidth().padding(EDGE, 8.dp), style = MaterialTheme.typography.titleMedium)
        }
        items(order.order, key = { it }) { k ->
            val i = k as Int
            val q = n.queue.getOrNull(i) ?: return@items
            Row(Modifier.dragged(order, k).fillMaxWidth().background(MaterialTheme.colorScheme.surface).clickable { vm.jump(i) }.padding(start = EDGE, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Art(q.art, 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Line(q.title, color = if (i == n.index) tint else Color.Unspecified); Line(q.artist, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant) }
                IconButton({ vm.removeFromQueue(i) }) { Icon(Icons.Default.Close, "Remove ${q.title}") }
                Handle(order, k, q.title)
            }
        }
    }
}
