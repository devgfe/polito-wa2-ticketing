package it.polito.wa2.inventoryorders.seats.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.common.service.CustomerLock
import it.polito.wa2.inventoryorders.config.SeatsProperties
import it.polito.wa2.inventoryorders.errors.HoldChanged
import it.polito.wa2.inventoryorders.errors.HoldLimitReached
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.SalesClosed
import it.polito.wa2.inventoryorders.errors.SeatTaken
import it.polito.wa2.inventoryorders.seat
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Queries are stubbed and the result is asserted; only markHeld, the command that takes the seat, is verified. */
@Tag("unit")
class HoldServiceTest {
    private val seats = mockk<SessionSeatRepository>()
    private val seatService = mockk<SeatService>()
    private val customerLock = mockk<CustomerLock>(relaxUnitFun = true)

    private val now = Instant.parse("2026-12-06T10:00:00Z")
    private val props = SeatsProperties(maxHoldsPerSession = 4, holdTtl = Duration.ofMinutes(10))
    private val service = HoldService(seats, seatService, customerLock, Clock.fixed(now, ZoneOffset.UTC), props)

    /** The seat of every test: F1. */
    private val id = seat(1)
    private val token = HoldToken(UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"))
    private val otherToken = HoldToken(UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))

    /** A hold of Anna that is still active at now. */
    private val annaHolds = SeatState.Held(ANNA, token, now.plusSeconds(60))

    // ---- placeHold ----

    @Test
    fun `closed sales give 409 and hold nothing`() {
        every { seats.isOnSale(id.session, now) } returns false

        assertThatThrownBy { service.placeHold(id, ANNA) }.isInstanceOf(SalesClosed::class.java)
        verify(exactly = 0) { seatService.markHeld(any(), any(), any(), any()) }
    }

    @Test
    fun `the limit reached gives 409 and holds nothing`() {
        every { seats.isOnSale(id.session, now) } returns true
        every { seats.countHeldOrOrdered(ANNA, id.session, id.seat, now) } returns 4

        assertThatThrownBy { service.placeHold(id, ANNA) }.isInstanceOf(HoldLimitReached::class.java)
        verify(exactly = 0) { seatService.markHeld(any(), any(), any(), any()) }
    }

    @Test
    fun `a free seat is held for the hold duration - 201`() {
        salesOpenAndNothingHeld()
        every { seatService.markHeld(id, ANNA, now, any()) } returns annaHolds

        assertThat(service.placeHold(id, ANNA)).isInstanceOf(PlaceHoldResult.Placed::class.java)
        verify { seatService.markHeld(id, ANNA, now, now.plus(props.holdTtl)) }
    }

    @Test
    fun `a seat already held by the caller gives 200`() {
        salesOpenAndNothingHeld()
        every { seatService.markHeld(id, ANNA, now, any()) } returns null
        every { seats.find(id) } returns SessionSeat(id, annaHolds)

        assertThat(service.placeHold(id, ANNA)).isInstanceOf(PlaceHoldResult.AlreadyHeld::class.java)
    }

    @Test
    fun `a seat in an order is taken`() {
        salesOpenAndNothingHeld()
        every { seatService.markHeld(id, ANNA, now, any()) } returns null
        every { seats.find(id) } returns SessionSeat(id, SeatState.Ordered)

        assertThatThrownBy { service.placeHold(id, ANNA) }.isInstanceOf(SeatTaken::class.java)
    }

    // ---- getHold ----

    @Test
    fun `getHold finds only an active hold - at the expiry or in an order it gives 404`() {
        every { seats.find(id) } returns SessionSeat(id, SeatState.Held(ANNA, token, now.plusSeconds(1)))
        assertThatCode { service.getHold(id, ANNA) }.doesNotThrowAnyException()

        every { seats.find(id) } returns SessionSeat(id, SeatState.Held(ANNA, token, now))
        assertThatThrownBy { service.getHold(id, ANNA) }.isInstanceOf(NotFound::class.java)

        every { seats.find(id) } returns SessionSeat(id, SeatState.Ordered)
        assertThatThrownBy { service.getHold(id, ANNA) }.isInstanceOf(NotFound::class.java)
    }

    // ---- releaseHold ----

    @Test
    fun `release with an old token gives 412 - on a seat in an order it gives 204`() {
        every { seatService.releaseHeld(id, ANNA, token, now) } returns false

        every { seats.find(id) } returns SessionSeat(id, SeatState.Held(ANNA, otherToken, now.plusSeconds(60)))
        assertThatThrownBy { service.releaseHold(id, ANNA, token) }.isInstanceOf(HoldChanged::class.java)

        every { seats.find(id) } returns SessionSeat(id, SeatState.Ordered)
        assertThatCode { service.releaseHold(id, ANNA, token) }.doesNotThrowAnyException()
    }

    /** Sales open, and no seat of Anna counted yet. */
    private fun salesOpenAndNothingHeld() {
        every { seats.isOnSale(id.session, now) } returns true
        every { seats.countHeldOrOrdered(ANNA, id.session, id.seat, now) } returns 0
    }
}
