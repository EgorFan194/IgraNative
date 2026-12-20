package ru.igranative.client

import android.os.Build
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.MultipartBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.*
import java.io.IOException
import java.util.concurrent.TimeUnit

internal interface ProviderApi {
    @FormUrlEncoded @POST("tvmiddleware/api/login/")
    suspend fun login(
        @Field("abonement") account: String, @Field("password") password: String,
        @Field("token") pushToken: String, @Field("device") device: String,
        @Field("device_model") model: String, @Field("device_uid") deviceUid: String,
        @Field("disable_ip_login") disableIpLogin: String
    ): Response<ResponseBody>

    @FormUrlEncoded @POST("tvmiddleware/api/account/register/")
    suspend fun register(@Field("cid") account: String,
        @Field("mobile_phone_number") phone: String,
        @Field("device_uid") deviceUid: String): Response<ResponseBody>

    @FormUrlEncoded @POST("tvmiddleware/api/account/status/")
    suspend fun status(@Field("authkey") token: String, @Field("device") device: String): Response<ResponseBody>

    @Multipart @POST("https://my.g-service.ru/api/tvmiddleware/api/customer/info/")
    suspend fun customer(@Part token: MultipartBody.Part): Response<ResponseBody>

    @FormUrlEncoded @POST("tvmiddleware/api/set/notify_token/")
    suspend fun setNotifyToken(@Field("authkey") authKey: String, @Field("uid") uid: String,
        @Field("token") pushToken: String): Response<ResponseBody>

    @FormUrlEncoded @POST("tvmiddleware/api/app/counters/")
    suspend fun counters(@Field("authkey") token: String): Response<ResponseBody>
}

internal data class Session(val token: String, val name: String, val account: String)
internal data class AccountStatus(val doorEnabled: Boolean?, val code: Int, val city: String?, val speedTestLink: String? = null)
internal data class Counters(val messages: Int?, val notifications: Int?)
internal data class Tariff(val name: String, val price: String?, val active: Boolean?)
internal data class Payment(val date: String, val amount: String?, val comment: String)
internal data class CustomerInfo(
    val username: String?, val balance: String?, val debt: String?,
    val monthly: String?, val recommended: String?,
    val tariffs: List<Tariff>, val payments: List<Payment>
)
internal class ApiFailure(message: String): IOException(message)

/** HTTP endpoints and response fields used by the provider client. */
internal class ProviderRepository(private val context: Context) {
    private val api = Retrofit.Builder()
        .baseUrl("https://itv.g-service.ru/api/")
        .client(OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build())
        .build().create(ProviderApi::class.java)

    private fun deviceUid(): String = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        ?: throw ApiFailure("Не удалось получить идентификатор приложения")

    private suspend fun pushToken(): String? = withTimeoutOrNull(7000L) {
        try { PushTokenSource.token()?.takeIf { it.isNotBlank() && it.length <= 4096 } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    private suspend fun registerPush(session: Session, token: String, uid: String): PushRegistration =
        withTimeoutOrNull(8000L) {
            try { pushRegistrationResult(api.setNotifyToken(session.token, uid, token).decode("notify_token")) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { PushRegistration.UNAVAILABLE }
        } ?: PushRegistration.UNAVAILABLE

    suspend fun prepareSupportPush(session: Session): PushRegistration {
        if (!PushTokenSource.configured) return PushRegistration.NOT_CONFIGURED
        val token = pushToken() ?: return PushRegistration.TOKEN_UNAVAILABLE
        val uid = try { deviceUid() } catch (_: ApiFailure) { return PushRegistration.UNAVAILABLE }
        val result = registerPush(session, token, uid)
        if (result != PushRegistration.REGISTERED) return result
        // A successful write is not evidence that the account's status reflects this token.
        return withTimeoutOrNull(8000L) {
            try { verifyPushRegistration(api.status(session.token, "android").decode("push_status"), token) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { PushRegistration.READBACK_UNAVAILABLE }
        } ?: PushRegistration.READBACK_UNAVAILABLE
    }

    suspend fun login(account: String, password: String): Session {
        val uid = deviceUid()
        val push = if (PushTokenSource.configured) pushToken() else null
        val response = api.login(account, password, push.orEmpty(), "android_phone",
            "${Build.MANUFACTURER} ${Build.MODEL}", uid, "1").decode("login")
        val code = response["error"]?.toIntOrNull()
            ?: throw ApiFailure("В ответе входа нет кода результата")
        if (code != 0)
            throw ApiFailure("Сервер отклонил вход (код $code). Проверьте данные договора.")
        val token = response["authkey"]?.takeIf { it.isNotBlank() }
            ?: throw ApiFailure("Сервер не вернул ключ авторизации")
        val session = Session(token, response["firstname"].orEmpty(),
            response["contract_number"]?.takeIf { it.isNotBlank() } ?: account)
        if (push != null) registerPush(session, push, uid)
        return session
    }

    suspend fun register(account: String, phone: String) {
        val uid = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?: throw ApiFailure("Не удалось получить идентификатор приложения")
        val response = api.register(account.trim(), phone.trim(), uid).decode("register")
        if (response["error"]?.toIntOrNull() != 0)
            throw ApiFailure("Сервер отклонил запрос регистрации.")
    }

    suspend fun status(session: Session): AccountStatus {
        val response = api.status(session.token, "android").decode("status")
        val status = response["status"]?.toIntOrNull()
            ?: throw ApiFailure("Сервер не вернул статус аккаунта")
        return AccountStatus(response["dph_enable"]?.toIntOrNull()?.let { it == 1 }, status, response["city"], response["speedtest_link"])
    }

    suspend fun customer(session: Session): CustomerInfo {
        val raw = api.customer(MultipartBody.Part.createFormData("authkey", session.token)).readXml()
        val fields = parseXml(raw, "customer")
        if (fields["error"]?.toIntOrNull() != 0) throw ApiFailure("Сервер не предоставил сведения договора")
        fun money(value: String?) = value?.replace(',', '.')?.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()
        val tariffs = ProviderXml.customerRows(raw, "tariffs").map {
            Tariff(it["name"].orEmpty(), money(it["price"]), when (it["is_active"]) { "1" -> true; "0" -> false; else -> null })
        }
        val payments = ProviderXml.customerRows(raw, "payments").map {
            Payment(it["datetime"].orEmpty(), money(it["amount"]), it["comment"].orEmpty())
        }
        return CustomerInfo(fields["username"], money(fields["balance"]), money(fields["current_debt_amount"]),
            money(fields["monthly_payment"]), money(fields["recommended_amount"]), tariffs, payments)
    }

    suspend fun counters(session: Session): Counters {
        val fields = api.counters(session.token).decode("counters")
        if (fields["error"]?.toIntOrNull() != 0) throw ApiFailure("Не удалось получить уведомления")
        return Counters(fields["message_counter"]?.toIntOrNull(), fields["notification_counter"]?.toIntOrNull())
    }
}

internal fun parseXml(xml: String, expectedRoot: String): Map<String, String> =
    try {
        ProviderXml.parse(xml, expectedRoot)
    } catch (e: IOException) {
        throw ApiFailure(e.message ?: "Не удалось разобрать XML-ответ")
    }

private fun Response<ResponseBody>.decode(root: String): Map<String, String> = parseXml(readXml(), root)

private fun Response<ResponseBody>.readXml(): String {
    if (!isSuccessful) {
        errorBody()?.close()
        throw ApiFailure("Ошибка сервера (HTTP ${code()})")
    }
    val body = body() ?: throw ApiFailure("Пустой ответ сервера")
    val max = 256L * 1024
    return body.use {
        val source = it.source()
        if (source.request(max + 1)) throw ApiFailure("Слишком большой ответ")
        source.readUtf8()
    }
}
