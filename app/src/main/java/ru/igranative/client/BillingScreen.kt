package ru.igranative.client

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.TimeZone
import java.util.Calendar
import android.util.Patterns
import okhttp3.HttpUrl
import java.math.BigDecimal

/** Only the validated order URL reaches the browser; card data stays with the payment processor. */
private fun openPayment(context: Context, url: HttpUrl): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
    true
} catch (_: Exception) { false }

private fun displayMoney(amount: BigDecimal): String =
    amount.stripTrailingZeros().toPlainString().replace('.', ',') + " ₽"

private fun billingError(e: Exception): String = when (e) {
    is ApiFailure -> if (BuildConfig.DEBUG || e.message == "Номер договора в форме не совпадает")
        e.message ?: "Не удалось получить сведения" else "Не удалось получить сведения. Повторите попытку."
    else -> "Не удалось получить сведения. Повторите попытку."
}

@Composable
internal fun BillingDialog(session: Session, customer: CustomerInfo?, tariff: Boolean,
                           refreshingBalance: Boolean, customerError: String?,
                           onRefreshBalance: () -> Unit, onViewPayments: () -> Unit,
                           onDismiss: () -> Unit) {
    val context = LocalContext.current
    val repo = remember(session) { BillingRepository(session) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var plans by remember { mutableStateOf<PlanOptions?>(null) }
    var acceptedTariff by remember(repo) { mutableStateOf(false) }
    var pay by remember { mutableStateOf<PaymentFormInfo?>(null) }
    var busy by remember { mutableStateOf(true) }
    var browserFailure by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var orderBusy by remember { mutableStateOf(false) }
    var orderFailure by remember { mutableStateOf<String?>(null) }
    var paymentLink by remember { mutableStateOf<HttpUrl?>(null) }
    var confirmPayment by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val refreshBalance by rememberUpdatedState(onRefreshBalance)
    var paymentVisit by remember(session) { mutableStateOf(PaymentVisit.IDLE) }
    fun launchPayment(link: HttpUrl) {
        paymentVisit = PaymentVisit.OPENING
        browserFailure = !openPayment(context, link)
        if (browserFailure) paymentVisit = PaymentVisit.IDLE
    }
    DisposableEffect(lifecycle, session, tariff) {
        val observer = LifecycleEventObserver { _, event ->
            val previous = paymentVisit
            paymentVisit = when (event) {
                Lifecycle.Event.ON_PAUSE -> paymentVisit.pause()
                Lifecycle.Event.ON_RESUME -> paymentVisit.resume()
                else -> paymentVisit
            }
            if (previous != PaymentVisit.RETURNED && paymentVisit == PaymentVisit.RETURNED)
                refreshBalance()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    var amount by remember(customer?.recommended) {
        mutableStateOf(customer?.recommended?.takeIf { it.toBigDecimalOrNull()?.signum() == 1 }.orEmpty())
    }
    LaunchedEffect(repo, tariff, retry) {
        busy = true; failure = null
        try {
            if (tariff) plans = withContext(Dispatchers.IO) { repo.plans() }
            else pay = withContext(Dispatchers.IO) { repo.payment() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = billingError(e) }
        finally { busy = false }
    }
    val parsedAmount = amount.replace(',', '.').toBigDecimalOrNull()
    val valid = parsedAmount?.let { it.signum() > 0 && it.precision() <= 12 && it.scale() <= 2 } == true &&
        email.length <= 128 && Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()
    Dialog(onDismissRequest = { if (!orderBusy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnBackPress = !orderBusy, dismissOnClickOutside = !orderBusy)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 680.dp).fillMaxWidth()
            .then(if (tariff) Modifier.fillMaxHeight(.90f) else Modifier.wrapContentHeight()),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (tariff) "Тарифы и услуги" else "Пополнение баланса", Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = onDismiss, enabled = !orderBusy) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                if (tariff) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        failure?.let { Notice(it, true); TextButton(onClick = { retry++ }) { Text("Повторить") } }
                        if (acceptedTariff) Notice("Заявка принята провайдером.")
                        if (!busy && failure == null) plans?.let {
                            if (it.pending) {
                                PendingOrders(it.orders, onRefresh = { retry++ })
                            } else if (acceptedTariff) {
                                Text("Активных заявок сейчас не видно. Проверьте действующий тариф после обработки.")
                                TextButton(onClick = { retry++ }) { Text("Обновить") }
                            } else if (it.plans.count { plan -> plan.current } != 1) {
                                Notice("Не удалось определить действующий тариф.", true)
                            } else PlanConfigurator(it, repo, session.account, { orderBusy = it },
                                onAccepted = { acceptedTariff = true; retry++ })
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Договор: ${session.account}", style = MaterialTheme.typography.bodyMedium)
                        Text("Баланс", style = MaterialTheme.typography.labelLarge)
                        Text(customer?.balance?.let { "${it.replace('.', ',')} ₽" } ?: "— ₽",
                            style = MaterialTheme.typography.displaySmall)
                        if (paymentVisit == PaymentVisit.RETURNED) {
                            if (refreshingBalance) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (customerError != null)
                                Notice("Не удалось обновить баланс. Показаны предыдущие данные.", true)
                            Notice("Проверьте баланс и историю платежей. Возврат из браузера не подтверждает зачисление.")
                        } else customer?.recommended?.let { Text("Рекомендуемая сумма: ${it.replace('.', ',')} ₽") }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        failure?.let { Notice(it, true); TextButton(onClick = { retry++ }) { Text("Повторить") } }
                        if (pay != null && paymentVisit != PaymentVisit.RETURNED) {
                            OutlinedTextField(amount, { value ->
                                if (value.length <= 12 && value.matches(Regex("[0-9]*[.,]?[0-9]{0,2}"))) amount = value
                            }, Modifier.fillMaxWidth(), label = { Text("Сумма, ₽") },
                                singleLine = true, enabled = !orderBusy && paymentLink == null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            OutlinedTextField(email, { if (it.length <= 128) email = it }, Modifier.fillMaxWidth(),
                                label = { Text("Email для чека") }, singleLine = true,
                                enabled = !orderBusy && paymentLink == null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                            Text("Оплата на странице PayEko. После оплаты вернитесь в приложение кнопкой «Назад» или через список приложений.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (orderBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        orderFailure?.let { Notice(it, true) }
                        if (paymentLink != null && paymentVisit != PaymentVisit.RETURNED) Notice("Счёт создан. Оплата ещё не подтверждена.")
                    }
                }
                if (!tariff && paymentVisit == PaymentVisit.RETURNED) {
                    Button(onClick = onRefreshBalance, enabled = !refreshingBalance,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (refreshingBalance) "Обновление…" else "Обновить баланс")
                    }
                    OutlinedButton(onClick = onViewPayments, modifier = Modifier.fillMaxWidth()) {
                        Text("История платежей")
                    }
                } else if (!tariff) {
                    if (browserFailure) Notice("Не удалось открыть платёжную страницу. Повторите открытие счёта.", true)
                    Button(onClick = {
                        val link = paymentLink
                        if (link != null) launchPayment(link)
                        else confirmPayment = true
                    }, enabled = !busy && !orderBusy && (paymentLink != null || (pay != null && valid && orderFailure == null)),
                        modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.OpenInNew, null); Spacer(Modifier.width(8.dp))
                        Text(if (orderBusy) "Создание счёта…" else if (paymentLink != null) "Открыть созданный счёт" else "Перейти к оплате")
                    }
                    if (paymentLink != null && !browserFailure && !orderBusy) {
                        TextButton(onClick = {
                            paymentVisit = PaymentVisit.RETURNED
                            onRefreshBalance()
                        }, modifier = Modifier.fillMaxWidth()) { Text("Проверить зачисление") }
                    }
                }

            }
        }
    }
    if (confirmPayment && parsedAmount != null) {
        val confirmedAmount = parsedAmount
        val confirmedEmail = email.trim()
        AlertDialog(onDismissRequest = { confirmPayment = false },
            title = { Text("Подтверждение суммы") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(displayMoney(confirmedAmount), style = MaterialTheme.typography.headlineMedium)
                Text("Договор: ${session.account}")
                Text("Чек: $confirmedEmail")
                Text("Будет создан счёт. Оплату нужно отдельно подтвердить на странице платёжной системы.")
            } },
            confirmButton = { TextButton(onClick = {
                confirmPayment = false
                orderBusy = true; orderFailure = null
                val metrics = context.resources.displayMetrics
                val display = PaymentDisplay((metrics.widthPixels / metrics.density).toInt(),
                    (metrics.heightPixels / metrics.density).toInt(),
                    -TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
                scope.launch {
                    try {
                        val link = withContext(Dispatchers.IO) { repo.createPayment(confirmedAmount, confirmedEmail, display) }
                        paymentLink = link
                        launchPayment(link)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        orderFailure = (if (BuildConfig.DEBUG && e is ApiFailure) e.message ?: "Не удалось получить ссылку." else "Не удалось получить ссылку.") + " Закройте окно и проверьте состояние платежей перед повторным созданием счёта."
                    } finally { orderBusy = false }
                }
            }) { Text("Создать счёт") } },
            dismissButton = { TextButton(onClick = { confirmPayment = false }) { Text("Отмена") } })
    }

}

@Composable
private fun PendingOrders(orders: List<PendingOrder>, onRefresh: () -> Unit) {
    Text("Заявки в обработке", style = MaterialTheme.typography.titleLarge)
    if (orders.isEmpty()) Notice("У вас есть заявка на изменение услуг. Дождитесь её выполнения.")
    orders.forEach { order ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(order.name, style = MaterialTheme.typography.titleMedium)
                order.description?.let { Text(it) }
                order.execution?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                order.submitted?.let { Text("Подана: $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    OutlinedButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) { Text("Обновить заявки") }
}

@Composable
private fun PlanConfigurator(options: PlanOptions, repo: BillingRepository, account: String,
                             onBusy: (Boolean) -> Unit, onAccepted: () -> Unit) {
    var selected by remember(options) { mutableStateOf(options.plans.firstOrNull { it.current } ?: options.plans.first()) }
    var selectedServices by remember(options) { mutableStateOf(options.services.filter { it.active }.map { it.name }.toSet()) }
    var prices by remember(options) { mutableStateOf<Map<String, BigDecimal>>(emptyMap()) }
    var currentTotal by remember(options) { mutableStateOf<BigDecimal?>(null) }
    var sending by remember(options) { mutableStateOf(false) }
    var sent by remember(options) { mutableStateOf(false) }
    var submitError by remember(options) { mutableStateOf<String?>(null) }
    var confirmedQuote by remember(options) { mutableStateOf<TariffQuote?>(null) }
    val scope = rememberCoroutineScope()
    val currentPlan = options.plans.single { it.current }
    val currentServices = options.services.filter { it.active }.map { it.name }.toSet()
    var quoteId by remember(options) { mutableStateOf<String?>(null) }
    var quoteBusy by remember(options) { mutableStateOf(false) }
    var quoteError by remember(options) { mutableStateOf<String?>(null) }
    var quoteRetry by remember(options) { mutableIntStateOf(0) }
    var review by remember(options) { mutableStateOf(false) }
    val plan = selected
    LaunchedEffect(options, plan.id, quoteRetry) {
        quoteBusy = true; quoteError = null; quoteId = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                val newPrices = repo.prices(options, plan)
                val oldPrices = if (plan.id == currentPlan.id) newPrices else repo.prices(options, currentPlan)
                newPrices to tariffTotal(options, currentPlan, currentServices, oldPrices)
            }
            prices = loaded.first
            currentTotal = loaded.second
            quoteId = plan.id
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { quoteError = billingError(e) }
        finally { quoteBusy = false }
    }
    val estimate = if (quoteId == plan.id) tariffTotal(options, plan, selectedServices, prices) else null
    val current = currentTotal
    val quote = if (current != null && estimate != null) TariffQuote(current, estimate,
        estimate < current && Calendar.getInstance().get(Calendar.DAY_OF_MONTH) > 1) else null
    val locked = sending || sent || submitError != null
    if (sent) Notice("Заявка принята провайдером. Тариф изменится после обработки.")
    submitError?.let { Notice(it, true) }
    if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Договор: $account", style = MaterialTheme.typography.bodySmall)
            Text("Расчёт без скидок", style = MaterialTheme.typography.labelLarge)
            Text(estimate?.let(::displayMoney) ?: "— ₽", style = MaterialTheme.typography.headlineMedium)
            current?.let { Text("Сейчас: ${displayMoney(it)} / мес.", style = MaterialTheme.typography.bodySmall) }
            Text("Тариф: ${displayMoney(plan.price)} / мес.", style = MaterialTheme.typography.bodySmall)
            if (quoteBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            quoteError?.let { Text(it); TextButton(onClick = { quoteRetry++ }) { Text("Повторить расчёт") } }
        }
    }
    Text("Интернет", style = MaterialTheme.typography.titleLarge)
    options.plans.forEach { option ->
        Surface(shape = RoundedCornerShape(18.dp), color = if (selected == option)
            MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.fillMaxWidth().selectable(selected = selected == option, role = Role.RadioButton, enabled = !locked && option.editable,
                onClick = { selected = option }).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RadioButton(selected = selected == option, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(option.label.substringBefore("|").trim(), fontWeight = FontWeight.Medium)
                    Text(displayMoney(option.price) + " / мес." + if (option.current) " · Текущий" else "",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (options.services.isNotEmpty()) Text("Дополнительные услуги", style = MaterialTheme.typography.titleLarge)
    options.services.forEach { service ->
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(service.label, style = MaterialTheme.typography.titleSmall)
                    val cost = if (quoteId == plan.id) prices[service.costKey] else null
                    Text((cost?.let { displayMoney(it) + " / мес." } ?: "Стоимость не получена") +
                        if (!service.editable) " · Не изменяется" else "", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = service.name in selectedServices, enabled = service.editable && !locked,
                    onCheckedChange = { enabled ->
                        var next = if (enabled) selectedServices + service.name else selectedServices - service.name
                        // Match the provider's basic TV / TV Plus dependency.
                        if (service.name == "ip_tv" && !enabled) next = next - "ip_tv_plus"
                        if (service.name == "ip_tv_plus" && enabled) next = next + "ip_tv"
                        if (options.services.filterNot { it.editable }.all { it.active == (it.name in next) } &&
                            next.all { id -> options.services.any { it.name == id } }) selectedServices = next
                    })
            }
        }
    }
    val changed = !plan.current || options.services.any { it.active != (it.name in selectedServices) }
    val canSend = quote?.let { runCatching { tariffChangeFields(options, plan, selectedServices, it.nextMonth) }.isSuccess } == true
    Button(onClick = { confirmedQuote = quote; review = true }, modifier = Modifier.fillMaxWidth(),
        enabled = canSend && changed && !quoteBusy && !locked) { Text(if (sent) "Заявка принята" else "Проверить изменения") }
    if (!changed) Text("Выбран текущий набор услуг.", style = MaterialTheme.typography.bodySmall)
    val reviewed = confirmedQuote
    if (review && reviewed != null) {
        AlertDialog(onDismissRequest = { review = false },
            title = { Text("Подтверждение заявки") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Договор: $account")
                    Text("Новая стоимость без скидок")
                    Text(displayMoney(reviewed.proposed) + " / мес.", style = MaterialTheme.typography.headlineMedium)
                    Text("Сейчас: ${displayMoney(reviewed.current)} / мес.")
                    if (!plan.current) Text("Тариф: ${plan.label.substringBefore("|").trim()}")
                    options.services.filter { it.active != (it.name in selectedServices) }.forEach {
                        Text((if (it.name in selectedServices) "Подключить: " else "Отключить: ") + it.label)
                    }
                    Text(if (reviewed.nextMonth) "Изменение запланировано на начало следующего месяца."
                        else "Провайдер выполняет изменения в течение 24 часов после подачи заявки.")
                }
            },
            confirmButton = { TextButton(onClick = {
                val desiredPlan = plan
                val desiredServices = selectedServices.toSet()
                review = false; sending = true; onBusy(true)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { repo.createTariffOrder(options, desiredPlan, desiredServices, reviewed) }
                        sent = true
                        onAccepted()
                    } catch (e: CancellationException) { throw e }
                    catch (e: OrderChanged) { submitError = e.message }
                    catch (e: OrderRejected) { submitError = e.message }
                    catch (_: Exception) {
                        submitError = "Не удалось подтвердить результат. Проверьте заявки у провайдера перед повторной отправкой."
                    } finally { sending = false; onBusy(false) }
                }
            }) { Text("Подать заявку") } },
            dismissButton = { TextButton(onClick = { review = false }) { Text("Отмена") } })
    }
}
