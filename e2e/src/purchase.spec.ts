import { expect, test } from "@playwright/test";
import createClient from "openapi-fetch";
import type { paths } from "./contracts/inventory-orders.js";

// The purchase path through the gateway: hold a seat, order it, read the order back.
// The data is loaded by run.sh: session 1 of event 1, seats F1 to F10 free at 45.00 EUR.
const api = createClient<paths>({
  baseUrl: process.env.GATEWAY ?? "http://localhost:8080/api/v1",
  headers: { "X-User-Id": "11111111-1111-1111-1111-111111111111" },   // until Keycloak
});

const session = { eventId: "1", sessionId: "1" };
const seat = { sectorId: "1", row: "F", number: 1 };

test("a customer holds a seat and orders it", async () => {
  const hold = await api.POST("/events/{eventId}/sessions/{sessionId}/seats/{sectorId}/{row}/{number}/hold", {
    params: { path: { ...session, ...seat } },
  });
  expect(hold.response.status).toBe(201);

  const created = await api.POST("/orders", {
    params: { header: { "Idempotency-Key": crypto.randomUUID() } },
    body: {
      session,
      customerEmail: "anna.rossi@example.com",
      items: [{ seat, holder: { firstName: "Anna", lastName: "Rossi" } }],
    },
  });
  expect(created.response.status).toBe(201);

  const order = await api.GET("/orders/{orderId}", {
    params: { path: { orderId: created.data!.id } },
  });
  expect(order.response.status).toBe(200);
  expect(order.data).toMatchObject({ status: "PENDING", total: { amount: "45.00", currency: "EUR" } });
});