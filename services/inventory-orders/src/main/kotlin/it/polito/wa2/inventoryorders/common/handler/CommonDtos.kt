package it.polito.wa2.inventoryorders.common.handler

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.common.domain.Money
import it.polito.wa2.inventoryorders.common.domain.PriceTierId
import it.polito.wa2.inventoryorders.common.domain.Row
import it.polito.wa2.inventoryorders.common.domain.SeatNumber
import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SectorId
import it.polito.wa2.inventoryorders.common.domain.SessionId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.errors.FieldViolation
import it.polito.wa2.inventoryorders.errors.ValidationFailed
import java.math.BigDecimal
import java.util.UUID

/**
 * Builds a domain value from a value of the request: path, query, header or body.
 * The type decides: if its constructor refuses the value, the request gets a 422 on that field.
 * Every conversion of a request value calls it with the name given by its caller, the one that knows where the value is.
 */
fun <T> field(
    name: String,
    build: () -> T,
): T =
    try {
        build()
    } catch (ex: IllegalArgumentException) {
        throw ValidationFailed(listOf(FieldViolation(name, "invalid_format", ex.message ?: "invalid value")))
    }

// ---- CustomerId: the user of the X-User-Id header, until Keycloak is integrated ----

fun String.toCustomerId(name: String) = field(name) { CustomerId(UUID.fromString(this)) }

// ---- EventId, SessionId: strings in the contract ----

fun String.toEventId(name: String) = field(name) { EventId(toLong()) }

fun EventId.toDto() = value.toString()

fun String.toSessionId(name: String) = field(name) { SessionId(toLong()) }

fun SessionId.toDto() = value.toString()

// ---- SessionRef: an object in the body ----

data class SessionRefDto(
    val eventId: String,
    val sessionId: String,
)

/** Names each field inside the object, such as session.eventId. */
fun SessionRefDto.toSessionRef(name: String) = SessionRef(eventId.toEventId("$name.eventId"), sessionId.toSessionId("$name.sessionId"))

fun SessionRef.toDto() = SessionRefDto(eventId = eventId.toDto(), sessionId = sessionId.toDto())

// ---- SectorId, Row, SeatNumber: the parts of a seat ----

fun String.toSectorId(name: String) = field(name) { SectorId(toLong()) }

fun SectorId.toDto() = value.toString()

fun String.toRow(name: String) = field(name) { Row(this) }

fun Row.toDto() = value

fun Int.toSeatNumber(name: String) = field(name) { SeatNumber(this) }

fun SeatNumber.toDto() = value

// ---- SeatRef: an object in the body ----

data class SeatRefDto(
    val sectorId: String,
    val row: String,
    val number: Int,
)

/** Names each field inside the object, such as items[0].seat.row. */
fun SeatRefDto.toSeatRef(name: String) =
    SeatRef(sectorId.toSectorId("$name.sectorId"), row.toRow("$name.row"), number.toSeatNumber("$name.number"))

fun SeatRef.toDto() = SeatRefDto(sectorId.toDto(), row.toDto(), number.toDto())

// ---- PriceTierId: a string in the contract, only in the responses ----

fun PriceTierId.toDto() = value.toString()

// ---- Cents: a decimal string in the contract (ADR-0005) ----

/** 4500 cents become "45.00". */
fun Cents.toDto(): String = BigDecimal.valueOf(value, 2).toPlainString()

// ---- CurrencyCode: an ISO 4217 code in the contract ----

fun CurrencyCode.toDto() = value

// ---- Money: only in the responses ----

/** An amount in the responses: a decimal string and its currency (ADR-0005). */
data class MoneyDto(
    val amount: String,
    val currency: String,
)

fun Money.toDto() = MoneyDto(amount = cents.toDto(), currency = currency.toDto())
