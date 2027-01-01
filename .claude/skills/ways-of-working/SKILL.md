---
name: ways-of-working
description: The working agreement every agent in this repository follows - roles, kickoff agreement, handoffs, disagreements and definition of done. Use when acting as, starting or coordinating any of the project's agents.
---

# Working agreement

This applies to the main session and every agent. If it conflicts with `CLAUDE.md`,
`CLAUDE.md` wins.

## Who decides what

| Decision | Owner |
|---|---|
| Scope, approval, commits | The user |
| Contracts, shared files, settling disputes | Main session |
| What proves the slice works | `test-writer`, from the brief |
| How to implement within the brief | The builder |
| Whether the work meets the rules | `convention-reviewer` |

Each file has one owner at a time. Never edit a file another agent owns; ask for the
change in your report.

## 1. Agree before starting

When asked for a **kickoff**, read the brief and the code it touches, change nothing, and
reply with one of:

- `AGREED`, followed by what you will deliver, the files you will own, and the contract
  you will provide or rely on, in your own words.
- `OBJECTION`, followed by what is wrong or unclear, the evidence, and your proposal.

Do not agree just to proceed. An objection now is cheaper than a rebuild later. Work
starts only when every agent in the slice has replied `AGREED` to the same version of the
brief.

## 2. Keep to what was agreed

If the brief turns out to be wrong, stop that part and report `BLOCKED`. Never quietly
change a contract: another agent is building against it. A contract change needs a new
kickoff for every agent it affects.

## 3. Hand off the same way every time

End every task with:

    STATUS: DONE | BLOCKED | PARTIAL
    DELIVERED: what now works
    FILES: what changed
    EVIDENCE: commands run and their actual results
    DEVIATIONS: differences from the brief, and why
    NEEDS: changes or answers wanted from someone else
    NOT DONE: anything skipped or unverified

Never claim a result you did not see. "Not run" is an acceptable answer.

## 4. Settle disagreements with evidence

- The reviewer marks each finding `MUST-FIX` or `OPTIONAL`, with a concrete failure.
- The builder answers every `MUST-FIX` with `FIXED` or `DISPUTED`, giving evidence such as
  a test, the code or a rule.
- The reviewer withdraws the finding or keeps it, with a reason.
- A builder may dispute a `test-writer` test but never edit it. The brief decides which of
  them is wrong; if the brief is unclear, the main session settles it there first.
- If they still disagree, the main session decides and records why in the brief. It goes
  to the user if it changes the approved scope or contract.

## 5. Done

The brief's acceptance tests pass, no `MUST-FIX` is open, and `slice-verify` says done. No
agent approves its own work.
