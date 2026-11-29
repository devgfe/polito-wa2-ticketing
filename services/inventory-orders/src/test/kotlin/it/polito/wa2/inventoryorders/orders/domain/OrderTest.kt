package it.polito.wa2.inventoryorders.orders.domain

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class OrderTest {

    @Test
    fun `Money requires non-negative cents`() {
        val money = Money(100L, "EUR")
        assertEquals(100L, money.cents)
        assertEquals("EUR", money.currency)

        assertThrows(IllegalArgumentException::class.java) {
            Money(-1L, "EUR")
        }
    }

    @Test
    fun `Money requires ISO 4217 currency code`() {
        assertThrows(IllegalArgumentException::class.java) {
            Money(100L, "eur") // lowercase
        }
        assertThrows(IllegalArgumentException::class.java) {
            Money(100L, "EURUSD") // too long
        }
    }

    @Test
    fun `toDecimalString formats cents correctly`() {
        val money = Money(4500L, "EUR")
        assertEquals("45.00", money.toDecimalString())
    }

    @Test
    fun `Holder requires 1-100 char names`() {
        val holder = Holder("John", "Doe")
        assertEquals("John", holder.firstName)

        assertThrows(IllegalArgumentException::class.java) {
            Holder("", "Doe") // empty
        }
        assertThrows(IllegalArgumentException::class.java) {
            Holder("A".repeat(101), "Doe") // too long
        }
    }

    @Test
    fun `NewOrder requires 1-4 seats`() {
        val session = SessionRef(1L, 2L)
        val customerEmail = "test@example.com"

        // 1 seat:
        val oneSeat = NewOrder(
            session,
            customerEmail,
            listOf(NewOrderItem(SeatRef(1L, "A", 1), Holder("A", "B")))
        )
        assertEquals(1, oneSeat.items.size)

        // 5 seats (too many):
        assertThrows(IllegalArgumentException::class.java) {
            NewOrder(
                session,
                customerEmail,
                (1..5).map {
                    NewOrderItem(SeatRef(1L, "A", it), Holder("A", "B"))
                }
            )
        }
    }

    @Test
    fun `NewOrder rejects duplicate seats`() {
        val session = SessionRef(1L, 2L)
        val customerEmail = "test@example.com"
        val duplicateSeat = NewOrderItem(SeatRef(1L, "A", 1), Holder("A", "B"))

        assertThrows(IllegalArgumentException::class.java) {
            NewOrder(
                session,
                customerEmail,
                listOf(duplicateSeat, duplicateSeat)
            )
        }
    }

    @Test
    fun `Order total is sum of items prices`() {
        val order = Order(
            id = 1L,
            session = SessionRef(1L, 2L),
            customer = CustomerId(UUID.randomUUID()),
            customerEmail = "test@example.com",
            currency = "EUR",
            orderedAt = Instant.now(),
            items = listOf(
                OrderItem(SeatRef(1L, "A", 1), Holder("A", "B"), 100L),
                OrderItem(SeatRef(1L, "A", 2), Holder("C", "D"), 200L)
            ),
            state = OrderState.Pending(null)
        )

        assertEquals(300L, order.total.cents)
        assertEquals("EUR", order.total.currency)
    }
}
