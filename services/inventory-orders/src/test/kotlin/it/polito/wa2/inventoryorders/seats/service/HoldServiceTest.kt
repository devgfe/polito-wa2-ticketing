package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionSeatId
import it.polito.wa2.inventoryorders.config.SeatsProperties
import it.polito.wa2.inventoryorders.errors.HoldChanged
import it.polito.wa2.inventoryorders.errors.HoldLimitReached
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.SalesClosed
import it.polito.wa2.inventoryorders.errors.SeatTaken
import it.polito.wa2.inventoryorders.seats.domain.Hold
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class HoldServiceTest {

    private lateinit var seatsRepo: SessionSeatRepository
    private lateinit var clock: Clock
    private lateinit var props: SeatsProperties
    private lateinit var holdService: HoldService

    private val fixedInstant = Instant.parse("2026-11-29T10:00:00Z")
    private val sessionRef = SessionRef(1L, 1L)
    private val seatRef = SeatRef(1L, "A", 1)
    private val sessionSeatId = SessionSeatId(sessionRef, seatRef)
    private val customerId = CustomerId(UUID.randomUUID())
    private val token = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        seatsRepo = mock(SessionSeatRepository::class.java)
        clock = Clock.fixed(fixedInstant, ZoneId.of("UTC"))
        props = SeatsProperties(maxHoldsPerSession = 4, holdTtl = Duration.ofMinutes(10))
        holdService = HoldService(seatsRepo, clock, props)
    }

    @Test
    fun `placeHold succeeds when seat is free and sales open`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(true)
        `when`(seatsRepo.countActiveHolds(customerId, sessionRef, seatRef, fixedInstant)).thenReturn(0)

        val expectedHold = SessionSeat.Held(sessionSeatId, Hold(customerId, token, fixedInstant.plus(Duration.ofMinutes(10))))
        `when`(seatsRepo.tryHold(sessionSeatId, customerId, props.holdTtl)).thenReturn(expectedHold)

        val result = holdService.placeHold(sessionSeatId, customerId)

        assertTrue(result.created)
        assertEquals(expectedHold, result.seat)
        verify(seatsRepo).tryHold(sessionSeatId, customerId, props.holdTtl)
    }

    @Test
    fun `placeHold throws NotFound when session does not exist`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(null)

        assertThrows(NotFound::class.java) {
            holdService.placeHold(sessionSeatId, customerId)
        }
    }

    @Test
    fun `placeHold throws SalesClosed when sales are closed`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(false)

        assertThrows(SalesClosed::class.java) {
            holdService.placeHold(sessionSeatId, customerId)
        }
    }

    @Test
    fun `placeHold throws HoldLimitReached when limit is exceeded`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(true)
        `when`(seatsRepo.countActiveHolds(customerId, sessionRef, seatRef, fixedInstant)).thenReturn(4)

        assertThrows(HoldLimitReached::class.java) {
            holdService.placeHold(sessionSeatId, customerId)
        }
    }

    @Test
    fun `placeHold returns created false when seat already held by same customer`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(true)
        `when`(seatsRepo.countActiveHolds(customerId, sessionRef, seatRef, fixedInstant)).thenReturn(0)
        `when`(seatsRepo.tryHold(sessionSeatId, customerId, props.holdTtl)).thenReturn(null)

        val existingHold = SessionSeat.Held(sessionSeatId, Hold(customerId, token, fixedInstant.plus(Duration.ofMinutes(5))))
        `when`(seatsRepo.find(sessionSeatId)).thenReturn(existingHold)

        val result = holdService.placeHold(sessionSeatId, customerId)

        assertFalse(result.created)
        assertEquals(existingHold, result.seat)
    }

    @Test
    fun `placeHold throws SeatTaken when taken by another customer`() {
        `when`(seatsRepo.isOnSale(sessionRef, fixedInstant)).thenReturn(true)
        `when`(seatsRepo.countActiveHolds(customerId, sessionRef, seatRef, fixedInstant)).thenReturn(0)
        `when`(seatsRepo.tryHold(sessionSeatId, customerId, props.holdTtl)).thenReturn(null)

        val otherCustomerHold = SessionSeat.Held(sessionSeatId, Hold(CustomerId(UUID.randomUUID()), token, fixedInstant.plus(Duration.ofMinutes(5))))
        `when`(seatsRepo.find(sessionSeatId)).thenReturn(otherCustomerHold)

        assertThrows(SeatTaken::class.java) {
            holdService.placeHold(sessionSeatId, customerId)
        }
    }

    @Test
    fun `releaseHold succeeds when token matches`() {
        `when`(seatsRepo.release(sessionSeatId, customerId, token)).thenReturn(true)

        assertDoesNotThrow {
            holdService.releaseHold(sessionSeatId, customerId, token)
        }
        verify(seatsRepo).release(sessionSeatId, customerId, token)
    }

    @Test
    fun `releaseHold throws HoldChanged when token differs and seat is still held`() {
        `when`(seatsRepo.release(sessionSeatId, customerId, token)).thenReturn(false)

        val newerHold = SessionSeat.Held(sessionSeatId, Hold(CustomerId(UUID.randomUUID()), UUID.randomUUID(), fixedInstant.plus(Duration.ofMinutes(5))))
        `when`(seatsRepo.find(sessionSeatId)).thenReturn(newerHold)

        assertThrows(HoldChanged::class.java) {
            holdService.releaseHold(sessionSeatId, customerId, token)
        }
    }
}
