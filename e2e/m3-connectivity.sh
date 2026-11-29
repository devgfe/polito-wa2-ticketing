#!/usr/bin/env bash
# Milestone 3 end-to-end test: curl -> Inventory & orders -> Catalogue, on the running Compose stack.
# Start the stack first: docker compose up -d --build catalogue inventory-orders
set -uo pipefail

base="http://localhost:3002"

# Waits up to 2 minutes for Inventory & orders to be ready.
for _ in $(seq 1 60); do
  curl -sf "$base/actuator/health" > /dev/null && break
  sleep 2
done

answer=$(curl -s -X POST "$base/api/v1/test/increment" \
  -H "Content-Type: application/json" \
  -d '{"value": 41}')

if [ "$answer" = '{"value":42}' ]; then
  echo "PASS: $answer"
else
  echo "FAIL: expected {\"value\":42}, got '$answer'"
  exit 1
fi
