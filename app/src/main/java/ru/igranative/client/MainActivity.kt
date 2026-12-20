package ru.igranative.client

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val model: ClientModel = viewModel()
            val mode by model.theme.collectAsState()
            val appearance by model.appearance.collectAsState()
            val screenshots by model.screenshots.collectAsState()
            SideEffect {
                if (screenshots) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                else window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
            IgraTheme(mode, appearance) { IgraApp(model, mode, screenshots, appearance) }
        }
    }
}

private val Dark = darkColorScheme(
    primary = Color(0xFFA6E5B9), onPrimary = Color(0xFF073923),
    primaryContainer = Color(0xFF204F37), onPrimaryContainer = Color(0xFFC1F7D1),
    secondary = Color(0xFFB7CCB9), secondaryContainer = Color(0xFF344A3B),
    tertiary = Color(0xFFACCBD8), background = Color(0xFF101512),
    surface = Color(0xFF101512), surfaceVariant = Color(0xFF3F4942),
    surfaceContainerLow = Color(0xFF191F1B), surfaceContainer = Color(0xFF1D251F),
    surfaceContainerHigh = Color(0xFF27312A), onSurface = Color(0xFFE1E9E1),
    onSurfaceVariant = Color(0xFFBBC8BD), outline = Color(0xFF89968B)
)
private val Light = lightColorScheme(primary = Color(0xFF236B47),
    primaryContainer = Color(0xFFBEEED0), onPrimaryContainer = Color(0xFF062C18),
    background = Color(0xFFF6FBF6), surface = Color(0xFFF6FBF6))

@Composable
private fun IgraTheme(mode: ThemeMode, appearance: AppearanceSettings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val isDark = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && isSystemInDarkTheme())
    val colors = if (mode == ThemeMode.SYSTEM && Build.VERSION.SDK_INT >= 31) {
        if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (isDark) Dark else Light
    CompositionLocalProvider(LocalAppearance provides appearance, LocalDarkAppearance provides isDark,
        LocalDefaultColorScheme provides colors) {
        MaterialTheme(colorScheme = applyPalette(colors, appearance.palette(isDark)), content = content)
    }
}

internal enum class Tab(val title: String, val icon: ImageVector) {
    HOME("Главная", Icons.Rounded.Home), TV("ТВ", Icons.Rounded.Tv),
    CAMERAS("Камеры", Icons.Rounded.Videocam), DOOR("Домофон", Icons.Rounded.DoorFront),
    SETTINGS("Профиль", Icons.Rounded.Person)
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IgraApp(model: ClientModel, mode: ThemeMode, screenshots: Boolean, appearance: AppearanceSettings) {
    val data = model.state
    var tab by remember(data.session, data.preview) { mutableStateOf(Tab.HOME) }
    var alerts by remember(data.session, data.preview) { mutableStateOf(false) }
    var supportOpen by remember(data.session?.account) { mutableStateOf(false) }
    var speedOpen by remember(data.session) { mutableStateOf(false) }
    var accountsOpen by remember { mutableStateOf(false) }
    var reauthAccount by remember { mutableStateOf<String?>(null) }
    val openAccounts: () -> Unit = { model.clearAccountError(); reauthAccount = null; accountsOpen = true }
    if (data.loadingSession) {
        Surface(Modifier.fillMaxSize()) { Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        return
    }
    if (accountsOpen) AccountsDialog(model, reauthAccount) { accountsOpen = false; reauthAccount = null }
    if (data.session == null && !data.preview) {
        LoginScreen(data.copy(busy = data.busy || model.accountBusy, error = model.accountError ?: data.error),
            model::login, model::register, model::preview, model.profiles.isNotEmpty(), openAccounts)
        return
    }

    LaunchedEffect(data.session) { if (data.session != null) model.loadSubscriber() }
    LaunchedEffect(tab, data.session) {
        if (tab == Tab.TV) model.loadTv()
        if (tab == Tab.SETTINGS && data.subscriber == null && data.subscriberError == null) model.loadSubscriber()
    }

    if (speedOpen) {
        SpeedTestScreen(data.status?.speedTestLink) { speedOpen = false }
        return
    }
    val supportSession = data.session
    if (supportOpen && supportSession != null) {
        SupportScreen(supportSession, onReauth = {
            model.clearAccountError(); reauthAccount = supportSession.account; accountsOpen = true
        }) { supportOpen = false; model.refresh() }
        return
    }

    if (alerts) {
        NotificationsScreen(data.session, data.counters?.notifications, onCount = { count ->
            model.updateNotificationCount(data.session, count)
        }, onBack = { alerts = false; model.refresh() })
        return
    }

    val backdrop = rememberGraphicsLayer()
    var sourceOrigin by remember(tab) { mutableStateOf(Offset.Zero) }
    var catalogVisible by remember(tab) { mutableStateOf(true) }
    // Never record an AndroidView video surface into the Glass display list.
    val capture = if (Build.VERSION.SDK_INT >= 31) Modifier.onGloballyPositioned {
        sourceOrigin = it.positionInRoot()
    }.drawWithContent {
        backdrop.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop)
    } else Modifier
    val isVideoTab = tab == Tab.TV || tab == Tab.CAMERAS
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.fillMaxSize().then(if (isVideoTab) Modifier else capture),
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                title = { Text(if (tab == Tab.HOME) "Игра Native" else tab.title, fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = openAccounts, enabled = !model.accountBusy) {
                        Icon(Icons.Rounded.AccountCircle, "Мои аккаунты")
                    }
                    if (data.session != null) IconButton(onClick = { supportOpen = true }) {
                        BadgedBox(badge = {
                            val count = data.counters?.messages ?: 0
                            if (count > 0) Badge { Text(count.toString()) }
                        }) { Icon(Icons.Rounded.SupportAgent, "Техподдержка") }
                    }
                    IconButton(onClick = { alerts = true }) {
                        BadgedBox(badge = {
                            val count = data.counters?.notifications ?: 0
                            if (count > 0) Badge { Text(count.toString()) }
                        }) { Icon(Icons.Rounded.Notifications, "Уведомления") }
                    }
                    if (!data.preview && (tab == Tab.HOME || tab == Tab.SETTINGS))
                        IconButton(onClick = {
                            if (tab == Tab.HOME) model.refresh()
                            model.loadSubscriber(force = true)
                        }, enabled = !data.subscriberBusy && (tab == Tab.SETTINGS || !data.busy)) {
                            Icon(Icons.Rounded.Refresh, "Обновить")
                        }
                })
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (data.preview) Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Text("Режим просмотра · без подключения к аккаунту", Modifier.fillMaxWidth().padding(12.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
            if (data.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (data.error != null) Notice(data.error, error = true)
            val clearance = 88.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            CompositionLocalProvider(LocalNavigationClearance provides clearance) {
            key(data.session, data.preview) {
            when (tab) {
                Tab.HOME -> HomeScreen(data, { tab = it }, { alerts = true }, { supportOpen = true }, { speedOpen = true }, model::refreshAfterPayment)
                Tab.TV -> IptvScreen(data, catalogBackdrop = capture, onCatalogVisible = { catalogVisible = it }) { model.loadTv(force = true) }
                Tab.CAMERAS -> StreamScreen(true)
                Tab.DOOR -> DoorScreen(data)
                Tab.SETTINGS -> ProfileScreen(data, mode, model::setTheme, model::logout, screenshots, model::setScreenshots, { model.loadSubscriber(force = true) }, appearance, model::setAppearance, model.profiles.size, openAccounts, model.accountBusy, model.accountError)
            }
            }
            }
        }
    }
    GlassNavigation(tab, if (tab == Tab.CAMERAS || (tab == Tab.TV && !catalogVisible)) null else backdrop, sourceOrigin, { tab = it }, Modifier.align(Alignment.BottomCenter))
    }

}

@Composable
private fun LoginScreen(state: ClientState, onLogin: (String, String, Boolean) -> Unit, onRegister: (String, String) -> Unit, onPreview: () -> Unit, hasProfiles: Boolean, onAccounts: () -> Unit) {
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var rememberSession by remember { mutableStateOf(true) }
    var register by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    LaunchedEffect(state.registrationSent) {
        if (state.registrationSent) { register = false; phone = "" }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(76.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Wifi, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Text("Игра Native", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                Text("Войдите в личный кабинет", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (hasProfiles) OutlinedButton(onClick = onAccounts, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AccountCircle, null); Spacer(Modifier.width(8.dp)); Text("Сохранённые аккаунты")
                }
                OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(),
                    label = { Text("Номер договора") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Person, null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), enabled = !state.busy)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
                    label = { Text("Пароль") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                if (show) "Скрыть пароль" else "Показать пароль")
                        }
                    }, enabled = !state.busy)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(rememberSession, { rememberSession = it }, enabled = !state.busy)
                    Text("Запомнить вход")
                }
                if (state.error != null) Notice(state.error, true)
                Button(onClick = {
                    onLogin(account, password, rememberSession)
                    password = ""
                }, enabled = account.isNotBlank() && password.isNotBlank() && !state.busy,
                    modifier = Modifier.fillMaxWidth().height(54.dp)) {
                    if (state.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Text("Войти", style = MaterialTheme.typography.titleMedium)
                }
                if (state.registrationSent) Notice("Запрос регистрации принят. Введите полученный пароль.")
                TextButton(onClick = { register = true }, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Получить пароль по SMS") }
                OutlinedButton(onClick = onPreview, enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Открыть режим просмотра") }
            }
        }
    }
    if (register) AlertDialog(
        onDismissRequest = { if (!state.busy) register = false },
        title = { Text("Регистрация") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Введите номер своего договора и привязанный к нему телефон.")
                OutlinedTextField(account, { account = it }, label = { Text("Номер договора") },
                    singleLine = true, enabled = !state.busy)
                OutlinedTextField(phone, { phone = it }, label = { Text("Телефон") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true, enabled = !state.busy)
                if (state.error != null) Notice(state.error, true)
            }
        },
        confirmButton = { TextButton(onClick = { onRegister(account, phone) },
            enabled = !state.busy && account.isNotBlank() && phone.filter(Char::isDigit).length >= 10) {
            Text("Отправить SMS")
        } },
        dismissButton = { TextButton(onClick = { register = false }, enabled = !state.busy) { Text("Отмена") } }
    )
}

@Composable
private fun HomeScreen(data: ClientState, onTab: (Tab) -> Unit, onAlerts: () -> Unit, onSupport: () -> Unit, onSpeed: () -> Unit, onRefreshAfterPayment: () -> Unit) {
    val customer = data.customer
    var showPayments by remember { mutableStateOf(false) }
    var showAllTariffs by remember { mutableStateOf(false) }
    var billingMode by remember { mutableStateOf<Boolean?>(null) }
    val clearance = LocalNavigationClearance.current
    val summary: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Личный кабинет", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                val displayName = data.subscriber?.fullName?.takeIf { it.isNotBlank() }
                    ?: data.session?.name?.takeIf { it.isNotBlank() }
                displayName?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Text("Договор: ${data.session?.account ?: "—"}", style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .2f))
                Text("Баланс", style = MaterialTheme.typography.labelLarge)
                Text(rubles(customer?.balance), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Medium)
                if (customer != null) {
                    customer.monthly?.let { Text("Абонентская плата: " + rubles(it), style = MaterialTheme.typography.bodyMedium) }
                    customer.debt?.let { Text("Задолженность: " + rubles(it), style = MaterialTheme.typography.bodyMedium) }
                    customer.recommended?.let { Text("Рекомендуемый платёж: " + rubles(it), style = MaterialTheme.typography.bodySmall) }
                }
                if (data.customerError != null) Text(
                    if (customer == null) data.customerError else "Не удалось обновить баланс · предыдущие данные",
                    style = MaterialTheme.typography.bodySmall)
                else if (customer == null) Text(if (data.busy) "Загрузка…" else "Нет данных", style = MaterialTheme.typography.bodySmall)
                if (data.session != null) Button(onClick = { billingMode = false }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Payment, null); Spacer(Modifier.width(8.dp)); Text("Пополнить")
                }
            }
        }
        Text("Услуги", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ServiceCard(Modifier.weight(1f), Icons.Rounded.Tv, "Телевидение", "Телеканалы") { onTab(Tab.TV) }
            ServiceCard(Modifier.weight(1f), Icons.Rounded.Videocam, "Камеры", "Видеопотоки") { onTab(Tab.CAMERAS) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ServiceCard(Modifier.weight(1f), Icons.Rounded.DoorFront, "Домофон", when(data.status?.doorEnabled) {
                true -> "Подключён"; false -> "Не подключён"; null -> "Статус неизвестен"
            }) { onTab(Tab.DOOR) }
            ServiceCard(Modifier.weight(1f), Icons.Rounded.Notifications, "Уведомления",
                data.counters?.notifications?.let { "$it новых" } ?: "Нет данных", onAlerts)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (data.session != null) ServiceCard(Modifier.weight(1f), Icons.Rounded.SupportAgent, "Техподдержка",
                data.counters?.messages?.takeIf { it > 0 }?.let { "Новых сообщений: $it" } ?: "Чат с оператором", onSupport)
            ServiceCard(Modifier.weight(1f), Icons.Rounded.Speed, "Тест скорости", "HOSTKEY и Selectel", onSpeed)
        }
        }
    }
    val details: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Тарифы и услуги", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (data.session != null) TextButton(onClick = { billingMode = true }) { Text("Изменить тариф") }
                }
                val active = customer?.tariffs.orEmpty().filter { it.active == true }
                val visible = if (showAllTariffs) customer?.tariffs.orEmpty() else active
                if (visible.isEmpty()) Text(if (customer == null) "Нет данных" else "Нет активных тарифов",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                visible.forEach { tariff ->
                    Text(tariff.name.ifBlank { "Тариф без названия" }, fontWeight = FontWeight.Medium)
                    Text(rubles(tariff.price) + if (showAllTariffs) when (tariff.active) {
                        true -> " · Активен"; false -> " · Неактивен"; null -> " · Статус неизвестен"
                    } else "", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                }
                if (customer != null && customer.tariffs.size > active.size)
                    TextButton(onClick = { showAllTariffs = !showAllTariffs }) {
                        Text(if (showAllTariffs) "Только активные" else "Все тарифы (${customer.tariffs.size})")
                    }
                StatLine("Сообщения", data.counters?.messages?.toString() ?: "—")
            }
        }
        if (customer != null) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("История платежей", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showPayments = !showPayments }) {
                        Text(if (showPayments) "Свернуть" else "Показать")
                    }
                }
                if (customer.payments.isEmpty()) Text("Нет платежей")
                else if (showPayments) customer.payments.forEach { payment ->
                    StatLine(payment.date.ifBlank { "Дата не указана" }, rubles(payment.amount))
                    if (payment.comment.isNotBlank()) Text(payment.comment, style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                }
                else Text("Записей: ${customer.payments.size}", style = MaterialTheme.typography.bodySmall)
            }
        }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp).padding(bottom = clearance)) {
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f)) { summary() }
                    Column(Modifier.weight(1f)) { details() }
                }
            } else {
                summary()
                Spacer(Modifier.height(16.dp))
                details()
            }
        }
    }
    billingMode?.let { tariff ->
        data.session?.let { session ->
            BillingDialog(session, customer, tariff, data.busy, data.customerError,
                onRefreshAfterPayment, onViewPayments = { billingMode = null; showPayments = true },
                onDismiss = { billingMode = null })
        }
    }
}


private fun rubles(value: String?): String =
    value?.let { "${it.replace('.', ',')} ₽" } ?: "— ₽"

@Composable
private fun ServiceCard(modifier: Modifier, icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier.heightIn(min = 132.dp), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Icon(icon, null) }
            }
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DoorScreen(data: ClientState) {
    Column(Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = LocalNavigationClearance.current),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Rounded.DoorFront, null, Modifier.size(54.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Домофон", style = MaterialTheme.typography.headlineMedium)
                StatLine("Услуга", when (data.status?.doorEnabled) {
                    true -> "Подключена"; false -> "Не подключена"; null -> "Нет данных"
                })
                if (data.status?.doorEnabled == true) Text("Управление домофоном пока недоступно.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProfileScreen(data: ClientState, theme: ThemeMode, onTheme: (ThemeMode) -> Unit, onLogout: () -> Unit, screenshots: Boolean, onScreenshots: (Boolean) -> Unit, refreshSubscriber: () -> Unit, appearance: AppearanceSettings, onAppearance: (AppearanceSettings) -> Unit, profileCount: Int, onAccounts: () -> Unit, accountBusy: Boolean, accountError: String?) {
    var editorOpen by remember { mutableStateOf(false) }
    val isDark = LocalDarkAppearance.current
    val base = LocalDefaultColorScheme.current
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = LocalNavigationClearance.current),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.AccountCircle, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                Text(data.subscriber?.fullName?.takeIf { it.isNotBlank() }
                    ?: data.customer?.username?.takeIf { it.isNotBlank() }
                    ?: data.session?.name?.takeIf { it.isNotBlank() } ?: "Профиль", style = MaterialTheme.typography.headlineSmall)
                StatLine("Номер договора", data.session?.account ?: "—")
            }
        }
        OutlinedButton(onClick = onAccounts, enabled = !accountBusy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Group, null); Spacer(Modifier.width(8.dp))
            Text(if (profileCount > 0) "Мои аккаунты ($profileCount)" else "Добавить аккаунт")
        }
        if (accountBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        accountError?.let { Notice(it, true) }
        if (!data.preview) {
            if (data.subscriberBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            data.subscriberError?.let {
                Notice(if (data.subscriber == null) it else "Не удалось обновить профиль · предыдущие данные", true)
                OutlinedButton(onClick = refreshSubscriber, enabled = !data.subscriberBusy) { Text("Повторить") }
            }
            data.subscriber?.let { subscriber ->
                Text("Сведения об абоненте", style = MaterialTheme.typography.titleLarge)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ProfileField("ФИО", subscriber.fullName)
                        ProfileField("Адрес подключения", subscriber.address)
                        ProfileField("Дата регистрации", subscriber.registeredAt)
                        ProfileField("Логин", subscriber.login)
                    }
                }
                Text("Подключение", style = MaterialTheme.typography.titleLarge)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ProfileField("Тип подключения", subscriber.connectionType)
                        ProfileField("IP-адрес", subscriber.ipAddress)
                        ProfileField("Доступ", subscriber.access)
                        ProfileField("Тариф", subscriber.tariff)
                        ProfileField("Баланс", subscriber.balance)
                        ProfileField("Кредит", subscriber.credit)
                    }
                }
                Text("GPON приставка", style = MaterialTheme.typography.titleLarge)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Router, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                        Text(subscriber.gpon ?: "Сервер не предоставил сведения о приставке")
                    }
                }
            }
            if (data.subscriber == null && !data.subscriberBusy && data.subscriberError == null)
                OutlinedButton(onClick = refreshSubscriber) { Text("Загрузить сведения об абоненте") }
        }
        Text("Оформление", style = MaterialTheme.typography.titleLarge)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp)) {
                ThemeMode.entries.forEach { option ->
                    Row(Modifier.fillMaxWidth().clickable { onTheme(option) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = theme == option, onClick = { onTheme(option) })
                        Text(option.title, Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        OutlinedButton(onClick = { editorOpen = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Palette, null); Spacer(Modifier.width(8.dp)); Text("Редактор оформления")
        }
        Text("Настройки", style = MaterialTheme.typography.titleLarge)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Разрешить скриншоты")
                        Text("На снимке могут быть личные данные", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = screenshots, onCheckedChange = onScreenshots)
                }
            }
        }
        OutlinedButton(onClick = { confirm = true }, enabled = !accountBusy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Logout, null); Spacer(Modifier.width(8.dp))
            Text(if (data.preview) "Выйти из просмотра" else "Выйти из аккаунта")
        }
        Text("Игра Native · ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium)
    }
    if (editorOpen) AppearanceEditor(appearance, isDark, base,
        onSave = { onAppearance(it); editorOpen = false }, onDismiss = { editorOpen = false })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Выйти?") },
        text = { Text(if (data.preview) "Вернуться на экран входа?" else "Сохранённый вход в этот аккаунт будет удалён. Остальные аккаунты останутся.") },
        confirmButton = { TextButton(onClick = { confirm = false; onLogout() }) { Text("Выйти") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } })
}

@Composable
internal fun Notice(message: String, error: Boolean = false) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Text(message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProfileField(label: String, value: String?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value?.takeIf { it.isNotBlank() } ?: "Не предоставлено", style = MaterialTheme.typography.bodyLarge)
    }
}
