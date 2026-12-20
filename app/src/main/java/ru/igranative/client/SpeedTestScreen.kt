package ru.igranative.client

import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LegacySpeedTestScreen(link: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    var nativeTests by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    if (nativeTests) {
        NativeSpeedTestScreen(link) { nativeTests = false }
        return
    }
    BackHandler(onBack = onBack)
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(title = { Text("Тест скорости", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад")
                } })
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding()
            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Speed, null, Modifier.size(56.dp))
                    Text("Яндекс Интернетометр", style = MaterialTheme.typography.headlineSmall)
                    Text("Проверка входящей и исходящей скорости на официальном сайте",
                        style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = {
                        error = try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://yandex.ru/internet/"))
                                .addCategory(Intent.CATEGORY_BROWSABLE))
                            false
                        } catch (_: Exception) { true }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.OpenInNew, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Открыть Интернетометр")
                    }
                }
            }
            if (error) Notice("Не удалось открыть браузер. Откройте yandex.ru/internet/ вручную.", true)
            Text("Официальный тест открывается в браузере. Данные договора не передаются.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { nativeTests = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Другие серверы")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NativeSpeedTestScreen(link: String?, onBack: () -> Unit) {
    var server by remember { mutableStateOf(SpeedServer.CLOUDFLARE) }
    val endpoint = remember(link, server) {
        if (server == SpeedServer.CLOUDFLARE) "https://speed.cloudflare.com/".toHttpUrl()
        else speedTestOrigin(link ?: "https://itv.g-service.ru:8090")
    }
    val test = remember(endpoint, server) { endpoint?.let { NativeSpeedTest(it, server) } }
    val scope = rememberCoroutineScope()
    var job by remember(test) { mutableStateOf<Job?>(null) }
    var running by remember(test) { mutableStateOf(false) }
    var phase by remember(test) { mutableStateOf(SpeedPhase.IDLE) }
    var result by remember(test) { mutableStateOf(SpeedResult()) }
    var error by remember(test) { mutableStateOf<String?>(null) }
    val owner = LocalLifecycleOwner.current
    fun stop() { job?.cancel(); if (phase != SpeedPhase.COMPLETE) phase = SpeedPhase.IDLE }
    BackHandler { stop(); onBack() }
    DisposableEffect(owner, test) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); job?.cancel() }
    }
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(title = { Text("Тест скорости", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = { stop(); onBack() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад")
                } })
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding()
            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpeedServer.entries.forEach { option ->
                    FilterChip(selected = server == option, enabled = !running,
                        onClick = { server = option },
                        label = { Text(if (option == SpeedServer.CLOUDFLARE) "Cloudflare" else "Игра-Сервис") })
                }
            }
            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Speed, null, Modifier.size(56.dp))
                    Text(server.title, style = MaterialTheme.typography.titleMedium)
                    Text(phase.title, style = MaterialTheme.typography.headlineSmall)
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (server == SpeedServer.CLOUDFLARE) "Измерение до узла Cloudflare" else
                        "Измерение до сервера провайдера", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeedTile(Modifier.weight(1f), Icons.Rounded.ArrowDownward, "Загрузка", result.download, "Мбит/с")
                SpeedTile(Modifier.weight(1f), Icons.Rounded.ArrowUpward, "Отдача", result.upload, "Мбит/с")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeedTile(Modifier.weight(1f), Icons.Rounded.Timer, if (server == SpeedServer.CLOUDFLARE) "Задержка HTTP" else "Пинг", result.latency?.ping, "мс")
                SpeedTile(Modifier.weight(1f), Icons.Rounded.Timeline, "Джиттер", result.latency?.jitter, "мс")
            }
            if (test == null) Notice("Сервер измерений этого договора пока не поддерживается.", true)
            result.warnings.forEach { Notice(it, true) }
            error?.let { Notice(it, true) }
            if (running) OutlinedButton(onClick = { stop() }, modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
            else Button(onClick = {
                val runner = test ?: return@Button
                result = SpeedResult(); error = null; running = true
                job = scope.launch {
                    try {
                        runner.run { next, values -> phase = next; result = values }
                    } catch (_: TimeoutCancellationException) {
                        error = "Сервер не ответил вовремя"; phase = SpeedPhase.IDLE
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Не удалось завершить измерение. Проверьте сеть и повторите."; phase = SpeedPhase.IDLE }
                    finally { running = false }
                }
            }, enabled = test != null, modifier = Modifier.fillMaxWidth()) {
                Text(if (phase == SpeedPhase.COMPLETE) "Повторить измерение" else "Начать тест")
            }
            Text(if (server == SpeedServer.CLOUDFLARE)
                "До 384 МиБ тестового трафика. Cloudflare получает IP соединения и тестовые данные, но не данные договора."
                else "До 384 МиБ трафика за тест. Скорость до других сайтов может отличаться.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpeedTile(modifier: Modifier, icon: ImageVector, label: String, value: Double?, unit: String) {
    Card(modifier, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(value?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—",
                style = MaterialTheme.typography.headlineMedium)
            Text(unit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
