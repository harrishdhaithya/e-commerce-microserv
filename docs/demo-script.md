# Demo script

A ten-minute walkthrough. Every command here was run against the live stack and the
responses are real.

**Before you start:** `cd infra && docker compose ps` — all nine containers healthy.
Keep a terminal and a browser side by side.

```bash
# Token for every curl below. customer@test.local works too, with the same password.
export TOK=$(curl -s -X POST \
  http://localhost:8180/realms/ecommerce/protocol/openid-connect/token \
  -d grant_type=password -d client_id=ecom-dev-cli \
  -d username=admin@test.local -d password=password \
  | python3 -c 'import json,sys;print(json.load(sys.stdin)["access_token"])')
```

---

## 1. Open with the test suite, not the UI

```bash
./mvnw test
```

> "Seven services, 751 tests, a bit over a minute. I keep it fast deliberately — that's
> what keeps me actually running it."

**This is the strongest opening for an engineering audience.** A green suite says more
than a product page.

## 2. The concurrency test, and that you broke it on purpose

Open `services/payment-service/src/test/java/.../PaymentConcurrencyTest.java`.

> "Two threads capture the same authorization, twenty repetitions. Double capture is
> the bug that costs real money and produces no error in any log, so I verified the
> test can fail — I removed the `@Version` column and both threads captured, all
> twenty-one repetitions failed. A concurrency test that still passes without the
> mechanism it's testing is decoration."

Same story for `StockConcurrencyTest` — ten threads, one item of stock.

> "Three things make it a real race: the test method isn't `@Transactional`, each
> thread goes through the Spring bean so it gets its own transaction, and a latch
> lines them up. Get any of those wrong and it passes for the wrong reason."

## 3. One command brings the platform up

```bash
docker compose ps
curl -s -H "Authorization: Bearer $TOK" \
  http://localhost:8080/actuator/gateway/routes | python3 -m json.tool | head -30
```

> "Eight containers, one command. The gateway owns the routing table — six routes,
> resolved at startup, and `fail-on-route-definition-error` means a bad route stops
> the service rather than 404ing quietly later."

## 4. The edge authenticates; services authorize

```bash
# public — a storefront must show stock to an anonymous visitor
curl -s http://localhost:8080/api/stock/KBD-0001
# {"sku":"KBD-0001","available":38,"inStock":true}

# authenticated
curl -s -H "Authorization: Bearer $TOK" http://localhost:8080/api/customers/me
```

> "The gateway only checks the token is genuine. Role checks live on the service
> methods, because a service must never trust a caller just because the call arrived
> through the gateway."

## 5. Payment — the part worth showing in detail

```bash
export O=$(uuidgen | tr 'A-Z' 'a-z')

pay() { curl -s -w '\n  HTTP %{http_code}\n' -X POST \
  http://localhost:8086/api/payments/authorize \
  -H "Authorization: Bearer $TOK" -H 'Content-Type: application/json' \
  -d "{\"orderId\":\"$1\",\"customerId\":\"demo\",\"amount\":$2,\"currency\":\"USD\",
       \"methodType\":\"CARD\",\"idempotencyKey\":\"$1-auth\"}"; }
```

**a. Authorize** — `pay $O 358.00` → **201 AUTHORIZED**, `amountCaptured: 0`

> "Authorize holds funds, it doesn't take them. Capture happens when the order is
> confirmed — which keeps `void` as a cheap compensation step the customer never sees.
> Capturing immediately would make every rollback a refund."

**b. Decline** — `pay $(uuidgen | tr 'A-Z' 'a-z') 49.01` → **402**

> "The gateway is simulated, and that's deliberate — real processing means PCI DSS,
> which teaches nothing about microservices. What a simulation buys me is failure on
> demand, which is the only way to exercise saga compensation. An amount ending `.01`
> declines, `.03` times out. No restart needed to change the scenario."
>
> "402, not 500. A decline is expected traffic, logged at INFO. I've had the catch-all
> exception handler swallow domain exceptions and return 500 three times on this
> project — so there's now a test asserting the status, because without it the bug is
> invisible."

**c. Idempotent replay** — `pay $O 358.00` again → **200, identical `id` and
`gatewayReference`**

> "Same idempotency key, so the gateway was never called again and it returns the
> original outcome. That's what makes the endpoint safe to retry after a timeout whose
> response you never saw. `order_id` and `idempotency_key` are both unique constraints,
> doing different jobs — one stops double payment, the other stops a retry being
> treated as a new authorization."

**d. Capture, then capture again**

```bash
curl -s -X POST http://localhost:8086/api/payments/$PID/capture -H "Authorization: Bearer $TOK"
# 200 CAPTURED, amountCaptured 358.0000
# repeat -> 409 "Payment ... is CAPTURED and cannot become CAPTURED"
```

> "The state machine refuses it. Legal transitions are declared on the enum and the
> entity has no status setter — so taking money twice is impossible rather than
> unlikely. That matters more in Phase 3, because Kafka redelivers."

**e. The attempt log**

```bash
curl -s http://localhost:8086/api/payments/$PID/attempts -H "Authorization: Bearer $TOK"
```

> "Append-only, every gateway interaction. A status of CAPTURED tells you nothing about
> the two declines before it. One subtlety shaped the design: if the service threw on a
> decline, Spring marks the transaction rollback-only and this row — the only evidence
> of *why* it failed — gets discarded. So the service returns a value and commits, and
> the controller turns it into a 402 after that commit."

**f. The gateway won't route payment writes**

```bash
curl -o /dev/null -w '%{http_code}\n' -X POST -H "Authorization: Bearer $TOK" \
  http://localhost:8080/api/payments/authorize      # 404 — not routed
curl -o /dev/null -w '%{http_code}\n' -X POST -H "Authorization: Bearer $TOK" \
  http://localhost:8086/api/payments/authorize      # 400 — reachable, body empty
```

> "GET-only predicate on that route. The writes belong to the checkout saga, and they
> already require ADMIN — this is defence in depth, so a misconfigured role can't be
> exploited from a browser at all."

## 6. Checkout, and the failure it has on purpose

```bash
cd e2e && npm ci && npx playwright test checkout
```

> "Real orders on the running stack. Number 14 works, 15 is declined and gives the stock
> back. Number 16 is the one to look at: payment doesn't answer, the customer gets a 503,
> there is no order, and the stock is still held. The test **asserts** that failure. Phase 3
> has to break it."

## 7. The storefront

**http://localhost:4200** — browse the catalog, sign in as `admin@test.local`.

> "Angular 21, zoneless, so all component state is signals. The browser only ever sees
> one origin, so CORS never comes up."

---

## What to say about what isn't built

Say it plainly and early — it's a strength, not an admission.

> "Seven of eight services are running. Notification isn't built, and neither is the
> event-driven saga. That's deliberate sequencing: I built order-service synchronously
> first, so a timeout mid-checkout leaves stock reserved and no order.
> I wanted to feel that failure before adding an outbox and compensation, so they read as
> necessary rather than ceremony — and it gives me a baseline to measure what events
> actually buy me."

## If they ask "what was hardest?"

The Docker issuer/JWKS split:

> "Tokens are minted for a browser, so `iss` says `localhost:8180`. But inside a
> container `localhost` is that container, so the signing keys have to be fetched from
> `keycloak:8080`. Collapsing those into one setting gives you an opaque
> `401 invalid_token` with nothing in the logs. Two settings: validate the issuer as the
> browser sees it, fetch the keys as the container sees it."

Related, and worth having ready:

> "My tests were silently depending on Keycloak being up, because `issuer-uri` makes
> Spring fetch OIDC discovery at context startup. Test profiles now use `jwk-set-uri`
> instead. I proved it by pointing it at an unreachable host and watching them still
> pass."

## If they ask about the database

> "Embedded H2, one per service. The goal was distributed-system patterns, not database
> administration — and embedded H2 enforces the service boundary by physics: the data
> lives inside each service's JVM, so a cross-service join isn't discouraged, it's
> impossible. The cost is I learn nothing about query plans. Migrations are
> vendor-neutral and the dialect is out of the Java, so swapping to Postgres is about a
> day."

## Don't

- Don't log in as `customer@test.local` — the password is broken.
- Don't say "event-driven microservices with saga orchestration". It isn't built, and
  that's the first thing they'll probe.
- Don't recite the stack. Two decisions explained beats six technologies listed.
