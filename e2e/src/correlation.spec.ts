import { expect, test } from "@playwright/test";
import createClient from "openapi-fetch";
import type { paths } from "./contracts/inventory-orders.js";

// The correlation id through the gateway (ADR-0009): the id of the client reaches Inventory & orders and comes back.
const api = createClient<paths>({
  baseUrl: process.env.GATEWAY ?? "http://localhost:8080/api/v1",
  headers: { "X-User-Id": "11111111-1111-1111-1111-111111111111" },   // until Keycloak
});

test("the X-Request-Id of the client comes back in the header and in the problem document", async () => {
  const id = crypto.randomUUID();

  const { response, error } = await api.GET("/orders/{orderId}", {
    params: { path: { orderId: "999" }, header: { "X-Request-Id": id } },
  });

  expect(response.status).toBe(404);
  expect(response.headers.get("X-Request-Id")).toBe(id);   // one value: a duplicate would read "id, id"
  expect(error?.correlationId).toBe(id);
});
