package ru.igranative.client

internal enum class PushRegistration(val label: String) {
    NOT_CONFIGURED("FCM: не настроен для этой сборки"),
    TOKEN_UNAVAILABLE("FCM: не удалось получить токен"),
    REGISTERED("FCM: сервер принял регистрацию, сохранение не проверено"),
    VERIFIED("FCM: токен совпадает с данными сервера"),
    NOT_SAVED("FCM: сервер не сохранил токен в сессии"),
    DIFFERENT("FCM: в сессии указан другой токен"),
    READBACK_UNAVAILABLE("FCM: регистрация принята, статус не получен"),
    REJECTED("FCM: сервер отклонил регистрацию устройства"),
    UNAVAILABLE("FCM: не удалось проверить регистрацию")
}

internal fun pushRegistrationResult(fields: Map<String, String>): PushRegistration =
    when (fields["error"]?.toIntOrNull()) {
        0 -> PushRegistration.REGISTERED
        null -> PushRegistration.UNAVAILABLE
        else -> PushRegistration.REJECTED
    }


internal fun verifyPushRegistration(fields: Map<String, String>, ownToken: String): PushRegistration {
    if (fields["error"]?.toIntOrNull() != 0 || !fields.containsKey("fcm_token"))
        return PushRegistration.READBACK_UNAVAILABLE
    val token = fields["fcm_token"].orEmpty()
    if (token.isBlank()) return PushRegistration.NOT_SAVED
    return if (token == ownToken) PushRegistration.VERIFIED else PushRegistration.DIFFERENT
}
