---
name: slice-brief
description: Write the brief for one slice of work - scope, contract and acceptance tests - for the user to approve before any code is written. Use when starting a new feature, service or slice, or when asked for a brief.
argument-hint: <what the slice should deliver>
---

Write a brief for: $ARGUMENTS

If that is empty, propose the next unbuilt slice from `PLAN.md` and say why it is next.

1. Read the service's doc in `docs/services/`, the relevant phase in `PLAN.md`, and the
   real code of every service this slice calls. Take contracts from the code, not from
   the docs.
2. Check the size. If the diff would be too large to review in one sitting, or spans
   several services, split it: list the slices and brief only the first.
3. **No Phase 3 slice before the synchronous baseline is committed.** If it is missing,
   stop and say so.
4. Write `docs/briefs/<nn>-<slug>.md`, numbered after the last one, using the template.
5. Show the user a short summary, any decision only they can make with your
   recommendation, and ask for approval. **Write no code and start no agent.**

Builders start fresh and never see the chat, so every decision must be in the file.

## Template

```markdown
# <nn> - <title>

**Status:** Draft
**Agents:** `test-writer`, <builder(s)>, `convention-reviewer`

## Goal
What works afterwards that does not work now, and the pattern it teaches.

## In scope / Out of scope
Name what a builder might be tempted to add, such as retries in Phase 2.

## Contract
Endpoints with request, response, status codes and roles; schema; state transitions;
events; the exact calls made to other services. Be exact: `test-writer` works from this
alone, before any code exists.

## Shared-file changes
Edits the main session makes: modules, compose, gateway routes, common/.

## Acceptance tests
Numbered behaviours including failure paths, each with its level: unit, integration,
frontend or E2E. Name every safety mechanism to verify by breaking.

## Decisions
What was chosen, why, and any departure from the spec.
```
