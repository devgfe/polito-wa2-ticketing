# polito-wa2-ticketing

## Running the project

All commands run from the repository root unless stated otherwise.

| Service | Port when run locally (no Docker) | Port on your computer with Docker Compose |
|---|---|---|
| gateway | 3000 | 8080 |
| catalogue | 3001 | not exposed: reachable only through the gateway |
| inventory-orders | 3002 | not exposed: reachable only through the gateway |
| payments | 3003 | not exposed: reachable only from inside Docker |
| ticketing | 3004 | not exposed: reachable only through the gateway |
| notifications | 3005 | not exposed: reachable only from inside Docker |
| frontend | 5173 | 5173 |
| postgres | – | 5432 |
| adminer | – | 8090 |
| keycloak | – | 8180 |
| rustfs | – | 9000 (API), 9001 (console) |

Inside Docker, every service listens on port 8080; the other containers reach it as `http://<service>:8080`.

### 1. Everything with Docker Compose

```bash
docker compose up -d --build     # start
docker compose ps                # status
docker compose logs -f <service> # logs
docker compose down              # stop (add -v to delete the data)
```

### 2. Infrastructure only

```bash
docker compose up -d postgres adminer keycloak rustfs
```

Then run the services you need [locally](#4-without-docker) or [as single containers](#3-a-single-service-as-a-container).

### 3. A single service as a container

```bash
docker compose up -d --build <service>            # the service and what it depends on
docker compose up -d --build --no-deps <service>  # only the service
```

`<service>` is one of `gateway`, `catalogue`, `inventory-orders`, `payments`, `notifications`, `ticketing`, `frontend`. Several services can be listed in the same command.

Examples:

```bash
docker compose up -d --build catalogue                   # catalogue and postgres
docker compose up -d --build inventory-orders payments   # both, with postgres
docker compose up -d --build --no-deps gateway           # only the gateway
```

The gateway depends on all the other services, so without `--no-deps` it starts them too.

```bash
docker compose logs -f <service>   # logs
docker compose restart <service>   # restart
docker compose stop <service>      # stop
```

### 4. Without Docker

Start the [infrastructure](#2-infrastructure-only) first: the services connect to PostgreSQL on `localhost:5432`.

Kotlin (`gateway`, `inventory-orders`, `payments`, `notifications`):

```bash
cd services/<service>
./gradlew bootRun
```

Rust (`catalogue`, `ticketing`):

```bash
cd services/<service>
cp .env.example .env     # first time only
cargo run
```

Frontend:

```bash
cd services/frontend
npm install              # first time only
npm run dev
```

## Checks

Formatting, lint and compilation: fast, no Docker. They are the first stage of the CI.

### Kotlin

```bash
cd services/<service>
./gradlew build          # lint (ktlint), compile and architecture tests
./gradlew ktlintFormat   # fixes the formatting by itself
```

### Rust

```bash
cd services/<service>
cargo fmt --check && cargo clippy --all-targets -- -D warnings
```

### Frontend

```bash
cd services/frontend
npm run lint && npm run build
```

## Tests

Every service has three kinds of tests, each run by its own command: architecture tests (Kotlin only), unit tests, and integration tests on a real PostgreSQL. The end-to-end tests run the whole system in Docker.

### Kotlin

```bash
cd services/<service>
./gradlew architectureTest   # architecture tests (ArchUnit): also run by build
./gradlew unitTest           # unit tests: no Docker, a few seconds
./gradlew integrationTest    # integration tests on PostgreSQL (Testcontainers): Docker must be running
```

Every test class carries the tag of its kind: `@Tag("architecture")`, `@Tag("unit")` or `@Tag("integration")` (the integration tests inherit it from their base class `IntegrationTest`). A test class without a tag is run by no command.

### Rust

```bash
cd services/<service>
cargo unit-test             # unit tests

DATABASE_URL=postgres://postgres:postgres-dev-secret@localhost:5432/postgres cargo integration-test      # integration tests (sqlx::test): the postgres of docker compose must be up
```

`unit-test` and `integration-test` are aliases defined in `.cargo/config.toml`, for `cargo test` and `cargo test -- --ignored`. The integration tests are marked `#[ignore]`; `sqlx::test` creates a database for each test, so it needs the `postgres` user.

### End to end

They need Docker, Node.js 24, and the ports of the development stack free: stop it first (`docker compose down`).

Once, and again after a change to `e2e/package-lock.json`:

```bash
cd e2e
npm ci
npx playwright install --with-deps chromium   # the browser and, on Linux, its system libraries
```

Then, from the repository root:

```bash
bash e2e/run.sh
```

The script starts the whole system in a Compose project of its own (`wa2-e2e`), loads `e2e/test-data.sql`, generates the contract types of every service from its `openapi.yaml` and checks the tests against them, and runs the tests with Playwright, through the gateway. At the end it removes its containers and volumes.