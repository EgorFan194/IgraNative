package ru.igranative.client

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun IptvScreen(data: ClientState, catalogBackdrop: Modifier = Modifier, onCatalogVisible: (Boolean) -> Unit = {}, refresh: () -> Unit) {
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<TvChannel?>(null) }
    var manual by remember { mutableStateOf(false) }
    LaunchedEffect(manual) { onCatalogVisible(!manual) }
    if (manual) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { manual = false }) { Text("К списку телеканалов") }
            StreamScreen(false)
        }
        return
    }
    val list = remember(data.channels, search) {
        data.channels.filter { it.name.contains(search.trim(), true) || it.number.contains(search.trim()) }
    }
    fun play(channel: TvChannel) {
        val url = channel.stream ?: return
        if (providerStreamAllowed(url)) selected = channel
    }
    val clearance = LocalNavigationClearance.current
    val playerPanel = remember {
        movableContentOf<Modifier> { panelModifier ->
            Column(panelModifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (selected != null) {
            val channel = selected!!
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                key(channel.id) { NativePlayer(channel.stream!!, {}) }
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(channel.name, fontWeight = FontWeight.SemiBold)
                        channel.program?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis) }
                    }
                    IconButton(onClick = { selected = null }) {
                        Icon(Icons.Rounded.Close, "Закрыть плеер")
                    }
                }
            }
        }
                if (selected == null) Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.Tv, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                            Text("Выберите телеканал")
                        }
                    }
                }
            }
        }
    }
    val catalog: @Composable (Modifier) -> Unit = { pane ->
        Column(pane.then(catalogBackdrop), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("IPTV", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(if (data.channels.isEmpty()) "Телеканалы провайдера" else "${data.channels.size} каналов",
                    style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = refresh, enabled = !data.tvBusy && data.session != null) {
                Icon(Icons.Rounded.Refresh, "Обновить телеканалы")
            }
            IconButton(onClick = { selected = null; manual = true }) {
                Icon(Icons.Rounded.Link, "Открыть свой видеопоток")
            }
        }
        if (data.tvBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        data.tvError?.let { Notice(it, true) }
        if (data.preview) Text("Войдите в аккаунт для получения каталога IPTV.")
        else if (!data.tvBusy && data.channels.isEmpty()) OutlinedButton(onClick = refresh) { Text("Загрузить каналы") }
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(),
            placeholder = { Text("Найти канал") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            singleLine = true, shape = RoundedCornerShape(24.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = clearance + 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(list, key = { it.id }) { channel ->
                Card(onClick = { play(channel) }, enabled = channel.stream != null,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = if (selected?.id == channel.id)
                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                Text(channel.number.ifBlank { "ТВ" }, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(channel.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(channel.program ?: "Нет телепрограммы", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val range = tvTime(channel.start, channel.end)
                            if (range != null) Text(range, style = MaterialTheme.typography.labelSmall)
                        }
                        Icon(if (channel.stream != null) Icons.Rounded.PlayArrow else Icons.Rounded.Tv, null)
                    }
                }
            }
            if (list.isEmpty() && data.channels.isNotEmpty()) item { Text("Каналы не найдены") }
        }
    }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (maxWidth >= 760.dp || (maxWidth >= 560.dp && maxHeight < 420.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                playerPanel(Modifier.weight(1.35f).padding(top = 12.dp, bottom = clearance))
                catalog(Modifier.weight(1f).fillMaxHeight().padding(top = 12.dp))
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (selected != null) playerPanel(Modifier.fillMaxWidth())
                catalog(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }

}

private fun tvTime(start: Long?, end: Long?): String? {
    if (start == null || end == null || start !in 0..4102444800L || end !in start..4102444800L) return null
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return "${formatter.format(Date(start * 1000))} – ${formatter.format(Date(end * 1000))}"
}
