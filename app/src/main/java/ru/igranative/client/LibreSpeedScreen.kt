package ru.igranative.client

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedTestScreen(link: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val historyStore = remember { LibreSpeedHistory(context.applicationContext) }
    var history by remember { mutableStateOf(historyStore.read()) }
    var showHistory by remember { mutableStateOf(false) }
    var clearHistory by remember { mutableStateOf(false) }
    var legacy by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<LibreTarget?>(null) }
    var streams by remember { mutableIntStateOf(8) }
    var highSpeed by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf(LibreProgress()) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    fun stop() { job?.cancel() }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); job?.cancel() }
    }
    BackHandler { stop(); onBack() }
    if (legacy) {
        LegacySpeedTestScreen(link) { legacy = false }
        return
    }
    val measured = state.measurement
    val activeValue = if (running) state.liveMbps else maxOf(measured.down ?: 0.0, measured.up ?: 0.0)
    val displayed by animateFloatAsState(activeValue.toFloat().coerceIn(0f,10000f), tween(240), label = "speed")
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(title = { Text("Тест скорости", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = { stop(); onBack() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад")
                } },
                actions = { IconButton(onClick = { showHistory = true }, enabled = !running) {
                    Icon(Icons.Rounded.History, "История измерений")
                } })
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding()
            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 850.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(measured.server?.label ?: target?.label ?: "Автовыбор сервера",
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        NativeGauge(displayed)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (running && state.phase == SpeedPhase.PING) "—" else
                                if (!running && measured.down == null && measured.up == null) "—" else formatSpeed(displayed.toDouble()),
                                style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.SemiBold)
                            Text("Мбит/с", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(8.dp))
                            Text(state.phase.title, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    if (running) LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        SpeedMetric("Пинг HTTP", measured.latency?.ping, "мс")
                        SpeedMetric("Джиттер", measured.latency?.jitter, "мс")
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp)) {
                        Icon(Icons.Rounded.ArrowDownward, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        SpeedMetric("Загрузка", measured.down, "Мбит/с")
                    }
                }
                Card(Modifier.weight(1f)) {
                    Column(Modifier.padding(16.dp)) {
                        Icon(Icons.Rounded.ArrowUpward, null, tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.height(6.dp))
                        SpeedMetric("Отдача", measured.up, "Мбит/с")
                    }
                }
            }
            if (state.samples.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Скорость в реальном времени", style = MaterialTheme.typography.titleSmall)
                        SpeedGraph(state.samples)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("↓ Загрузка", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            Text("↑ Отдача", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            measured.warnings.forEach { Notice(it, true) }
            if (running) OutlinedButton(onClick = { stop() }, modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
            else Button(onClick = {
                state = LibreProgress(); running = true
                job = scope.launch {
                    try {
                        val value = LibreSpeedTest(streams, highSpeed).run(target) { state = it }
                        historyStore.add(value)
                        history = historyStore.read()
                    } catch (e: CancellationException) {
                        state = state.copy(phase = SpeedPhase.IDLE, liveMbps = 0.0)
                        throw e
                    } catch (_: Exception) {
                        state = state.copy(phase = SpeedPhase.FAILED, measurement = state.measurement.copy(
                            warnings = state.measurement.warnings + "Не удалось выполнить измерение"))
                    } finally { running = false }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(if (state.phase == SpeedPhase.IDLE) "Начать тест" else "Повторить") }
            Text("Сервер", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = target == null, enabled = !running, onClick = { target = null; state = LibreProgress() }, label = { Text("Авто") })
                LibreTarget.entries.forEach { item ->
                    FilterChip(selected = target == item, enabled = !running, onClick = { target = item; state = LibreProgress() },
                        label = { Text(item.name) })
                }
            }
            Text("Параллельные соединения", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4,8,16).forEach { num ->
                    FilterChip(selected = streams == num, enabled = !running, onClick = { streams = num }, label = { Text(num.toString()) })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Тест высокоскоростного канала")
                    Text("До 8 ГиБ тестового трафика", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = highSpeed, enabled = !running, onCheckedChange = { highSpeed = it })
            }
            Text(if (highSpeed) "До 8 ГиБ за тест плюс служебный трафик. Используйте без тарификации по объёму."
                else "До 2 ГиБ за тест плюс служебный трафик. Сервер получает IP соединения и тестовые данные, но не данные договора.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { legacy = true }, enabled = !running) { Text("Другие тесты") }
        }
    }
    if (showHistory) AlertDialog(onDismissRequest = { showHistory = false },
        title = { Text("История измерений") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (history.isEmpty()) Text("Пока нет измерений")
                history.forEach { entry ->
                    Text(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(entry.time)),
                        style = MaterialTheme.typography.labelMedium)
                    Text(LibreTarget.entries.firstOrNull { it.name == entry.server }?.label ?: entry.server)
                    Text("↓ " + formatSpeed(entry.down) + "  ↑ " + formatSpeed(entry.up) + " Мбит/с")
                    Text("Пинг: " + formatSpeed(entry.latency) + " мс · Джиттер: " + formatSpeed(entry.jitter) + " мс",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Закрыть") } },
        dismissButton = { if (history.isNotEmpty()) TextButton(onClick = { clearHistory = true }) { Text("Очистить") } })
    if (clearHistory) AlertDialog(onDismissRequest = { clearHistory = false }, title = { Text("Очистить историю?") },
        confirmButton = { TextButton(onClick = { historyStore.clear(); history = emptyList(); clearHistory = false }) { Text("Очистить") } },
        dismissButton = { TextButton(onClick = { clearHistory = false }) { Text("Отмена") } })
}

@Composable
private fun NativeGauge(speed: Float) {
    val color = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxHeight().aspectRatio(1.05f)) {
        val stroke = 12.dp.toPx()
        val diameter = min(size.width,size.height) - stroke * 2
        val top = Offset((size.width - diameter)/2, (size.height-diameter)/2)
        val scale = log10(1 + speed.coerceAtLeast(0f)) / log10(10001f)
        drawArc(track, 150f, 240f, false, top, Size(diameter,diameter), style = Stroke(stroke, cap=StrokeCap.Round))
        drawArc(color, 150f, 240f * scale.coerceIn(0f,1f), false, top, Size(diameter,diameter), style = Stroke(stroke, cap=StrokeCap.Round))
    }
}
@Composable
private fun SpeedGraph(samples: List<LibreSample>) {
    val down = MaterialTheme.colorScheme.primary
    val up = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(85.dp)) {
        val max = samples.maxOfOrNull { it.mbps }?.coerceAtLeast(1.0) ?: 1.0
        for (i in 0..3) drawLine(grid, Offset(0f, size.height * i / 3), Offset(size.width,size.height*i/3), 1.dp.toPx())
        samples.zipWithNext().forEachIndexed { index, (a,b) ->
            if (a.phase == b.phase) {
                val n = (samples.size-1).coerceAtLeast(1)
                val p1 = Offset(size.width*index/n, size.height*(1-a.mbps/max).toFloat().coerceIn(0f,1f))
                val p2 = Offset(size.width*(index+1)/n, size.height*(1-b.mbps/max).toFloat().coerceIn(0f,1f))
                drawLine(if (a.phase == SpeedPhase.UPLOAD) up else down,p1,p2,strokeWidth=2.dp.toPx(),cap=StrokeCap.Round)
            }
        }
    }
}
@Composable
private fun SpeedMetric(label: String, value: Double?, unit: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(formatSpeed(value), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
        Text(unit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
private fun formatSpeed(value: Double?): String = value?.let { String.format(Locale.getDefault(),"%.1f",it) } ?: "—"
