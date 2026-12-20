package ru.igranative.client

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private val Context.settingsStore by preferencesDataStore("settings")
internal enum class ThemeMode(val title: String) { DARK("Тёмная"), LIGHT("Светлая"), SYSTEM("Как в системе") }
internal data class ClientState(
    val loadingSession: Boolean = true,
    val session: Session? = null,
    val preview: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val registrationSent: Boolean = false,
    val status: AccountStatus? = null,
    val counters: Counters? = null,
    val customer: CustomerInfo? = null,
    val customerError: String? = null,
    val channels: List<TvChannel> = emptyList(),
    val tvBusy: Boolean = false,
    val tvError: String? = null,
    val subscriber: SubscriberInfo? = null,
    val subscriberBusy: Boolean = false,
    val subscriberError: String? = null
)
internal class ClientModel(application: Application) : AndroidViewModel(application) {
    private val repo = ProviderRepository(application)
    private val secure by lazy { SecureSession(application) }
    private val themeKey = stringPreferencesKey("theme")
    private val appearanceKey = stringPreferencesKey("appearance")
    private val screenshotKey = booleanPreferencesKey("allow_screenshots")
    private val storage = application.settingsStore
    val theme = storage.data.catch { emit(emptyPreferences()) }.map {
        runCatching { ThemeMode.valueOf(it[themeKey] ?: "DARK") }.getOrDefault(ThemeMode.DARK)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.DARK)

    val appearance = storage.data.catch { emit(emptyPreferences()) }.map { AppearanceSettings.decode(it[appearanceKey]) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppearanceSettings())
    fun setAppearance(value: AppearanceSettings) {
        viewModelScope.launch { storage.edit { it[appearanceKey] = value.encode() } }
    }

    val screenshots = storage.data.catch { emit(emptyPreferences()) }.map { it[screenshotKey] ?: true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setScreenshots(allowed: Boolean) { viewModelScope.launch { storage.edit { it[screenshotKey] = allowed } } }

    var state by mutableStateOf(ClientState())
        private set
    private var task: Job? = null
    private var tvTask: Job? = null
    private var subscriberTask: Job? = null
    private val subscriberRepo = SubscriberRepository()
    private val tvRepo = IptvRepository()

    private var vault = AccountVault()
    var profiles by mutableStateOf<List<ProfileSummary>>(emptyList())
        private set
    var accountBusy by mutableStateOf(false)
        private set
    var accountError by mutableStateOf<String?>(null)
        private set
    var accountRevision by mutableIntStateOf(0)
        private set

    private fun updateVault(value: AccountVault) {
        vault = value
        profiles = value.sessions.map { ProfileSummary(it.account, it.name) }
    }

    init {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { secure.read() } }
            result.getOrNull()?.let(::updateVault)
            val session = vault.activeSession()
            state = ClientState(loadingSession = false, session = session)
            if (result.isFailure) accountError = "Не удалось восстановить сохранённые аккаунты. Войдите заново."
            if (session != null) refresh()
        }
    }

    fun setTheme(mode: ThemeMode) { viewModelScope.launch { storage.edit { it[themeKey] = mode.name } } }

    fun clearAccountError() { if (!accountBusy) accountError = null }

    private fun activate(session: Session?) {
        task?.cancel()
        tvTask?.cancel()
        subscriberTask?.cancel()
        state = ClientState(loadingSession = false, session = session)
        if (session != null) refresh()
    }

    private fun changeAccounts(operation: suspend () -> Unit) {
        if (accountBusy || state.loadingSession) return
        accountBusy = true
        accountError = null
        viewModelScope.launch {
            try {
                operation()
                accountRevision++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { accountError = safeMessage(e) }
            finally { accountBusy = false }
        }
    }

    private suspend fun persist(next: AccountVault) {
        withContext(Dispatchers.IO) { secure.write(next) }
        updateVault(next)
    }

    fun login(account: String, password: String, remember: Boolean) {
        if (account.isBlank() || password.isBlank() || (state.session == null && state.busy)) return
        changeAccounts {
            val session = withContext(Dispatchers.IO) { repo.login(account.trim(), password) }
            persist(vault.login(session, remember))
            activate(session)
        }
    }

    fun switchAccount(account: String) {
        if (state.session?.account == account) return
        changeAccounts {
            val next = vault.select(account)
            persist(next)
            activate(next.activeSession())
        }
    }

    fun removeAccount(account: String) {
        if (vault.sessions.none { it.account == account }) return
        changeAccounts {
            persist(vault.remove(account))
            if (state.session?.account == account) activate(null)
        }
    }

    fun register(account: String, phone: String) {
        if (state.busy || accountBusy || account.isBlank() || phone.isBlank()) return
        state = state.copy(busy = true, error = null, registrationSent = false)
        task = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.register(account, phone) }
                state = state.copy(busy = false, registrationSent = true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state = state.copy(busy = false, error = safeMessage(e)) }
        }
    }

    fun preview() { if (!state.busy && !accountBusy) state = ClientState(loadingSession = false, preview = true) }
    fun refresh() {
        val session = state.session ?: return
        if (state.busy) return
        task = viewModelScope.launch { fetch(session) }
    }
    /** A payment browser can return while an earlier account refresh is still running. */
    fun refreshAfterPayment() {
        val session = state.session ?: return
        val previous = task
        viewModelScope.launch {
            previous?.join()
            if (state.session == session && !accountBusy) refresh()
        }
    }

    private suspend fun fetch(session: Session) {
        state = state.copy(busy = true, error = null, customerError = null)
        // Each read is independent: a failed counter must not hide a successful balance.
        val errors = mutableListOf<String>()
        suspend fun <T> read(call: suspend () -> T): T? = try {
            withContext(Dispatchers.IO) { call() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { errors.add(safeMessage(e)); null }

        val customer = read { repo.customer(session) }
        if (state.session != session) return
        state = state.copy(customer = customer ?: state.customer,
            customerError = if (customer == null) errors.lastOrNull() else null)
        errors.clear()
        val status = read { repo.status(session) }
        if (state.session != session) return
        if (status != null) state = state.copy(status = status)
        val counters = read { repo.counters(session) }
        if (state.session != session) return
        if (counters != null) state = state.copy(counters = counters)
        state = state.copy(busy = false, error = errors.distinct().joinToString(" · ").ifBlank { null })
    }

    fun updateNotificationCount(session: Session?, count: Int) {
        if (session != null && state.session == session && count >= 0)
            state = state.copy(counters = Counters(state.counters?.messages, count))
    }

    fun loadTv(force: Boolean = false) {
        val session = state.session ?: return
        if (state.tvBusy || (!force && state.channels.isNotEmpty())) return
        state = state.copy(tvBusy = true, tvError = null)
        tvTask = viewModelScope.launch {
            try {
                val city = state.status?.city
                    ?: withContext(Dispatchers.IO) { repo.status(session).city }
                    ?: throw ApiFailure("Сервер не указал город для IPTV")
                val channels = withContext(Dispatchers.IO) { tvRepo.load(session, city) }
                if (state.session == session) state = state.copy(channels = channels, tvBusy = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (state.session == session) state = state.copy(tvBusy = false, tvError = safeMessage(e))
            }
        }
    }

    fun loadSubscriber(force: Boolean = false) {
        val session = state.session ?: return
        if (state.subscriberBusy || (!force && state.subscriber != null)) return
        state = state.copy(subscriberBusy = true, subscriberError = null)
        subscriberTask = viewModelScope.launch {
            try {
                val subscriber = withContext(Dispatchers.IO) { subscriberRepo.load(session) }
                if (state.session == session) state = state.copy(subscriber = subscriber, subscriberBusy = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (state.session == session) state = state.copy(subscriberBusy = false, subscriberError = safeMessage(e))
            }
        }
    }

    fun logout() {
        changeAccounts {
            val account = state.session?.account
            if (account != null) persist(vault.remove(account))
            activate(null)
        }
    }

    private fun safeMessage(e: Exception): String = when (e) {
        is ApiFailure -> if (BuildConfig.DEBUG || e.message?.startsWith("Сервер отклонил") == true)
            e.message ?: "Не удалось выполнить запрос" else "Не удалось получить данные. Попробуйте ещё раз."
        is java.net.UnknownHostException -> "Нет соединения с сервером"
        is java.net.SocketTimeoutException -> "Сервер не ответил вовремя"
        is javax.net.ssl.SSLException -> "Не удалось подтвердить безопасное соединение"
        else -> "Не удалось выполнить запрос. Попробуйте ещё раз."
    }
}
