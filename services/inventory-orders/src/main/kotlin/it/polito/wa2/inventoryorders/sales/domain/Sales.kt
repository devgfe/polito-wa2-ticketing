package it.polito.wa2.inventoryorders.sales.domain

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.Money
import it.polito.wa2.inventoryorders.common.domain.PriceTierId
import it.polito.wa2.inventoryorders.common.domain.SessionId
import java.util.UUID

/** Organizer of an event, as identified by Keycloak. */
data class OrganizerId(
    val value: UUID,
) {
    override fun toString() = value.toString()
}

/** Sales of one price tier of a session: its seats on sale, the ones sold, and what their orders paid. */
data class PriceTierSales(
    val priceTierId: PriceTierId,
    val onSale: Int,
    val sold: Int,
    val total: Cents,
) {
    init {
        require(sold in 0..onSale) { "a price tier sells 0 to $onSale seats" }
    }
}

/** Sales of one session: the sum of its price tiers. A session has at least one price tier, as in the catalogue. */
data class SessionSales(
    val sessionId: SessionId,
    val priceTiers: List<PriceTierSales>,
) {
    init {
        require(priceTiers.isNotEmpty()) { "a session has at least one price tier" }
    }

    val sold: Int get() = priceTiers.sumOf { it.sold }
    val total: Cents get() = Cents(priceTiers.sumOf { it.total.value })
}

/** Sales of an event: the sum of its sessions, in the currency of the event. */
data class EventSales(
    val currency: CurrencyCode,
    val sessions: List<SessionSales>,
) {
    val sold: Int get() = sessions.sumOf { it.sold }
    val total: Money get() = Money(Cents(sessions.sumOf { it.total.value }), currency)
}
