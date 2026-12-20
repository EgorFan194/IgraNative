package ru.igranative.client

import org.junit.Assert.assertEquals
import org.junit.Test

class PaymentVisitTest {
    @Test fun onlyOpenedBrowserReturningTriggersRefresh() {
        assertEquals(PaymentVisit.IDLE, PaymentVisit.IDLE.pause().resume())
        assertEquals(PaymentVisit.OPENING, PaymentVisit.OPENING.resume())
        assertEquals(PaymentVisit.AWAY, PaymentVisit.OPENING.pause())
        assertEquals(PaymentVisit.RETURNED, PaymentVisit.OPENING.pause().resume())
        assertEquals(PaymentVisit.RETURNED, PaymentVisit.RETURNED.pause().resume())
    }
}
