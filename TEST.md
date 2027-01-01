# TEST.md

How to write tests in this repository. `CLAUDE.md` holds the conventions; this is the
working guide. Read it before writing or reviewing a test.

## Which test to write

| Level | Covers | Tools | Location |
|---|---|---|---|
| Unit | State machines, calculations, adapters | JUnit 5, no Spring | `services/<name>/src/test`, mirroring the main package |
| Integration | One service: HTTP, security, database | `@SpringBootTest`, MockMvc, H2 | Same module |
| Frontend | One component or service | Vitest, `HttpTestingController` | `*.spec.ts` beside the code |
| End-to-end | A user journey across the running system | Playwright | `e2e/` |

Use the lowest level that can fail for the reason you care about.

## Who writes what

| Tests | Author | When |
|---|---|---|
| Acceptance (`services/<name>/src/test/java/.../acceptance/`) and end-to-end (`e2e/`) | `test-writer`, from the brief | Before the code |
| Unit tests, component specs, and integration tests of internals | The builder | With the code |

A developer who misunderstands a requirement puts the same misunderstanding in the test, and
it passes. `CartControllerTest` did this: its mocked catalog returned "no such product" in a
way the real client never could, so the broken path looked tested. Builders never edit the
first row's files; they dispute them.

## Rules for every test

- Name the behaviour: `anonymousCartsAreIsolatedByToken`, not `testCart2`.
- Cover the failure paths: declined, out of stock, not found, wrong owner, wrong role,
  illegal transition, downstream unavailable.
- A test must be able to fail. If removing the behaviour leaves it green, rewrite it.
- No test depends on another test, on run order, or on seed data.
- Never weaken, skip or delete a failing test to get a green build.
- No fixed sleeps. Wait for a condition, with a deadline.
- Compare money with `compareTo` or `isEqualByComparingTo`, never `equals`.

## Unit tests

- No Spring context, database or network. They run in milliseconds.
- State machines: test every legal move **and** every illegal one. See
  `PaymentStatusTest`.
- Prefer real objects. Mock only what crosses a boundary.

## Integration tests

Start from `CartControllerTest` or `PaymentApiTest`.

- `@SpringBootTest`, `@AutoConfigureMockMvc`, `@ActiveProfiles("test")`, in-memory H2.
- Flyway runs `db/migration` only, with `ddl-auto: validate`, so a mapping that drifts
  from the schema fails at startup.
- Authenticate with the `jwt()` post-processor. Use `jwk-set-uri`, never `issuer-uri`:
  the suite must pass with Keycloak stopped.
- Replace other services with `@MockitoBean` on the client class only when the client itself
  is not what the slice changes. Take stub bodies from the real service's DTOs. Separately test the
  client itself against a stub HTTP server: success, not found, error and timeout.
- Each endpoint needs: success, validation failure, no token (unless public), wrong
  role, and another customer's data.
- **Each domain exception needs a test of its exact HTTP status.** The catch-all handler
  otherwise turns it into a 500, which has already happened three times.
- Clear data in `@BeforeEach`, children before parents.

### Concurrency

See `PaymentConcurrencyTest`. A real race needs all three of these:

1. A test method that is **not** `@Transactional`.
2. Calls through the Spring bean, so each thread gets its own transaction.
3. A `CountDownLatch` start gate. Repeat with `@RepeatedTest(20)`.

### Events (Phase 3)

- Deliver the same event twice and assert that it takes effect once.
- Assert the business change and its outbox row commit together and roll back together.
- Test each compensation path and the saga timeout.
- Use Testcontainers for the few tests that need a real Kafka broker. Call handlers
  directly for the rest.

## Verify by breaking

Whoever builds a safety mechanism also proves that a test catches its absence:

1. Remove the mechanism: `@Version`, `@EnableRetry`, a unique constraint, an
   idempotency check, `@PreAuthorize`.
2. Run the test and confirm it fails for the expected reason.
3. Restore the mechanism and confirm it passes.
4. Record it in the javadoc: what was removed and how the test failed.

Check `git diff` afterwards. A mechanism left removed is worse than an unverified test.

## Frontend tests

See `account.spec.ts`. Cover loading, success, empty and error states, and call
`http.verify()` in `afterEach`. Assert what the user sees, not private component state.

## End-to-end tests

**Every slice ends with one.** A slice is not done until its user journey has an E2E
test that passes against the running stack. They live in `e2e/`, a Playwright project kept
separate from `frontend/` so it can cover API-only slices.

- Go through the front door: the SPA on `localhost:4200` or the gateway on
  `localhost:8080`. Never call a service port or read a database directly.
- A slice with no UI yet uses Playwright's `request` fixture. Add the browser journey
  when its screen exists.
- Write one happy path, plus the failure that matters most to the user. Leave
  exhaustive cases to the lower levels.
- Log in through the real Keycloak page at least once across the suite.
- Create the data each test needs, with unique values, so it can run repeatedly
  against the same stack.
- Select by role or label, not by CSS class.
- Use Playwright's retrying assertions. Checkout returns `202`, so poll for the final
  status.
- Trigger payment failures by amount: a total ending `.01` declines, `.03` times out.

| Slice | Journeys to cover |
|---|---|
| Cart | Add, change quantity, log in and keep the anonymous cart |
| Checkout | Order confirmed; payment declined; item out of stock |
| Orders | Customer sees their own orders and cannot open someone else's |
| Saga (Phase 3) | Payment service down: order cancels and the stock returns |
| Admin | Admin ships an order; a customer is refused |

## Running

```bash
./mvnw -pl services/<name> -am test              # one service, while working
./mvnw test                                      # full backend, before finishing
cd frontend && npm test -- --watch=false         # frontend
cd infra && docker compose up -d --build --wait  # stack for E2E
cd e2e && npm ci && npx playwright test          # no browser download needed yet
```

E2E tests stay out of `./mvnw test`, which must remain fast and need no Docker.

## Before calling a slice done

- [ ] Unit and integration tests cover the failure paths
- [ ] Safety mechanisms verified by breaking, then restored
- [ ] Full backend and frontend suites pass
- [ ] E2E test written and passing against the running stack
- [ ] Test counts updated in `README.md` and the service doc from the actual reports
