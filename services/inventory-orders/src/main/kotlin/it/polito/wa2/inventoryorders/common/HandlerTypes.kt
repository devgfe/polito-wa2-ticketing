package it.polito.wa2.inventoryorders.common

import it.polito.wa2.inventoryorders.errors.FieldViolation
import it.polito.wa2.inventoryorders.errors.ValidationFailed
import java.math.BigDecimal
import java.util.UUID

/**
 * Builds a domain value from a value of the request: path, query, header or body.
 * The type decides: if its constructor refuses the value, the request gets a 422 on that field.
 * Every fromDto calls it with the name given by its caller, the one that knows where the value is.
 */
fun <T> field(name: String, build: () -> T): T =
    try {
        build()
    } catch (ex: IllegalArgumentException) {
        throw ValidationFailed(listOf(FieldViolation(name, "invalid_format", ex.message ?: "invalid value")))
    }

// ---- CustomerId: a UUID in the X-Customer-Id header, until Keycloak is integrated ----

fun CustomerId.Companion.fromDto(text: String, name: String) = field(name) { CustomerId(UUID.fromString(text)) }

// ---- SessionRef: identifiers are strings in the contract ----

data class SessionRefDto(val eventId: String, val sessionId: String)

fun SessionRef.Companion.fromDto(dto: SessionRefDto, name: String) = field(name) {
    SessionRef(EventId(dto.eventId.toLong()), SessionId(dto.sessionId.toLong()))
}

fun SessionRef.toDto() = SessionRefDto(eventId.value.toString(), sessionId.value.toString())

// ---- SeatRef: the sector identifier is a string in the contract ----

data class SeatRefDto(val sectorId: String, val row: String, val number: Int)

fun SeatRef.Companion.fromDto(dto: SeatRefDto, name: String) = field(name) {
    SeatRef(dto.sectorId.toLong(), dto.row, dto.number)
}

fun SeatRef.toDto() = SeatRefDto(sectorId.toString(), row, number)

// ---- Money: only in the responses ----

/** An amount in the responses: a decimal string and its currency (ADR-0005). */
data class MoneyDto(val amount: String, val currency: String)

/** 4500 cents become "45.00". */
fun Money.toDto() = MoneyDto(BigDecimal.valueOf(cents.value, 2).toPlainString(), currency.value)