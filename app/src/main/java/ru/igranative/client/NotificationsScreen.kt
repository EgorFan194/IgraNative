package ru.igranative.client

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotificationsScreen(session: Session?, initialCount: Int?, onCount: (Int) -> Unit, onBack: () -> Unit) {
    val repo = remember(session) { session?.let { BillingRepository(it) } }
    val scope = rememberCoroutineScope()
    val notifyCount by rememberUpdatedState(onCount)
    var page by remember(session) { mutableStateOf<NotificationPage?>(null) }
    var busy by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    var unreadOnly by remember(session) { mutableStateOf(false) }

    fun load() {
        val repository = repo ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repository.notifications() }
                page = result
                notifyCount(result.unreadCount)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось загрузить уведомления. Повторите попытку." }
            finally { busy = false }
        }
    }

    fun mark(ids: Set<String>) {
        val repository = repo ?: return
        if (busy || ids.isEmpty()) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repository.markNotificationsRead(ids) }
                page = result
                notifyCount(result.unreadCount)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Не удалось подтвердить отметку. Обновите список перед повтором." }
            finally { busy = false }
        }
    }

    LaunchedEffect(repo) { load() }
    BackHandler(onBack = onBack)

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Уведомления", fontWeight = FontWeight.SemiBold)
                        if (session != null) Text("Договор: " + session.account,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") } },
                actions = {
                    IconButton(onClick = { load() }, enabled = repo != null && !busy) {
                        Icon(Icons.Rounded.Refresh, "Обновить")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = 850.dp).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (session == null) {
                Text("Войдите в аккаунт, чтобы получить уведомления.", Modifier.padding(vertical = 20.dp))
            } else {
                val unseen = page?.items.orEmpty().filter { it.unread }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Новых: " + (page?.unreadCount ?: initialCount ?: "—"),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { mark(unseen.map { it.id }.toSet()) },
                        enabled = unseen.isNotEmpty() && !busy && error == null) {
                        Text("Отметить все")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !unreadOnly, onClick = { unreadOnly = false }, label = { Text("Все") })
                    FilterChip(selected = unreadOnly, onClick = { unreadOnly = true }, label = { Text("Новые") })
                }
                if ((page?.unreadCount ?: 0) > unseen.size) {
                    Text("Отметить можно уведомления из загруженного списка.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Notice(if (page == null) it else "$it Показаны предыдущие данные.", true) }
                val visibleItems = page?.items.orEmpty().filter { !unreadOnly || it.unread }
                if (page != null && visibleItems.isEmpty() && !busy && error == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(if (unreadOnly) "Нет новых уведомлений" else "Уведомлений нет",
                            style = MaterialTheme.typography.bodyLarge)
                    }
                } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(visibleItems, key = { it.id }) { item ->
                        Card(shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = if (item.unread)
                                MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Rounded.Notifications, null, tint = if (item.unread)
                                        MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary)
                                    Text(item.category.ifBlank { "Уведомление" }, Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelLarge)
                                    if (item.unread) Text("Новое", style = MaterialTheme.typography.labelMedium)
                                }
                                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodyMedium)
                                if (item.date.isNotBlank()) Text(item.date, style = MaterialTheme.typography.labelSmall,
                                    color = if (item.unread) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                                if (item.unread) TextButton(onClick = { mark(setOf(item.id)) },
                                    enabled = !busy && error == null) { Text("Отметить прочитанным") }
                            }
                        }
                    }
                }
            }
        }
    }
}
