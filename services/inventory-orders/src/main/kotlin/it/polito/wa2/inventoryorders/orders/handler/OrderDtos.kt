package it.polito.wa2.inventoryorders.orders.handler

import com.fasterxml.jackson.annotation.JsonInclude
import it.polito.wa2.inventoryorders.common.MAX_SEATS_PER_CUSTOMER
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SeatRefDto
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionRefDto
import it.polito.wa2.inventoryorders.common.toDto
import it.polito.wa2.inventoryorders.errors.FieldViolation
import it.polito.wa2.inventoryorders.errors.ValidationFailed
import it.polito.wa2.inventoryorders.orders.domain.Email
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.orders.domain.Money
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.NewOrderItem
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderCursor
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import it.polito.wa2.inventoryorders.orders.domain.PageLimit
import it.polito.wa2.inventoryorders.orders.service.OrderPage
import jakarta.validation.Valid
import jakarta.validation.constraints.Email as ValidEmail
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/** Identifiers are strings in the contract; here they must be a positive integer that fits a Long. */
private const val ID_PATTERN = "[1-9][0-9]{0,17}"
private const val ID_MESSAGE = "must be a positive integer"

// ---- Input: schema OrderInput ----
// Non-null fields: a missing field or a wrong type is a malformed request (400);
// a value that breaks a rule of the contract is an invalid field (422).

data class SessionRefInput(
    @field:Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) val eventId: String,
    @field:Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) val sessionId: String,
)

data class SeatRefInput(
    @field:Pattern(regexp = ID_PATTERN, message = ID_MESSAGE) val sectorId: String,
    @field:Size(min = 1, max = SeatRef.MAX_ROW_LENGTH) val row: String,
    @field:Min(1) val number: Int,
)

data class HolderInput(
    @field:Size(min = 1, max = Holder.MAX_NAME_LENGTH) val firstName: String,
    @field:Size(min = 1, max = Holder.MAX_NAME_LENGTH) val lastName: String,
)

data class OrderItemInput(
    @field:Valid val seat: SeatRefInput,
    @field:Valid val holder: HolderInput,
)

data class OrderInput(
    @field:Valid val session: SessionRefInput,
    @field:NotBlank @field:ValidEmail val customerEmail: String,      // @Email alone accepts ""
    @field:Size(min = 1, max = MAX_SEATS_PER_CUSTOMER) @field:Valid val items: List<OrderItemInput>,
)

/** Wire → domain. The same seat twice is an invalid field too (not_unique), reported on its second occurrence. */
fun OrderInput.toNewOrder(): NewOrder {
    val seen = mutableSetOf<SeatRefInput>()
    val duplicates = items.mapIndexedNotNull { i, item ->
        if (seen.add(item.seat)) null
        else FieldViolation("items[$i].seat", "not_unique", "seat listed more than once")
    }
    if (duplicates.isNotEmpty()) throw ValidationFailed(duplicates)

    return NewOrder(
        session = SessionRef(session.eventId.toLong(), session.sessionId.toLong()),
        customerEmail = Email(customerEmail),
        items = items.map {
            NewOrderItem(
                seat = SeatRef(it.seat.sectorId.toLong(), it.seat.row, it.seat.number),
                holder = Holder(it.holder.firstName, it.holder.lastName),
            )
        },
    )
}

// ---- Output: schemas Order and OrderPage ----

data class MoneyDto(val amount: String, val currency: String)

data class HolderDto(val firstName: String, val lastName: String)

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

/** Schema OrderPage: nextCursor is always present, null on the last page; limit is the size actually served. */
data class OrderPageResponse(val items: List<OrderResponse>, val nextCursor: String?, val limit: Int)

fun Money.toDto() = MoneyDto(toDecimalString(), currency.value)

fun Order.toResponse(): OrderResponse = when (val s = state) {
    is OrderState.Pending -> fields("PENDING").copy(paymentUrl = s.paymentUrl)
    is OrderState.Paid -> fields("PAID").copy(paidAt = s.paidAt)
    is OrderState.Failed -> fields("FAILED").copy(failedAt = s.failedAt, failureReason = s.reason.name)
    is OrderState.Cancelled -> fields("CANCELLED").copy(cancelledAt = s.cancelledAt, reason = s.reason)
}

/** The fields of OrderBase, common to every variant. */
private fun Order.fields(status: String) = OrderResponse(
    id = id.toString(),
    session = session.toDto(),
    status = status,
    orderedAt = orderedAt,
    customerEmail = customerEmail.value,
    total = total.toDto(),
    items = items.map {
        OrderItemResponse(
            seat = it.seat.toDto(),
            holder = HolderDto(it.holder.firstName, it.holder.lastName),
            price = Money(it.price, currency).toDto(),
        )
    },
)

fun OrderPage.toResponse(limit: PageLimit) =
    OrderPageResponse(orders.map { it.toResponse() }, next?.encode(), limit.value)

// ---- The opaque cursor: base64url of "orderedAt|id" ----

fun OrderCursor.encode(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString("$orderedAt|$id".toByteArray(Charsets.UTF_8))

/** A cursor sent back by the client; anything that is not one of ours is an invalid field (422). */
fun decodeCursor(cursor: String): OrderCursor {
    try {
        val parts = String(Base64.getUrlDecoder().decode(cursor), Charsets.UTF_8).split('|')
        require(parts.size == 2)
        return OrderCursor(Instant.parse(parts[0]), parts[1].toLong())
    } catch (ex: IllegalArgumentException) {       // bad base64, wrong shape, id not a number or < 1
        throw invalidCursor()
    } catch (ex: DateTimeParseException) {         // orderedAt not an instant
        throw invalidCursor()
    }
}

private fun invalidCursor() =
    ValidationFailed(listOf(FieldViolation("cursor", "invalid_format", "not a cursor of this API")))