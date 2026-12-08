package it.polito.wa2.inventoryorders.sales.handler

import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.Money
import it.polito.wa2.inventoryorders.common.handler.MoneyDto
import it.polito.wa2.inventoryorders.common.handler.field
import it.polito.wa2.inventoryorders.common.handler.toDto
import it.polito.wa2.inventoryorders.sales.domain.EventSales
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import it.polito.wa2.inventoryorders.sales.domain.PriceTierSales
import it.polito.wa2.inventoryorders.sales.domain.SessionSales
import java.util.UUID

// ---- OrganizerId: the user of the X-User-Id header, until Keycloak is integrated ----

fun String.toOrganizerId(name: String) = field(name) { OrganizerId(UUID.fromString(this)) }

// ---- PriceTierSales: schema PriceTierSales, only in the responses ----

data class PriceTierSalesResponse(
    val priceTierId: String,
    val onSale: Int,
    val sold: Int,
    val total: MoneyDto,
)

/** The total is in the currency of the event. */
fun PriceTierSales.toDto(currency: CurrencyCode) =
    PriceTierSalesResponse(
        priceTierId = priceTierId.toDto(),
        onSale = onSale,
        sold = sold,
        total = Money(total, currency).toDto(),
    )

// ---- SessionSales: schema SessionSales, only in the responses ----

data class SessionSalesResponse(
    val sessionId: String,
    val sold: Int,
    val total: MoneyDto,
    val priceTiers: List<PriceTierSalesResponse>,
)

/** The amounts are in the currency of the event. */
fun SessionSales.toDto(currency: CurrencyCode) =
    SessionSalesResponse(
        sessionId = sessionId.toDto(),
        sold = sold,
        total = Money(total, currency).toDto(),
        priceTiers = priceTiers.map { it.toDto(currency) },
    )

// ---- EventSales: schema EventSales, only in the responses ----

data class EventSalesResponse(
    val sold: Int,
    val total: MoneyDto,
    val sessions: List<SessionSalesResponse>,
)

fun EventSales.toDto() =
    EventSalesResponse(
        sold = sold,
        total = total.toDto(),
        sessions = sessions.map { it.toDto(currency) },
    )
