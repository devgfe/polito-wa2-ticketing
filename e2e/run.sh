#!/usr/bin/env bash
# End-to-end tests: the whole system in Docker, driven through its public interface, as a client would.
# The same script runs locally and in CI. Run it from the repository root: bash e2e/run.sh
set -euo pipefail

cd "$(dirname "$0")/.."

# A Compose project of its own: its containers and volumes, so the development data is never touched
compose="docker compose -p wa2-e2e -f $PWD/docker-compose.yaml -f $PWD/e2e/docker-compose.yaml"

finish() {
  status=$?
  if [ "$status" -ne 0 ]; then $compose logs; fi
  $compose down -v
  exit "$status"
}
trap finish EXIT

# 1. The whole system: --wait returns once every service with a healthcheck is healthy
$compose up -d --build --wait

# 2. The test data
$compose exec -T postgres psql -U postgres -d inventory_orders -v ON_ERROR_STOP=1 < e2e/test-data.sql

# 3. The contract types, the type check, the tests (dependencies installed beforehand: see the README)
cd e2e
npm run generate
npm run check
npm run e2e
