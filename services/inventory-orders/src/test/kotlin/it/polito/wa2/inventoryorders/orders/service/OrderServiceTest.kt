package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.orders.domain.Holder
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.config.OrdersProperties
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.SeatNotHeld
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.NewOrderItem
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderState
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class OrderServiceTest {

    private lateinit var orderRepo: OrderRepository
    private lateinit var heldSeatRepo: HeldSeatRepository
    private lateinit var clock: Clock
    private lateinit var props: OrdersProperties
    private lateinit var orderService: OrderService

    private val fixedInstant = Instant.parse("2026-11-29T10:00:00Z")
    private val customerId = CustomerId(UUID.randomUUID())
    private val idempotencyKey = UUID.randomUUID()
    private val sessionRef = SessionRef(1L, 1L)

    @BeforeEach
    fun setUp() {
        orderRepo = mock(OrderRepository::class.java)
        heldSeatRepo = mock(HeldSeatRepository::class.java)
        clock = Clock.fixed(fixedInstant, ZoneId.of("UTC"))
        props = OrdersProperties(idempotencyKeyTtl = Duration.ofHours(24))
        orderService = OrderService(orderRepo, heldSeatRepo, clock, props)
    }

    @Test
    fun `getOrder throws NotFound when order does not exist`() {
        `when`(orderRepo.findById(99L)).thenReturn(null)

        assertThrows(NotFound::class.java) {
            orderService.getOrder(customerId, 99L)
        }
    }

    @Test
    fun `getOrder throws NotFound when order belongs to another customer`() {
        val otherCustomerId = CustomerId(UUID.randomUUID())
        val order = Order(
            id = 1L,
            session = sessionRef,
            customer = otherCustomerId,
            customerEmail = "other@example.com",
            currency = "EUR",
            orderedAt = fixedInstant,
            items = emptyList(),
            state = OrderState.Pending(null)
        )
        `when`(orderRepo.findById(1L)).thenReturn(order)

        assertThrows(NotFound::class.java) {
            orderService.getOrder(customerId, 1L)
        }
    }

    @Test
    fun `createOrder throws SeatNotHeld when seat is not held by customer`() {
        val seatRef = SeatRef(1L, "A", 1)
        val newOrderInput = NewOrder(
            session = sessionRef,
            customerEmail = "test@example.com",
            items = listOf(NewOrderItem(seatRef, Holder("John", "Doe")))
        )

        `when`(orderRepo.findByIdempotencyKey(customerId, idempotencyKey)).thenReturn(null)
        `when`(heldSeatRepo.lockHeldSeat(sessionRef, seatRef, customerId, fixedInstant)).thenReturn(null)

        assertThrows(SeatNotHeld::class.java) {
            orderService.createOrder(customerId, idempotencyKey, newOrderInput)
        }
    }
}
