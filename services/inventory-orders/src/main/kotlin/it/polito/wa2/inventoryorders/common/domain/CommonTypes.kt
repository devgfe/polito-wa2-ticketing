package it.polito.wa2.inventoryorders.common.domain

import java.util.UUID

/** Customer, as identified by Keycloak. */
data class CustomerId(
    val value: UUID,
) {
    override fun toString() = value.toString()
}

/** Event identifier: a positive integer. */
data class EventId(
    val value: Long,
) {
    init {
        require(value >= 1) { "eventId must be at least 1" }
    }

    override fun toString() = value.toString()
}

/** Session identifier: a positive integer. */
data class SessionId(
    val value: Long,
) {
    init {
        require(value >= 1) { "sessionId must be at least 1" }
    }

    override fun toString() = value.toString()
}

/** Price tier identifier: a positive integer. */
data class PriceTierId(
    val value: Long,
) {
    init {
        require(value >= 1) { "priceTierId must be at least 1" }
    }

    override fun toString() = value.toString()
}

/** A session of an event. */
data class SessionRef(
    val eventId: EventId,
    val sessionId: SessionId,
) {
    override fun toString() = "event $eventId session $sessionId"
}

/** Sector identifier: a positive integer. */
data class SectorId(
    val value: Long,
) {
    init {
        require(value >= 1) { "sectorId must be at least 1" }
    }

    override fun toString() = value.toString()
}

/** Row of a sector, such as F. */
data class Row(
    val value: String,
) {
    init {
        require(value.length in 1..MAX_LENGTH) { "row must have 1 to $MAX_LENGTH characters" }
    }

    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 10
    }
}

/** Number of a seat in its row: a positive integer. */
data class SeatNumber(
    val value: Int,
) {
    init {
        require(value >= 1) { "number must be at least 1" }
    }

    override fun toString() = value.toString()
}

/** A seat of the venue: sector, row and number. */
data class SeatRef(
    val sectorId: SectorId,
    val row: Row,
    val number: SeatNumber,
) : Comparable<SeatRef> {
    /** Seats are always locked in this order, so two requests never deadlock. */
    override fun compareTo(other: SeatRef): Int = compareValuesBy(this, other, { it.sectorId.value }, { it.row.value }, { it.number.value })

    override fun toString() = "$sectorId/$row$number"
}

/** A seat in a session: one row of session_seat. The venue comes from the event (ADR-0003). */
data class SessionSeatId(
    val session: SessionRef,
    val seat: SeatRef,
)

/** The most seats a customer can hold in a session, and buy in one order (ADR-0003). */
const val MAX_SEATS_PER_CUSTOMER = 4

/** ISO 4217 currency code, such as EUR. */
data class CurrencyCode(
    val value: String,
) {
    init {
        require(PATTERN.matches(value)) { "currency must be three capital letters" }
    }

    override fun toString() = value

    private companion object {
        val PATTERN = Regex("[A-Z]{3}")
    }
}

/** An amount in cents: never negative, never floating point (ADR-0005). */
data class Cents(
    val value: Long,
) {
    init {
        require(value >= 0) { "an amount cannot be negative" }
    }

    override fun toString() = value.toString()
}

/** An amount of money in a currency. */
data class Money(
    val cents: Cents,
    val currency: CurrencyCode,
)
