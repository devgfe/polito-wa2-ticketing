package it.polito.wa2.inventoryorders.orders.handler

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.inventoryorders.common.Money
import it.polito.wa2.inventoryorders.common.MoneyDto
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SeatRefDto
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionRefDto
import it.polito.wa2.inventoryorders.common.field
import it.polito.wa2.inventoryorders.common.fromDto
import it.polito.wa2.inventoryorders.common.toDto
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.NewOrderItem
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.service.OrderCursor
import it.polito.wa2.inventoryorders.orders.service.OrderPage
import it.polito.wa2.inventoryorders.orders.service.PageLimit
import java.time.Instant
import java.util.Base64
import java.util.UUID

// ---- Holder: in the requests and in the responses ----

data class HolderDto(val firstName: String, val lastName: String)

fun Holder.Companion.fromDto(dto: HolderDto, name: String) = field(name) { Holder(dto.firstName, dto.lastName) }

fun Holder.toDto() = HolderDto(firstName, lastName)

// ---- Email: a string in the body ----

fun Email.Companion.fromDto(text: String, name: String) = field(name) { Email(text) }

// ---- NewOrder: schema OrderInput, only in the requests ----

data class OrderItemInput(val seat: SeatRefDto, val holder: HolderDto)

data class OrderInput(val session: SessionRefDto, val customerEmail: String, val items: List<OrderItemInput>)

/** The body of createOrder. It is the root of the body, so it names each field by its path, such as items[0].seat. */
fun NewOrder.Companion.fromDto(dto: OrderInput): NewOrder {
    val session = SessionRef.fromDto(dto.session, "session")
    val email = Email.fromDto(dto.customerEmail, "customerEmail")
    val items = dto.items.mapIndexed { i, item ->
        NewOrderItem(
            seat = SeatRef.fromDto(item.seat, "items[$i].seat"),
            holder = Holder.fromDto(item.holder, "items[$i].holder"),
        )
    }
    return field("items") { NewOrder(session, email, items) }     // 1 to 4 seats, all different
}

// ---- IdempotencyKey: a UUID in the Idempotency-Key header ----

fun IdempotencyKey.Companion.fromDto(text: String, name: String) = field(name) { IdempotencyKey(UUID.fromString(text)) }

// ---- PageLimit: the limit query parameter and the limit of a page ----

/** Absent: the default. Above the maximum: lowered to it. Below 1: refused by PageLimit. */
fun PageLimit.Companion.fromDto(limit: Int?, name: String) = field(name) { PageLimit(minOf(limit ?: DEFAULT, MAX)) }

fun PageLimit.toDto() = value

// ---- OrderCursor: an opaque string, base64url of "orderedAt|id" ----

fun OrderCursor.Companion.fromDto(text: String, name: String): OrderCursor = field(name) {
    try {
        val parts = String(Base64.getUrlDecoder().decode(text), Charsets.UTF_8).split('|')
        require(parts.size == 2)
        OrderCursor(Instant.parse(parts[0]), OrderId(parts[1].toLong()))
    } catch (ex: RuntimeException) {           // not base64, wrong shape, not an instant, not an id
        throw IllegalArgumentException("not a cursor of this API")
    }
}

fun OrderCursor.toDto(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString("$orderedAt|${id.value}".toByteArray(Charsets.UTF_8))

// ---- Order: schemas Order and OrderPage, only in the responses ----

data class OrderItemResponse(val seat: SeatRefDto, val holder: HolderDto, val price: MoneyDto)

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
    val paymentUrl: String? = null,
    val paidAt: Instant? = null,
    val failedAt: Instant? = null,
    val failureReason: String? = null,
    val cancelledAt: Instant? = null,
    val reason: String? = null,
)

fun Order.toDto(): OrderResponse = when (val s = state) {
    is OrderState.Pending -> fields("PENDING").copy(paymentUrl = s.paymentUrl)
    is OrderState.Paid -> fields("PAID").copy(paidAt = s.paidAt)
    is OrderState.Failed -> fields("FAILED").copy(failedAt = s.failedAt, failureReason = s.reason.name)
    is OrderState.Cancelled -> fields("CANCELLED").copy(cancelledAt = s.cancelledAt, reason = s.reason)
}

/** The fields common to every status. */
private fun Order.fields(status: String) = OrderResponse(
    id = id.value.toString(),
    session = session.toDto(),
    status = status,
    orderedAt = orderedAt,
    customerEmail = customerEmail.value,
    total = total.toDto(),
    items = items.map {
        OrderItemResponse(
            seat = it.seat.toDto(),
            holder = it.holder.toDto(),
            price = Money(it.price, currency).toDto(),
        )
    },
)

/** Schema OrderPage: nextCursor is null on the last page; limit is the page size actually used. */
data class OrderPageResponse(val items: List<OrderResponse>, val nextCursor: String?, val limit: Int)

fun OrderPage.toDto(limit: PageLimit) = OrderPageResponse(
    orders.map { it.toDto() },
    next?.toDto(),
    limit.toDto()
)