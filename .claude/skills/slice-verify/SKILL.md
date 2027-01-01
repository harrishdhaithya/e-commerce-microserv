---
name: slice-verify
description: Verify a built slice - full test suites, E2E on the live Docker stack, docs and test counts - then present the diff. Use after slice-build, or when asked whether a slice is done.
argument-hint: <brief number or filename>
---

Verify the slice: $ARGUMENTS

If that is empty, use the brief most recently built.

1. **Suites.** Run `./mvnw test` and the frontend tests at the same time. Take the counts
   from the surefire and Vitest reports.
2. **Mechanisms restored.** Check in the diff that everything removed for "verify by
   breaking" is back.
3. **Stack.** Note what is already running with `docker compose ps`, then run
   `docker compose up -d --build --wait` from `infra/`. If Docker is not running, ask the
   user to start it. Never run `down -v`: it deletes their data.
4. **E2E.** Run `npx playwright test` in `e2e/`. Run the whole suite, not only the new
   test. On failure, read the trace and the service logs before changing anything.
5. **Acceptance.** Go through the brief's numbered tests and match each to a real test
   that passed.
6. **Docs.** Update the service doc and its banner, test counts in `README.md` and
   `CLAUDE.md`, and the phase status in `PLAN.md` and `CLAUDE.md`.
7. **Stop only the containers you started.**

If something fails, send it to the builder that owns it, then repeat the affected checks.
Never weaken or skip a test to pass.

Finish with a verdict, **done** or **not done**, a table of each acceptance test and its
result, anything you could not check, and the diff summary. Set the brief's status to
`Done` only when everything passed.

Then wait. Commit only when the user asks, following the commit rules in `CLAUDE.md`.
