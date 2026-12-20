package ru.igranative.client

/** A browser visit is not a payment result; only returning triggers a read-only refresh. */
internal enum class PaymentVisit {
    IDLE, OPENING, AWAY, RETURNED;

    fun pause(): PaymentVisit = if (this == OPENING) AWAY else this
    fun resume(): PaymentVisit = if (this == AWAY) RETURNED else this
}
