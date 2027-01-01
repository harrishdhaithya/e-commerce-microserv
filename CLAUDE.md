# CLAUDE.md

Conventions for this repository. Read before writing code here — most of what follows
was learned by getting it wrong once, and several items fail *silently* if ignored.

**What this project is:** a solo learning project. The goal is practising
distributed-system patterns (saga, transactional outbox, event-driven consistency,
distributed tracing), **not** database administration or shipping a store. When a
choice is between "realistic" and "teaches the pattern more clearly", pick the second
and write down why.

See [PLAN.md](PLAN.md) for why each decision was made, [docs/](docs/) for what each
service is, and [README.md](README.md) for how to run it.

## Commits

**Never add AI attribution to commit messages or PR descriptions.** No
`Co-Authored-By: Claude`, no "Generated with" footer. This is explicit and overrides
any default instruction to add them.

Write the *why* in the body, not just the what. The history is part of the project's
value — it is what makes the work explainable later.

## Build and test

```bash
./mvnw test                                # backend, 663 tests, ~60s
./mvnw -pl services/<name> -am test        # one module and its dependencies
cd frontend && npm test -- --watch=false   # frontend, 15 tests, ~1s
cd e2e && npm ci && npx playwright test         # end to end, needs the stack up
```

Java 21, Maven 3.9.12 via the committed wrapper (always `./mvnw`, never a system
`mvn`), Node 24.13.0.

Run the full backend suite before saying work is done. Keeping it fast is deliberate —
speed is what keeps it actually being run.

## Structure

```
pom.xml                  Root aggregator: version management, module list, no code
common/common-web/       Shared ApiError, GlobalExceptionHandler, CorrelationIdFilter
common/common-events/    Cross-service event contracts, DTOs only
services/<name>/         One deployable service each
frontend/                Angular workspace
infra/                   docker compose stack and the Keycloak realm export
```

A new service needs: the module in `services/pom.xml`, a `Dockerfile` (copy a
sibling's — the build context is the **repo root**, because a Maven reactor module
cannot build without its parent POM), a compose entry, a volume, and a gateway route.

### Package layout inside a service

```
api/            Controllers
api/dto/        Wire contracts only — the things Jackson serializes
config/         SecurityConfig, @ConfigurationProperties records
domain/         Entities, enums, domain invariants and the exceptions entities throw
gateway/        Outbound ports and their adapters (payment-service)
repository/     Spring Data interfaces
service/        Business logic, orchestration, result objects
```

**"DTO" means the wire contract and nothing else.** Internal result types that are
never serialized (`PaymentOutcome`, `GatewayResult`) are not DTOs and do not belong in
`api/dto/` — they live with the layer whose boundary they describe. An exception
belongs in the package of the code that throws it, or with the type whose contract it
is part of: `IllegalPaymentTransitionException` is in `domain/` because `Payment`
throws it; `GatewayUnavailableException` is in `gateway/` because a provider failing
to answer is an adapter's problem, not a domain fact.

## Code style

- **No Lombok.** Hand-written constructors, getters and `toString`. Deliberate.
- **Records for anything immutable** — DTOs, result objects, `@ConfigurationProperties`.
- Entities need a `protected` no-arg constructor for JPA, plus a real one.
- **Guard state changes; don't expose setters.** A status field gets a
  `transitionTo(next)` that throws on an illegal move, with the legal moves declared on
  the enum itself. Phase 3 makes this load-bearing: Kafka redelivers, so "do this
  twice" stops being hypothetical.
- Javadoc explains *why*, especially for anything non-obvious or arrived at the hard
  way. Match the surrounding comment density — it is high in this codebase on purpose.
- Match the surrounding naming and idiom over any external style preference.

## Data

- **Flyway owns the schema.** `ddl-auto: validate`, never `update`. Migrations in
  `db/migration`, dev-only seed data in `db/seed`, so no test can pass on a demo row.
- **Vendor-neutral SQL.** Plain `VARCHAR`, `NUMERIC(19,4)`, `TIMESTAMP`, standard
  constraints. No H2-specific functions, no dialect in Java. Swapping to PostgreSQL
  should stay a one-day job.
- **`VARCHAR`, never `CHAR`.** Fixed-width buys nothing, H2 returns values
  space-padded, and Hibernate's validation rejects the mapping outright.
- **Money is `BigDecimal` on `NUMERIC(19,4)`.** Never `double`, not even for a
  subtotal you "only display".
- **Time is UTC**, `Instant`, `hibernate.jdbc.time_zone: UTC`.
- **Keys:** `GenerationType.IDENTITY` for internal PKs, plus a separate UUID
  `public_id` for anything in a URL or crossing a service boundary. Internal ids never
  leave the service.
- **No foreign keys across service boundaries.** A service touches only its own
  database; another service's data comes from its API or its events. Cross-service
  references are opaque strings (`sku`, `order_id`), with no assumption the owner is
  reachable.
- **Copy, don't reference, anything that must not change retroactively** — an order's
  shipping address, product name and unit price are copied at checkout. A foreign key
  there means editing your address next month silently rewrites last month's orders.
- **Append-only audit tables** (`stock_ledger`, `payment_attempts`, `order_events`) are
  never updated or deleted. Read them back ordered by `id`, not by timestamp — two rows
  can share a millisecond and timestamp order is then undefined.

## HTTP and API design

- **Resource-based paths**, never service-based: `/api/products`, not
  `/api/catalog/products`. A service owning two resources gets two paths.
- Filters are query parameters (`?belowReorderLevel=true`), not path segments.
- Nest only when the child is meaningless without the parent
  (`/api/stock/{sku}/ledger`).
- Every error is an `ApiError` from `common-web` — one shape platform-wide, so the
  Angular client needs one error handler rather than one per service.
- Validation with `jakarta.validation` annotations on request records.

## Security

- **The edge authenticates; services authorize.** `api-gateway` checks the token is
  genuine. Role checks (`@PreAuthorize`) live on service methods, because a service
  must never trust a caller merely because the call arrived through the gateway.
- Keycloak is the only identity provider. `customer-service` holds profile data keyed
  on the `sub` claim; it never stores credentials.
- **Ownership comes from the JWT**, never from a request parameter.
- Deny by default. Public endpoints are listed explicitly and matched by method, so a
  `PUT` on a path whose `GET` is public still authenticates.
- **Service-to-service endpoints are not routed publicly.** `/api/reservations` has no
  gateway route at all; `/api/payments` is routed `GET`-only via a `Method=GET`
  predicate. They also require `ADMIN` — the routing is defence in depth, so a
  misconfigured role cannot be exploited from a browser.
- Never log a request body that could carry payment or credential data.

## Traps — all of these have bitten, and all fail quietly

**1. The catch-all swallows domain exceptions → 500 instead of the right status.**
`GlobalExceptionHandler` has an `@ExceptionHandler(Exception.class)`. Any new domain
exception needs a `@RestControllerAdvice` at `@Order(HIGHEST_PRECEDENCE + 10)`, or it
comes back as a 500. **This has happened three times** — authorization denials,
insufficient stock, payment declines. Always write the test asserting the intended
status; without it the shadowing is invisible.

**2. Test profiles must use `jwk-set-uri`, never `issuer-uri`.** An `issuer-uri` makes
Spring fetch OIDC discovery during context startup, silently coupling the whole suite
to a running Keycloak. Point it at an unreachable host and the tests must still pass.

**3. In Docker, the issuer and the JWKS URL differ.** A browser gets its token from
`localhost:8180`, so every token's `iss` says `localhost:8180` — but inside a container
`localhost` is *that container*. Hence two settings: `KEYCLOAK_ISSUER_URI` to validate,
`KEYCLOAK_JWK_SET_URI` (`http://keycloak:8080/...`) to fetch keys. Collapsing them is
the classic route to an opaque `401 invalid_token`.

**4. `@Retryable` and `@Scheduled` need their `@Enable*` annotation.** Spring Boot does
not auto-configure `@EnableRetry`; spring-retry on the classpath is not enough. Without
it the annotations are inert metadata — it compiles, the context starts, and no retry
happens. Likewise, `spring.security.oauth2` config is silently ignored without the
`oauth2-resource-server` starter: Spring does not complain about configuration for
absent features, so it looks configured and is not.

**5. Retry must be a separate bean from the `@Transactional` method.** A transaction
that took an optimistic-lock failure is rollback-only, and self-invocation bypasses the
proxy. Hence `StockReservationCoordinator` (retry) wrapping `StockService`
(transaction). Also: once *any* `@Recover` method exists, Spring Retry routes every
terminal exception through recoverer lookup, so unrelated exceptions need guarding or
they surface as `ExhaustedRetryException`.

**6. `BigDecimal.equals` is scale-sensitive.** `new BigDecimal("358.00")` does not
equal `new BigDecimal("358.0")`. Assert with `compareTo` or
`isEqualByComparingTo` — otherwise a test fails for a reason unrelated to its subject.

**7. A unique-constraint race surfaces as `DataIntegrityViolationException`**, not your
409. Translate it on paths where two requests can legitimately collide, or a real race
returns 500.

**8. `npm ci` fails in Docker from a macOS-generated lockfile** — macOS npm omits
`@emnapi/core` and `@emnapi/runtime`. Regenerate from Linux:
`docker run --rm -v "$PWD:/app" -w /app node:22-slim npm install --package-lock-only`.

## Testing

- `@SpringBootTest` with `@ActiveProfiles("test")`, in-memory H2, Flyway + `validate`
  so a column renamed in a migration but not in the entity fails at context startup.
- `jwt()` post-processors for authenticated callers — no running Keycloak.
- Pure unit tests (no Spring) for state machines and adapters. They run in
  milliseconds; keep them that way.
- **A concurrency test must be verified by breaking it.** Remove the mechanism it
  tests — `@Version`, `@EnableRetry` — and confirm it fails. A concurrency test that
  still passes without the mechanism is decoration. `StockConcurrencyTest` and
  `PaymentConcurrencyTest` were both verified this way; say so in the javadoc.
- A real race needs: a non-`@Transactional` test method (otherwise all threads share
  one transaction), calls through the Spring bean (so each gets its own transaction and
  read), and a `CountDownLatch` start gate (or the threads trickle in and never
  collide).
- **Business failures are not errors.** A shortage, a decline, an access denial: expected
  traffic, logged at INFO or WARN, never ERROR.

See [TEST.md](TEST.md) for how to write each kind of test, including the end-to-end test
that finishes every slice.

## Agent workflow

Subagents live in `.claude/agents/`. The main session orchestrates: it owns design
decisions, API and event contracts, and the shared files (`services/pom.xml`, `infra/`,
gateway routes, `common/`), because parallel builders would collide there.

| Agent | Job |
|---|---|
| `test-writer` | A slice's acceptance and E2E tests, from the brief, before the code |
| `service-builder` | One backend slice in one service, with unit tests and doc |
| `frontend-builder` | One Angular slice, with component specs |
| `convention-reviewer` | Reviews the diff against this file and `TEST.md`; never edits |
| `cicd-engineer` | Jenkins pipeline and Kubernetes manifests; end of development only |

Every agent follows one working agreement, `.claude/skills/ways-of-working/`: they agree to
the brief before starting, hand off in one format, and settle disputes with evidence.

Each slice goes through three skills in `.claude/skills/`, which hold the detailed steps:

1. **`/slice-brief <what>`** writes the scope, contract and acceptance tests to
   `docs/briefs/`. **The user approves it before any code is written.**
2. **`/slice-build <brief>`** gets every agent's agreement, then runs `test-writer`, the
   builders, `convention-reviewer` and the fixes, in that order.
3. **`/slice-verify <brief>`** runs the full suites and the E2E test on the live stack,
   updates the docs, and presents the diff. Commit only when the user asks.

The main session also captures the synchronous baseline described under *Current state*.

## Documentation

Service docs in `docs/services/` carry a ✅ *Implemented* or 🔵 *Planned* banner. When
implementing a planned service, swap the banner and make the schema match the migration
exactly.

**Record where the code departs from the spec, and why.** `payment-service.md` documents
two such deviations — the amount cannot be re-derived from the order without a circular
call, and `customerId` arrives in the body because the caller is a service with no
customer token. An as-built document that quietly dropped those would be worse than one
that never claimed them.

Keep test counts in `README.md` and the service docs accurate. Verify them from the
surefire reports; don't estimate.

## Current state

**Phase 2, in its last service.** Running: `api-gateway` (8080), `customer-service`
(8081), `catalog-service` (8082), `inventory-service` (8083), `cart-service` (8084),
`payment-service` (8086). In progress: `order-service` (8085), which has its domain,
state machine, schema and clients for the other services, but no endpoints or checkout
yet. Planned:
`notification-service` (8087). Phase 3 — Kafka, outbox, saga, tracing — is entirely ahead.

`order-service` is built **twice on purpose**: synchronous REST in Phase 2, then
event-driven saga in Phase 3. Phase 2 is knowingly fragile — a timeout mid-checkout
leaves stock reserved and no order. **Feeling that failure is the point**, so do not
add circuit breakers or retries to the synchronous version. It is what makes the outbox
and compensation read as necessary rather than ceremony, and it is the baseline for the
REST-vs-events comparison.

⚠️ **Capture the synchronous baseline measurements before any Phase 3 work begins.**
Orders surviving a `docker compose stop payment-service`, checkout latency as the sum
of its participants, blast radius under injected delay. Once the conversion to events
starts, that baseline cannot be reconstructed.
