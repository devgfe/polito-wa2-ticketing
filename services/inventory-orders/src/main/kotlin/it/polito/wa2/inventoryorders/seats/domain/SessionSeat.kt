package it.polito.wa2.inventoryorders.seats.domain

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import java.time.Instant
import java.util.UUID

/** Token of a hold: new at every hold, sent as ETag and required by If-Match to release it (ADR-0006). */
data class HoldToken(
    val value: UUID,
) {
    override fun toString() = value.toString()
}

/** The state of a session seat, with the data of that state (ADR-0003). */
sealed interface SeatState {
    data object Free : SeatState

    /** Held by a customer until expiresAt, with a token that changes at every new hold (ADR-0006). */
    data class Held(
        val customer: CustomerId,
        val token: HoldToken,
        val expiresAt: Instant,
    ) : SeatState {
        /** An expired hold counts as free, even before anyone releases it (ADR-0003). */
        fun isActiveAt(now: Instant): Boolean = expiresAt.isAfter(now)
    }

    /** In a PENDING order: it neither expires nor can be released until the payment ends (ADR-0003). */
    data object Ordered : SeatState

    data object Sold : SeatState
}

/** A seat in a session, in its current state (ADR-0003). */
data class SessionSeat(
    val id: SessionSeatId,
    val state: SeatState,
) {
    /** Held by this customer, and not expired. */
    fun isHeldBy(
        customer: CustomerId,
        now: Instant,
    ): Boolean = state is SeatState.Held && state.customer == customer && state.isActiveAt(now)

    /** Held by this customer, not expired, but with another token. */
    fun isHeldWithOtherToken(
        customer: CustomerId,
        token: HoldToken,
        now: Instant,
    ): Boolean = state is SeatState.Held && state.token != token && isHeldBy(customer, now)
}
