package it.polito.wa2.inventoryorders.orders.handler

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.Money
import it.polito.wa2.inventoryorders.common.handler.MoneyDto
import it.polito.wa2.inventoryorders.common.handler.SeatRefDto
import it.polito.wa2.inventoryorders.common.handler.SessionRefDto
import it.polito.wa2.inventoryorders.common.handler.field
import it.polito.wa2.inventoryorders.common.handler.toDto
import it.polito.wa2.inventoryorders.common.handler.toSeatRef
import it.polito.wa2.inventoryorders.common.handler.toSessionRef
import it.polito.wa2.inventoryorders.orders.domain.CancellationReason
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.NewOrderItem
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderItem
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.service.OrderCursor
import it.polito.wa2.inventoryorders.orders.service.OrderPage
import it.polito.wa2.inventoryorders.orders.service.PageLimit
import java.net.URI
import java.time.Instant
import java.util.Base64
import java.util.UUID

// ---- OrderId: a string in the contract, in the path and in the responses ----

fun String.toOrderId(name: String) = field(name) { OrderId(toLong()) }

fun OrderId.toDto() = value.toString()

// ---- Email: a string in the body ----

fun String.toEmail(name: String) = field(name) { Email(this) }

fun Email.toDto() = value

// ---- Holder: in the requests and in the responses ----

data class HolderDto(
    val firstName: String,
    val lastName: String,
)

fun HolderDto.toHolder(name: String) = field(name) { Holder(firstName, lastName) }

fun Holder.toDto() = HolderDto(firstName, lastName)

// ---- NewOrder: schema OrderInput, only in the requests ----

data class OrderItemInput(
    val seat: SeatRefDto,
    val holder: HolderDto,
)

data class OrderInput(
    val session: SessionRefDto,
    val customerEmail: String,
    val items: List<OrderItemInput>,
)

/** The body of createOrder. It is the root of the body, so it names each field by its path, such as items[0].seat. */
fun OrderInput.toNewOrder(): NewOrder {
    val sessionRef = session.toSessionRef("session")
    val email = customerEmail.toEmail("customerEmail")
    val newItems =
        items.mapIndexed { i, item ->
            NewOrderItem(
                seat = item.seat.toSeatRef("items[$i].seat"),
                holder = item.holder.toHolder("items[$i].holder"),
            )
        }
    return field("items") { NewOrder(sessionRef, email, newItems) } // 1 to 4 seats, all different
}

// ---- IdempotencyKey: a UUID in the Idempotency-Key header ----

fun String.toIdempotencyKey(name: String) = field(name) { IdempotencyKey(UUID.fromString(this)) }

// ---- CancellationReason: schema CancellationInput in the request, a string in the responses ----

data class CancellationInput(
    val reason: String,
)

/** The body of cancelOrder. It is the root of the body, so it names its field. */
fun CancellationInput.toCancellationReason() = field("reason") { CancellationReason(reason) }

fun CancellationReason.toDto() = value

// ---- FailureReason: schema OrderFailureReason, only in the responses ----

fun FailureReason.toDto() = name

// ---- PageLimit: the limit query parameter and the limit of a page ----

/** Absent: the default. Above the maximum: lowered to it. Below 1: refused by PageLimit. */
fun Int?.toPageLimit(name: String) = field(name) { PageLimit(minOf(this ?: PageLimit.DEFAULT, PageLimit.MAX)) }

fun PageLimit.toDto() = value

// ---- OrderCursor: an opaque string, base64url of "orderedAt|id" ----

fun String.toOrderCursor(name: String): OrderCursor =
    field(name) {
        try {
            val parts = String(Base64.getUrlDecoder().decode(this), Charsets.UTF_8).split('|')
            require(parts.size == 2)
            OrderCursor(Instant.parse(parts[0]), OrderId(parts[1].toLong()))
        } catch (_: RuntimeException) {
            // not base64, wrong shape, not an instant, not an id
            throw IllegalArgumentException("not a cursor of this API")
        }
    }

fun OrderCursor.toDto(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString("$orderedAt|${id.value}".toByteArray(Charsets.UTF_8))

// ---- OrderItem: schema OrderItem, only in the responses ----

data class OrderItemResponse(
    val seat: SeatRefDto,
    val holder: HolderDto,
    val price: MoneyDto,
)

/** The price is in the currency of the order. */
fun OrderItem.toDto(currency: CurrencyCode) =
    OrderItemResponse(
        seat = seat.toDto(),
        holder = holder.toDto(),
        price = Money(price, currency).toDto(),
    )

// ---- Order: schema Order, only in the responses ----

/** Schema Order: one variant per status; the fields of the other variants are left out. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class OrderResponse(
    val id: String,
    val session: SessionRefDto,
    val status: String,
    val orderedAt: Instant,
    val customerEmail: String,
    val total: MoneyDto,
    val items: List<OrderItemResponse>,
    val paymentUrl: URI? = null,
    val paidAt: Instant? = null,
    val failedAt: Instant? = null,
    val failureReason: String? = null,
    val cancelledAt: Instant? = null,
    val reason: String? = null,
)

fun Order.toDto(): OrderResponse =
    when (val s = state) {
        is OrderState.Pending -> fields("PENDING").copy(paymentUrl = s.paymentUrl)
        is OrderState.Paid -> fields("PAID").copy(paidAt = s.paidAt)
        is OrderState.Failed -> fields("FAILED").copy(failedAt = s.failedAt, failureReason = s.reason.toDto())
        is OrderState.Cancelled -> fields("CANCELLED").copy(cancelledAt = s.cancelledAt, reason = s.reason.toDto())
    }

/** The fields common to every status. */
private fun Order.fields(status: String) =
    OrderResponse(
        id = id.toDto(),
        session = session.toDto(),
        status = status,
        orderedAt = orderedAt,
        customerEmail = customerEmail.toDto(),
        total = total.toDto(),
        items = items.map { it.toDto(currency) },
    )

// ---- OrderPage: schema OrderPage, only in the responses ----

/** nextCursor is null on the last page; limit is the page size actually used. */
data class OrderPageResponse(
    val items: List<OrderResponse>,
    val nextCursor: String?,
    val limit: Int,
)

fun OrderPage.toDto(limit: PageLimit) =
    OrderPageResponse(
        items = orders.map { it.toDto() },
        nextCursor = next?.toDto(),
        limit = limit.toDto(),
    )
