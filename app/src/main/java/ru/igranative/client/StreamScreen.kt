package ru.igranative.client

import android.net.Uri
import android.view.WindowManager
import android.view.LayoutInflater
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

internal fun isAllowedStream(url: String): Boolean {
    val uri = Uri.parse(url)
    return uri.scheme?.lowercase() in setOf("https", "rtsp") && !uri.host.isNullOrBlank()
}

@Composable
internal fun StreamScreen(camera: Boolean) {
    var url by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var rtspConfirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = LocalNavigationClearance.current),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
            if (active == null) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f/9f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (camera) Icons.Rounded.Videocam else Icons.Rounded.PlayCircle,
                            null, Modifier.size(54.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("Нет активного потока", style = MaterialTheme.typography.titleMedium)
                    }
                }
            } else {
                NativePlayer(active!!, { error = "Не удалось воспроизвести поток. Проверьте адрес и доступ." })
            }
        }
        Text(if (camera) "Подключить камеру" else "Открыть видеопоток",
            style = MaterialTheme.typography.titleLarge)
        Text(if (camera) "Список камер недоступен. Можно открыть видеопоток по ссылке."
        else "Введите ссылку на видеопоток.")
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(),
            label = { Text("Адрес потока") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        if (error != null) Notice(error!!, true)
        Button(onClick = {
            val candidate = url.trim()
            if (!isAllowedStream(candidate)) error = "Укажите корректный HTTPS или RTSP URL."
            else if (Uri.parse(candidate).scheme.equals("rtsp", ignoreCase = true)) rtspConfirm = true
            else { error = null; active = candidate }
        }, enabled = url.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Воспроизвести")
        }
        if (active != null) OutlinedButton(onClick = { active = null; error = null },
            modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
    }
    if (rtspConfirm) AlertDialog(
        onDismissRequest = { rtspConfirm = false },
        title = { Text("RTSP-поток") },
        text = { Text("RTSP может передавать медиаданные без шифрования. Используйте только свою доверенную сеть.") },
        confirmButton = { TextButton(onClick = {
            rtspConfirm = false; error = null; active = url.trim()
        }) { Text("Продолжить") } },
        dismissButton = { TextButton(onClick = { rtspConfirm = false }) { Text("Отмена") } }
    )
}

private enum class DecoderMode(val title: String) {
    AUTO("Авто"), COMPAT("Совместимый"), SOFTWARE("Программный");
    fun next(): DecoderMode? = when (this) { AUTO -> COMPAT; COMPAT -> SOFTWARE; SOFTWARE -> null }
}

@OptIn(UnstableApi::class)
private fun rendererFactory(context: android.content.Context, mode: DecoderMode): DefaultRenderersFactory {
    val factory = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
    if (mode != DecoderMode.AUTO) factory.forceDisableMediaCodecAsynchronousQueueing()
    if (mode == DecoderMode.SOFTWARE) factory.setMediaCodecSelector(
        MediaCodecSelector { mime, secure, tunnel ->
            val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
            if (mime.startsWith("video/")) decoders.filter { it.softwareOnly } else decoders
        }
    )
    return factory
}

@OptIn(UnstableApi::class)
@Composable
internal fun NativePlayer(uri: String, onError: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latestError by rememberUpdatedState(onError)
    val decoderPrefs = remember { context.getSharedPreferences("video_decoder", android.content.Context.MODE_PRIVATE) }
    var decoderMode by remember(uri) {
        mutableStateOf(runCatching { DecoderMode.valueOf(decoderPrefs.getString("mode", "AUTO") ?: "AUTO") }
            .getOrDefault(DecoderMode.AUTO))
    }
    val chosenMode = decoderMode
    val player = remember(uri, chosenMode) {
        ExoPlayer.Builder(context, rendererFactory(context, chosenMode)).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
        }
    }
    var playbackState by remember(player) { mutableIntStateOf(Player.STATE_IDLE) }
    var firstFrame by remember(player) { mutableStateOf(false) }
    var diagnostic by remember(player) { mutableStateOf<String?>(null) }
    var codecName by remember(player) { mutableStateOf<String?>(null) }
    var recoveredLiveWindow by remember(player) { mutableStateOf(false) }
    fun retry() {
        diagnostic = null; firstFrame = false
        player.seekToDefaultPosition()
        player.prepare()
        player.playWhenReady = true
    }
    DisposableEffect(player, owner) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { playbackState = state }
            override fun onRenderedFirstFrame() {
                firstFrame = true
                if (diagnostic == "STATE_READY · нет первого видеокадра") diagnostic = null
                // Keep a working decoder mode for the next channel on this device.
                decoderPrefs.edit().putString("mode", chosenMode.name).apply()
            }
            override fun onPlayerError(error: PlaybackException) {
                val decoderFailure = error.errorCode in setOf(
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                )
                val fallback = chosenMode.next()
                if (decoderFailure && fallback != null) {
                    decoderMode = fallback
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && !recoveredLiveWindow) {
                    recoveredLiveWindow = true
                    retry()
                    return
                }
                val http = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
                diagnostic = buildString {
                    append(error.errorCodeName); append(" ("); append(error.errorCode); append(")")
                    if (http != null) { append(" · HTTP "); append(http.responseCode) }
                    else error.cause?.let { append(" · "); append(it.javaClass.simpleName) }
                    append("\nДекодер: "); append(chosenMode.title)
                    codecName?.let { append(" · "); append(it) }
                }
                latestError()
            }
        }
        var resume = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                resume = player.playWhenReady
                player.pause()
            } else if (event == Lifecycle.Event.ON_START && resume) {
                player.play()
                resume = false
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long
            ) { codecName = decoderName }
        }
        player.addAnalyticsListener(analytics)
        player.addListener(listener)
        owner.lifecycle.addObserver(observer)
        player.prepare()
        player.playWhenReady = true
        onDispose {
            owner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            player.release()
        }
    }
    LaunchedEffect(playbackState, firstFrame, diagnostic) {
        if (playbackState == Player.STATE_READY && !firstFrame && diagnostic == null) {
            delay(10_000)
            if (!firstFrame && diagnostic == null)
                diagnostic = "STATE_READY · нет первого видеокадра"
        }
    }
    var fullscreen by rememberSaveable(uri) { mutableStateOf(false) }
    if (fullscreen) {
        Dialog(onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, securePolicy = SecureFlagPolicy.Inherit)) {
            val view = LocalView.current
            val window = (view.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (window != null) {
                    WindowCompat.setDecorFitsSystemWindows(window, false)
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                }
                onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                PlayerSurface(player, Modifier.fillMaxSize())
                PlaybackStatus(playbackState, firstFrame, diagnostic, { recoveredLiveWindow = false; retry() }, Modifier.align(Alignment.Center))
                DecoderPicker(chosenMode, { decoderMode = it }, Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp))
                PlayerFullscreenButton(true, { fullscreen = false }, Modifier.align(Alignment.TopEnd)
                    .statusBarsPadding().padding(12.dp))
            }
        }
        // Keep inline layout stable while the same player is attached to fullscreen.
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black))
    } else {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
            PlayerSurface(player, Modifier.fillMaxSize())
            PlaybackStatus(playbackState, firstFrame, diagnostic, { recoveredLiveWindow = false; retry() }, Modifier.align(Alignment.Center))
            DecoderPicker(chosenMode, { decoderMode = it }, Modifier.align(Alignment.TopStart).padding(8.dp))
            PlayerFullscreenButton(false, { fullscreen = true }, Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerSurface(player: ExoPlayer, modifier: Modifier) {
    AndroidView(factory = { context ->
        (LayoutInflater.from(context).inflate(R.layout.native_player_view, null, false) as PlayerView).apply {
            useController = true; keepScreenOn = true
        }
    },
        update = { it.player = player }, onRelease = { it.player = null }, modifier = modifier)
}

@Composable
private fun PlaybackStatus(state: Int, firstFrame: Boolean, diagnostic: String?, retry: () -> Unit, modifier: Modifier) {
    if (diagnostic == null && firstFrame && state != Player.STATE_BUFFERING) return
    Surface(modifier.padding(12.dp), color = Color.Black.copy(alpha = .80f), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (diagnostic != null) {
                Text("Не удалось воспроизвести видео", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text("Проверьте подключение и повторите попытку.", color = Color.White, style = MaterialTheme.typography.bodySmall)
                if (BuildConfig.DEBUG) Text(diagnostic, color = Color.White, style = MaterialTheme.typography.bodySmall)
                Button(onClick = retry) { Text("Повторить") }
            } else {
                if (state != Player.STATE_ENDED) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White)
                Text(when (state) {
                    Player.STATE_BUFFERING -> "Буферизация…"
                    Player.STATE_READY -> "Ожидаем первый кадр…"
                    Player.STATE_ENDED -> "Поток закончился"
                    else -> "Подключение к каналу…"
                }, color = Color.White)
                if (state == Player.STATE_ENDED) Button(onClick = retry) { Text("Обновить поток") }
            }
        }
    }
}

@Composable
private fun DecoderPicker(mode: DecoderMode, onSelect: (DecoderMode) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(shape = RoundedCornerShape(14.dp), color = Color.Black.copy(alpha = .64f)) {
            TextButton(onClick = { open = true }) { Text(mode.title, color = Color.White) }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DecoderMode.entries.forEach { option ->
                DropdownMenuItem(text = { Text(option.title) }, onClick = {
                    open = false
                    onSelect(option)
                })
            }
        }
    }
}

@Composable
private fun PlayerFullscreenButton(fullscreen: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = .64f)) {
        IconButton(onClick = onClick) {
            Icon(if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                if (fullscreen) "Выйти из полноэкранного режима" else "На весь экран", tint = Color.White)
        }
    }
}
