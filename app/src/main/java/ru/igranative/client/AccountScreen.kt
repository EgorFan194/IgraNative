package ru.igranative.client

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun AccountsDialog(model: ClientModel, initialAccount: String? = null, onDismiss: () -> Unit) {
    var adding by remember(initialAccount) { mutableStateOf(initialAccount != null) }
    var number by remember(initialAccount) { mutableStateOf(initialAccount.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ProfileSummary?>(null) }
    var pendingRevision by remember { mutableStateOf<Int?>(null) }
    val current = model.state.session?.account
    val busy = model.accountBusy
    LaunchedEffect(model.accountError) { if (model.accountError != null) pendingRevision = null }
    LaunchedEffect(model.accountRevision) {
        if (pendingRevision?.let { it != model.accountRevision } == true) {
            password = ""
            onDismiss()
        }
    }

    fun edit(account: String = "") {
        model.clearAccountError()
        number = account
        password = ""
        visible = false
        adding = true
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false,
            dismissOnBackPress = !busy, dismissOnClickOutside = !busy)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().imePadding(),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (adding) IconButton(onClick = {
                        adding = false; password = ""; model.clearAccountError()
                    }, enabled = !busy) { Icon(Icons.Rounded.ArrowBack, "Назад") }
                    Text(if (adding) "Вход в аккаунт" else "Мои аккаунты",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = onDismiss, enabled = !busy) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.accountError?.let { Notice(it, true) }
                    if (adding) {
                        OutlinedTextField(number, { number = it }, Modifier.fillMaxWidth(), label = { Text("Номер договора") },
                            singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Пароль") },
                            singleLine = true, enabled = !busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { visible = !visible }) {
                                    Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        if (visible) "Скрыть пароль" else "Показать пароль")
                                }
                            })
                    } else {
                        if (current != null && model.profiles.none { it.account == current }) {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text("Договор $current", style = MaterialTheme.typography.titleMedium)
                                    Text("Текущий аккаунт · вход не сохранён", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (model.profiles.isEmpty() && current == null) Text("Нет сохранённых аккаунтов")
                        model.profiles.forEach { profile ->
                            val active = profile.account == current
                            Card(modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = if (active)
                                    MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f).clickable(enabled = !busy && !active) {
                                        pendingRevision = model.accountRevision
                                        model.switchAccount(profile.account)
                                    }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(if (active) Icons.Rounded.CheckCircle else Icons.Rounded.AccountCircle,
                                            null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                            Text(profile.name.ifBlank { "Договор ${profile.account}" }, style = MaterialTheme.typography.titleMedium)
                                            Text("Договор ${profile.account}" + if (active) " · Активен" else "",
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    IconButton(onClick = { edit(profile.account) }, enabled = !busy) {
                                        Icon(Icons.Rounded.Edit, "Войти заново")
                                    }
                                    IconButton(onClick = { removing = profile }, enabled = !busy) {
                                        Icon(Icons.Rounded.DeleteOutline, "Удалить аккаунт")
                                    }
                                }
                            }
                        }
                    }
                }
                if (adding) Button(onClick = {
                    pendingRevision = model.accountRevision
                    model.login(number, password, true)
                    password = ""
                }, enabled = !busy && number.isNotBlank() && password.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("Войти и сохранить")
                } else Button(onClick = { edit() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Добавить аккаунт")
                }
            }
        }
    }
    removing?.let { profile ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Удалить аккаунт?") },
            text = { Text("Договор ${profile.account}. Удалится только сохранённый вход на этом устройстве.") },
            confirmButton = { TextButton(onClick = {
                pendingRevision = if (profile.account == current) model.accountRevision else null
                removing = null
                model.removeAccount(profile.account)
            }, enabled = !busy) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Отмена") } })
    }
}
