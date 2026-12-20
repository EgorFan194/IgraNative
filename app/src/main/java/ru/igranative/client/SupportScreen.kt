package ru.igranative.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SupportScreen(session: Session, onReauth: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val chat = remember(session, scope, context) { SupportChat(session, scope, context) }
    val state = chat.state
    val owner = LocalLifecycleOwner.current
    var chatName by remember(session) { mutableStateOf("") }
    var draft by remember(session) { mutableStateOf("") }
    var awaiting by remember(session) { mutableStateOf(false) }
    val list = rememberLazyListState()
    BackHandler(onBack = onBack)

    DisposableEffect(chat, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> chat.connect()
                Lifecycle.Event.ON_STOP -> chat.disconnect()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); chat.disconnect() }
    }

    LaunchedEffect(awaiting, state.sending, state.sendError) {
        if (awaiting && !state.sending) {
            if (state.sendError == null) draft = ""
            awaiting = false
        }
    }
    val lastId = state.messages.lastOrNull()?.id
    LaunchedEffect(lastId) {
        if (lastId != null) {
            kotlinx.coroutines.yield()
            val index = list.layoutInfo.totalItemsCount - 1
            if (index >= 0) list.scrollToItem(index)
        }
    }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Техподдержка", fontWeight = FontWeight.SemiBold)
                        Text("Договор: " + session.account, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") } },
                actions = {
                    IconButton(onClick = { if (state.connected) chat.loadHistory() else chat.connect() },
                        enabled = !state.connecting && !state.loading && !state.sending) {
                        Icon(Icons.Rounded.Refresh, "Обновить")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().navigationBarsPadding()
            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 850.dp).fillMaxWidth()
            .padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(when {
                        state.connecting -> if (state.needsName) "Сохранение имени…" else "Подключение…"
                        state.needsName -> "Как к вам обращаться?"
                        state.connected -> "Связь с техподдержкой установлена"
                        else -> "Нет соединения"
                    }, style = MaterialTheme.typography.labelLarge,
                        color = if (state.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (state.connecting || state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (!state.historyReady && state.messages.isNotEmpty())
                        Text("Сохранённые в памяти сообщения", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.connected && !state.loading && state.error != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { chat.loadHistory() }, enabled = !state.sending) { Text("Повторить") }
                            TextButton(onClick = chat::connect, enabled = !state.sending) { Text("Переподключиться") }
                        }
                    }
                    if (state.needsName) {
                        Text("Укажите имя, которое увидит оператор техподдержки.",
                            style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(chatName, { if (it.length <= 80) chatName = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("Ваше имя") },
                            singleLine = true, enabled = !state.connecting)
                        Button(onClick = { chat.saveName(chatName) }, modifier = Modifier.fillMaxWidth(),
                            enabled = !state.connecting && validChatName(chatName)) { Text("Сохранить и подключиться") }
                    } else if (!state.connected && !state.connecting) {
                        if (BuildConfig.DEBUG) {
                            state.cabinetKeyStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            state.pushRegistration?.let { Text(it.label, style = MaterialTheme.typography.bodySmall) }
                        }
                        TextButton(onClick = chat::connect) { Text("Переподключиться") }
                        if (state.error?.contains("вход", ignoreCase = true) == true)
                            OutlinedButton(onClick = onReauth, modifier = Modifier.fillMaxWidth()) { Text("Войти в аккаунт заново") }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (state.messages.isEmpty() && state.historyReady && !state.loading) {
                    Column(Modifier.align(Alignment.Center).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Напишите в техподдержку", style = MaterialTheme.typography.titleLarge)
                        Text("Опишите проблему. Оператор ответит в этом чате.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else LazyColumn(state = list, modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    if (state.hasMore) item(key = "older") {
                        TextButton(onClick = { chat.loadHistory(older = true) }, enabled = state.connected && state.historyReady && !state.loading && !state.sending,
                            modifier = Modifier.fillMaxWidth()) { Text("Загрузить более ранние сообщения") }
                    }
                    items(state.messages, key = { "msg:" + it.id }) { message ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.own) Arrangement.End else Arrangement.Start) {
                            Surface(color = if (message.own) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(.83f).widthIn(max = 520.dp)) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (!message.own) Text(message.name ?: "Техподдержка", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary)
                                    SelectionContainer {
                                        Text(message.text, style = MaterialTheme.typography.bodyLarge)
                                    }
                                    val metadata = listOfNotNull(message.time?.let(::supportDate),
                                        if (message.own) (if (message.delivered) "Доставлено" else "Отправлено") else null)
                                    if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            state.sendError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(draft, { if (it.length <= 4000) draft = it }, Modifier.weight(1f),
                    shape = RoundedCornerShape(24.dp), placeholder = { Text("Сообщение") },
                    maxLines = 5, enabled = !state.sending)
                FilledIconButton(onClick = {
                    if (chat.send(draft)) awaiting = true
                }, enabled = state.connected && state.historyReady && !state.sending && !state.loading && draft.isNotBlank(),
                    modifier = Modifier.size(52.dp)) {
                    if (state.sending) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else Icon(Icons.AutoMirrored.Rounded.Send, "Отправить")
                }
            }
        }
    }
}

private fun supportDate(value: String): String {
    val number = value.toLongOrNull() ?: return value
    val millis = if (number in 1_000_000_000L..9_999_999_999L) number * 1000
        else if (number in 1_000_000_000_000L..9_999_999_999_999L) number else return value
    return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))
}
