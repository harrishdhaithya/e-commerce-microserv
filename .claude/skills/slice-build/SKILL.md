---
name: slice-build
description: Build an approved slice brief with the builder agents, then have convention-reviewer check it and get the findings fixed. Use only after the user has approved a brief in docs/briefs/.
argument-hint: <brief number or filename>
---

Build the brief: $ARGUMENTS

If that is empty, use the newest brief in `docs/briefs/` that is not done.

Follow the `ways-of-working` skill throughout.

1. **Check approval.** The user must have approved this brief, either in the chat or by
   typing `/slice-build` for it after seeing it. Otherwise show its summary and ask. Once
   approved, set its status to `Approved`.
2. **Record the starting point** with `git status`. Uncommitted work that is not part of
   this slice belongs to the user: leave it alone and tell the builders to.
3. **Kickoff.** Start `test-writer`, every builder in the brief and `convention-reviewer`
   with the brief's path and the word "kickoff". They change nothing and reply `AGREED` or
   `OBJECTION`. Compare the replies: they must describe the same contract and claim no file
   twice. Settle objections in the brief, ask the user if the approved scope or contract
   changes, and repeat until all agree. Record the agreement in the brief.
4. **Make the shared-file changes yourself**, before anyone starts.
5. **Tests first, then build.** Continue each agent with SendMessage so it keeps the
   context it agreed in.
   - `test-writer` goes first and finishes before any builder starts. Its tests must fail
     for the expected reasons. Record checksums of `acceptance/` and `e2e/`.
   - Then the builders, in parallel only if their files do not overlap. Afterwards, check
     that the checksums have not changed.
   - A slice too small to justify this may skip `test-writer` only if the brief says so and
     the user approved it.
6. **Handle `BLOCKED`** by settling it in the brief first, with a new kickoff for every
   agent the change affects.
7. **Review.** Continue `convention-reviewer` with the list of files in this slice.
8. **Resolve findings.** Pass `MUST-FIX` findings to the agent that owns the
   file, and its `FIXED` or
   `DISPUTED` answers back to the reviewer. After two rounds with any still open, decide
   or bring them to the user, as the working agreement says.
9. Report what was agreed, built, found, fixed and disputed. Then continue with the
   `slice-verify` skill.

Do not commit. Do not describe the slice as done: verification decides that.
