package it.polito.wa2.inventoryorders

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.common.domain.Row
import it.polito.wa2.inventoryorders.common.domain.SeatNumber
import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SectorId
import it.polito.wa2.inventoryorders.common.domain.SessionId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import java.util.UUID

// The values shared by the tests. They match test-data.sql: event 1, session 1, seats F1 to F10 of sector 1.

val ANNA = CustomerId(UUID.fromString("11111111-1111-1111-1111-111111111111"))
val BEN = CustomerId(UUID.fromString("22222222-2222-2222-2222-222222222222"))

/** The organizer of event 1. */
val ORGANIZER = OrganizerId(UUID.fromString("33333333-3333-3333-3333-333333333333"))

val SESSION = SessionRef(EventId(1), SessionId(1))

/** Seat F<number> of session 1. */
fun seat(number: Int) = SessionSeatId(SESSION, SeatRef(SectorId(1), Row("F"), SeatNumber(number)))
