# M3 – Group 1

## 1. The feature

Inventory & orders (Kotlin) calls Catalogue (Rust) over HTTP.

The client sends a number to Inventory & orders. Inventory & orders forwards it to Catalogue, Catalogue returns it incremented by one, and Inventory & orders returns Catalogue's answer to the client.

```mermaid
sequenceDiagram
    participant C as curl
    participant I as Inventory & orders (Kotlin, localhost:3002)
    participant K as Catalogue (Rust, catalogue:8080)
    C->>I: POST /api/v1/test/increment {"value": 41}
    I->>K: POST /api/v1/test/increment {"value": 41}
    K-->>I: 200 {"value": 42}
    I-->>C: 200 {"value": 42}
```

The feature uses no database and no business logic: it only shows that the two stacks communicate.

The work delivered for this milestone is tagged [`m3`](https://github.com/devgfe/polito-wa2-ticketing/tree/m3) in the repository [devgfe/polito-wa2-ticketing](https://github.com/devgfe/polito-wa2-ticketing) (release: [M3 – End-to-end feature](https://github.com/devgfe/polito-wa2-ticketing/releases/tag/m3)). The links below point to that tag:

| Service | Files |
|---|---|
| Catalogue | [`services/catalogue/src/connectivity/`](https://github.com/devgfe/polito-wa2-ticketing/tree/m3/services/catalogue/src/connectivity) (handler and service), registered in [`src/main.rs`](https://github.com/devgfe/polito-wa2-ticketing/blob/m3/services/catalogue/src/main.rs) |
| Inventory & orders | [`services/inventory-orders/src/main/kotlin/it/polito/wa2/inventoryorders/connectivity/`](https://github.com/devgfe/polito-wa2-ticketing/tree/m3/services/inventory-orders/src/main/kotlin/it/polito/wa2/inventoryorders/connectivity) (controller and service) |
| Tests | [`services/inventory-orders/src/test/kotlin/it/polito/wa2/inventoryorders/connectivity/`](https://github.com/devgfe/polito-wa2-ticketing/tree/m3/services/inventory-orders/src/test/kotlin/it/polito/wa2/inventoryorders/connectivity) (integration) and [`e2e/m3-connectivity.sh`](https://github.com/devgfe/polito-wa2-ticketing/blob/m3/e2e/m3-connectivity.sh) (end to end); the Rust tests are next to the code |

## 2. How to run it

Two terminals are needed, both opened in the root of the repository:

| Terminal | Used for |
|---|---|
| Terminal 1 | Starting the services and following their logs |
| Terminal 2 | Calling the feature and stopping everything |

### Terminal 1: start the services and follow the logs

**1. Start the services**

```bash
docker compose up -d --build catalogue inventory-orders
```

Builds the images of Catalogue and Inventory & orders and starts them in the background. Compose also starts `postgres` and `payments`, because Inventory & orders depends on them. The first build takes a few minutes.

Inventory & orders reaches Catalogue at `http://catalogue:8080` on the Compose network (`CATALOGUE_URL`), and is exposed on the host at port `3002`. Catalogue is not exposed on the host.

**2. Check that they are running**

```bash
docker compose ps
```

Lists the containers. `postgres` must be `Up … (healthy)`; `catalogue`, `inventory-orders` and `payments` must be `Up …`.

**3. Follow the logs**

```bash
docker compose logs -f catalogue inventory-orders
```

Follows the logs of the two services. When they are ready, Catalogue prints `catalogue listening` and Inventory & orders prints `Started InventoryOrdersApplicationKt`. Leave this terminal open: the next steps are checked here.

### Terminal 2: call the feature

**4. Call Inventory & orders**

```bash
curl -i -X POST http://localhost:3002/api/v1/test/increment \
     -H "Content-Type: application/json" \
     -d '{"value": 41}'
```

Sends `41` to Inventory & orders. The expected answer is:

```
HTTP/1.1 200
{"value":42}
```

At the same moment, Terminal 1 shows the request that reached Catalogue from Inventory & orders:

```
INFO catalogue::connectivity::handler: connectivity test request received value=41
```

**5. Check that Catalogue is really involved**

```bash
docker compose stop catalogue
curl -i -X POST http://localhost:3002/api/v1/test/increment \
     -H "Content-Type: application/json" \
     -d '{"value": 41}'
docker compose start catalogue
```

Stops Catalogue and calls Inventory & orders again: the call now fails with `500`, because Inventory & orders cannot reach Catalogue, and Terminal 1 shows the error of Inventory & orders. After `start`, step 4 returns `{"value":42}` again.

**6. Stop everything**

```bash
docker compose down
```
