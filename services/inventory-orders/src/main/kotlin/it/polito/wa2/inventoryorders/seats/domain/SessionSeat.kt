package it.polito.wa2.inventoryorders.seats.domain

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SessionSeatId
import java.time.Instant
import java.util.UUID

/** Token of a hold: new at every hold, sent as ETag and required by If-Match to release it (ADR-0006). */
data class HoldToken(val value: UUID) {
    override fun toString() = value.toString()

    companion object
}

/** A hold: who holds the seat, with which token, until when. */
data class Hold(
    val customer: CustomerId,
    val token: HoldToken,
    val expiresAt: Instant,
) {
    /** An expired hold counts as free, even before anyone releases it (ADR-0003). */
    fun isActiveAt(now: Instant): Boolean = expiresAt.isAfter(now)
}

/** A seat in a session, in one of its four states (ADR-0003). */
sealed interface SessionSeat {
    val id: SessionSeatId

    data class Free(override val id: SessionSeatId) : SessionSeat

    data class Held(override val id: SessionSeatId, val hold: Hold) : SessionSeat

    /** In a PENDING order: it does not expire and cannot be released until the payment ends (ADR-0003). */
    data class Ordered(override val id: SessionSeatId, val customer: CustomerId) : SessionSeat

    data class Sold(override val id: SessionSeatId) : SessionSeat

    /** Held by anyone, and not expired. */
    fun isHeldAt(now: Instant): Boolean =
        this is Held && hold.isActiveAt(now)

    /** This seat, if this customer holds it now; null otherwise. */
    fun heldBy(customer: CustomerId, now: Instant): Held? =
        if (this is Held && hold.customer == customer && hold.isActiveAt(now)) this else null

    /** In a PENDING order of this customer. */
    fun isOrderedBy(customer: CustomerId): Boolean =
        this is Ordered && this.customer == customer
}