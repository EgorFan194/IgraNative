package ru.igranative.client

import android.os.Build
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Only generates a token for the Firebase app configured for this application ID. */
internal object PushTokenSource {
    const val configured = true

    suspend fun token(): String? {
        // Android 12 and older cannot reliably prevent FCM from displaying
        // notifications for a previously selected profile.
        if (Build.VERSION.SDK_INT < 33) return null
        return suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (continuation.isActive) {
                    continuation.resume(if (task.isSuccessful) task.result?.takeIf { it.isNotBlank() } else null)
                }
            }
        }
    }
}
