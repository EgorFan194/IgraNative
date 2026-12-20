package ru.igranative.client

import org.junit.Assert.*
import org.junit.Test

class PushRegistrationTest {
    @Test fun serverAcceptsRegistration() {
        assertEquals(PushRegistration.REGISTERED,
            pushRegistrationResult(parseXml("<rss><error>0</error></rss>", "notify_token")))
    }
    @Test fun serverRejectsRegistration() {
        assertEquals(PushRegistration.REJECTED,
            pushRegistrationResult(parseXml("<rss><error>1</error></rss>", "notify_token")))
    }
    @Test fun unknownResultIsNotSuccess() {
        assertEquals(PushRegistration.UNAVAILABLE, pushRegistrationResult(emptyMap()))
        assertEquals(PushRegistration.UNAVAILABLE, pushRegistrationResult(mapOf("error" to "invalid")))
    }

    @Test fun tokenReadbackChecksCurrentSession() {
        val token = "example-test-token"
        fun fields(value: String) = parseXml("<rss><error>0</error><fcm_token>$value</fcm_token></rss>", "push_status")
        assertEquals(PushRegistration.VERIFIED, verifyPushRegistration(fields(token), token))
        assertEquals(PushRegistration.DIFFERENT, verifyPushRegistration(fields("other-token"), token))
        assertEquals(PushRegistration.NOT_SAVED, verifyPushRegistration(fields(""), token))
        assertEquals(PushRegistration.READBACK_UNAVAILABLE, verifyPushRegistration(mapOf("error" to "0"), token))
    }
}
