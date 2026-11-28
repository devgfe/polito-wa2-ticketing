package it.polito.wa2.inventoryorders.orders.domain

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.MAX_SEATS_PER_CUSTOMER
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import java.math.BigDecimal
import java.time.Instant

/** ISO 4217 code of a currency. */
data class CurrencyCode(val value: String) {
    init {
        require(PATTERN.matches(value)) { "currency must be three capital letters" }
    }

    override fun toString() = value

    private companion object {
        val PATTERN = Regex("[A-Z]{3}")     // compiled once, not at every construction
    }
}

/** An amount in cents of a currency: an integer, never negative, never floating point (ADR-0005). */
data class Cents(val value: Long) {
    init {
        require(value >= 0) { "an amount cannot be negative" }
    }
}

/** An amount of money: cents and their currency (ADR-0005). */
data class Money(val cents: Cents, val currency: CurrencyCode) {
    /** The decimal string of the wire: 4500 → "45.00" (ADR-0005; two decimals, as EUR). */
    fun toDecimalString(): String = BigDecimal.valueOf(cents.value, 2).toPlainString()
}

/** E-mail address of the customer (schema Email); the handler checks its full format with @Email. */
data class Email(val value: String) {
    init {
        require('@' in value) { "an e-mail address must contain @" }
    }

    override fun toString() = value
}

/** Who will use the ticket of a seat (schemas FirstName, LastName). */
data class Holder(val firstName: String, val lastName: String) {
    init {
        require(firstName.length in 1..MAX_NAME_LENGTH) { "firstName must have 1 to $MAX_NAME_LENGTH characters" }
        require(lastName.length in 1..MAX_NAME_LENGTH) { "lastName must have 1 to $MAX_NAME_LENGTH characters" }
    }

    companion object {
        const val MAX_NAME_LENGTH = 100     // openapi.yaml, FirstName and LastName
    }
}

/** One seat of an order. */
data class OrderItem(val seat: SeatRef, val holder: Holder, val price: Cents)

/** Why an order was never paid (schema OrderFailureReason). */
enum class FailureReason { HOLD_EXPIRED, PAYMENT_DECLINED, PAYMENT_EXPIRED }

/** The state of an order, with the data that only that state has. */
sealed interface OrderState {
    /** Waiting for the payment; paymentUrl is null until createPayment answers (ADR-0004). */
    data class Pending(val paymentUrl: String?) : OrderState

    data class Paid(val paidAt: Instant) : OrderState

    data class Failed(val failedAt: Instant, val reason: FailureReason) : OrderState

    data class Cancelled(val paidAt: Instant, val cancelledAt: Instant, val reason: String) : OrderState {
        init {
            require(reason.length in 1..MAX_REASON_LENGTH) { "reason must have 1 to $MAX_REASON_LENGTH characters" }
        }

        companion object {
            const val MAX_REASON_LENGTH = 500   // openapi.yaml, Reason
        }
    }
}

/** An order: the seats of one session bought by one customer (ADR-0005). */
data class Order(
    val id: Long,
    val session: SessionRef,
    val customer: CustomerId,
    val customerEmail: Email,
    val currency: CurrencyCode,
    val orderedAt: Instant,
    val items: List<OrderItem>,
    val state: OrderState,
) {
    init {
        require(id >= 1) { "id must be at least 1" }
    }

    val total: Money get() = Money(Cents(items.sumOf { it.price.value }), currency)
}

/**
 * An order ready to be saved: everything but the id, which the database generates,
 * and the currency, which comes from the event like the venue (ADR-0003).
 * A new order is always PENDING, without a payment link yet.
 */
data class OrderDraft(
    val session: SessionRef,
    val customer: CustomerId,
    val customerEmail: Email,
    val orderedAt: Instant,
    val items: List<OrderItem>,
)

/** The input of createOrder: 1 to MAX_SEATS_PER_CUSTOMER different seats of one session (ADR-0003). */
data class NewOrder(val session: SessionRef, val customerEmail: Email, val items: List<NewOrderItem>) {
    init {
        require(items.size in 1..MAX_SEATS_PER_CUSTOMER) { "an order has 1 to $MAX_SEATS_PER_CUSTOMER seats" }
        require(items.map { it.seat }.distinct().size == items.size) { "a seat is listed more than once" }
    }
}

data class NewOrderItem(val seat: SeatRef, val holder: Holder)

/** Position in the list of orders of a customer, newest first: the last order of the previous page. */
data class OrderCursor(val orderedAt: Instant, val id: Long) {
    init {
        require(id >= 1) { "id must be at least 1" }
    }
}

/** How many orders a page has: at least 1, at most MAX; a larger request is clamped to MAX (openapi.yaml, Limit). */
data class PageLimit(val value: Int) {
    init {
        require(value in 1..MAX) { "a page has 1 to $MAX items" }
    }

    companion object {
        const val DEFAULT = 20              // openapi.yaml, PageLimit default
        const val MAX = 200                 // openapi.yaml, Limit: "at most 200"

        /** The limit asked by the client, clamped to MAX; below 1 the constructor throws. */
        fun clamped(requested: Int) = PageLimit(minOf(requested, MAX))
    }
}
