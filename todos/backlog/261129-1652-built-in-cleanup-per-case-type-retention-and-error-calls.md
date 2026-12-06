# Plan: A built-in cleanup of finished cases with a retention per case type, a cleanup action per case type, and operator and action calls to put a case into error

**Status:** FOR REVIEW
**Requested by:** [Extend the built-in CleanupJob: retention per case type and a per-case-type cleanup action](../../../../woperon/woperon-python/todos/261127-1930-built-in-cleanup-of-finished-cases-and-their-audit.md) and [A query service to list suspended steps and cases, and to resume them (with the error calls)](../../../../woperon/woperon-python/todos/261123-2227-query-service-list-and-resume-suspended-steps.md), both in `woperon-python` (the owner asked on 2026-11-29 for the same requirements to be filed for Operon).

## Context

Operon never removes anything. Every case leaves its case row, steps, tokens and audit rows for ever. This is stated in the Woperon
design set (`bookingapp-docs`, `design/foundation/backend/workflow-engine/woperon/09-cleanup-and-retention.md` section 1, verified
there on 2026-09-07 against Operon's code): Operon has no cleanup job, and its one `removeCase` method is an empty stub that nothing
calls. A long-lived system grows without limit.

Woperon, the Python engine ported from Operon, added a cleanup job of its own and is extending it. The owner wants Operon to follow
the same rules, so the two engines behave alike. The rules below were decided with the owner on 2026-11-29 (the Woperon plans are
still being rewritten to them, nothing is built there either).

Three outcomes of a case matter, and they are different:

- **Ended**: finished, cancelled on purpose (for example a customer cancels an order) or expired.
- **Suspended**: the case, or one of its steps, is paused and waits for a person (a step that ran out of retries is suspended while
  its case stays open).
- **Errored**: a business error; the case can never complete however often it is run. Terminal. A timeout is not a business error: it
  keeps the retry path and ends as suspended.

Intended outcome: finished cases are removed after periods that can be set globally and per case type, without touching anything
alive, and a person or an action can put a case into error with a reason.

## Requirements

What and why only; Operon's team chooses the design.

1. **A built-in cleanup job** on a schedule, in small batches with a commit per batch, with a dry-run mode, a stop switch, safe to
   miss or repeat, and a report of counts per table and **per case type** (removed and failed).
2. **Three retention periods**, each with a global default set by the host (**ended 90 days, suspended 180 days, errored 180 days**), and each **optionally
   overridden per case type in the net definition**; when a net has several versions the latest version's value applies to every
   case of that type. Ended = closed, cancelled, expired. Suspended = suspended cases **and** open cases that have a suspended step
   (counted from the step's last change, so a case a person resumes in time is kept; only a **running** step, in progress or awaiting
   a retry, blocks its removal, a step waiting for a person does not). Errored = errored. Never touch a live case.
3. **The audit rows have their own window** (default 30 days), independent of the case and **never longer than any of the three
   periods** (the host refuses to start otherwise; a net whose days are below the audit window is refused when registered). **Audit
   rows of operator and error events have a retention of their own** (default **180 days**, a separate setting, counted from the
   row's creation; an operator suspending, resuming or cancelling, a step or case put into error with its reason, the engine
   suspending a step after its last retry, and every row of a failed step run with its error message): the 30-day trim skips them,
   and they go when they are older than this setting or earlier when their case is removed (a case removal deletes all of its audit
   rows, so for an ended case its 90 days win). This setting may not exceed the suspended or errored periods (global or per case
   type), or the rows would outlive the cases they describe; the host refuses to start otherwise.
4. **A cleanup action per case type**, supplied by the service, for data the case owns outside the engine. It is a **batch**: the
   engine selects up to N due cases of one case type and calls the action once with the list; the action returns, per case, whether
   it is done or failed with a reason (if it raises, the whole batch counts as failed). The engine removes its own rows **only for
   the cases that are done**; the action runs first and must be safe to repeat.
5. **A failure list to come back to**: a cleanup that failed is recorded per case (case, case type, reason, first and last failure,
   attempts); after an attempt limit (Woperon proposes 5) the case is no longer retried until someone looks; engine calls list the
   failures and clear or retry one (these two calls apply the resource check but need **no reason and write no audit row**, as they
   change no case status); counted per case type in the run report. The table follows the conventions of Operon's other
   tables.
6. **Error calls.** Operon has no way to put a step or a case into error. Wanted: (a) an operator call for a case and for a step,
   with a **required reason** (cut at 500 characters, written to the audit row, as the cancel, suspend and resume calls do); (b) a
   dedicated exception an action can raise to say "business error": never retried, the step's own writes roll back, then the step and
   case go to error with the reason and a code in the audit row. Any other exception keeps the retry path (and ends as suspended).
7. **Cleanup also removes the case payload entries** of the companion plan [named payload entries](261129-1652-case-payload-named-entries-table.md):
   expired entries are removed even while the case lives, and a purged case's entries go first.
8. **Nothing changes for an existing net**: a net that declares nothing uses the global defaults.

## Verification

- A case that ended, was suspended or errored is removed after its own period only, per case type, with counts reported; a live case
  is not removed; an open case with a suspended step is treated as suspended.
- Audit rows of operator and error events outlive ordinary audit rows and go with their case.
- A cleanup action that fails for one case leaves it in place, listed in the failure list; after the attempt limit it is not retried.
- A host with an audit window longer than a period, or a net with days below the audit window, is refused.
- An action raising the error exception ends in error with no retry; a timeout still retries and ends suspended.

## Open questions

0. **A possible blocker to check first.** In Woperon, case removal could not delete a case whose step had a row in the timer tables (a foreign key stopped the whole batch, found 2026-11-29; fixed there first, plan `261129-2011`). Operon's case removal does not run today, but when the owning team builds it, every table with a foreign key to a step or a case must be deleted in a safe order (the Woperon plan lists the check). 
1. **Is Operon still maintained?** If it is kept only as the reference, the right outcome may be to close this plan as "won't do". The
   owning team decides.
2. **Requirement 6 (error calls) is large for Operon.** The owning team may split it into its own plan.

## Dependencies

### Blocks this plan
None. **blocked by nothing**.

### Blocked by this plan
- [Named payload entries](261129-1652-case-payload-named-entries-table.md) (same folder): its expiry needs this plan's cleanup job (see its open question 2). **proceed in parallel** only if that question is answered with its own minimal expiry.

## Status

- 2026-11-29 (woperon-python, author team): FOR REVIEW — **updated to the final Woperon decisions** (ended 90, suspended and errored 180 days; the error audit rows have their own 180-day retention instead of 'until the case is removed'; a waiting step does not block cleanup; retry and clear need no reason and write no audit row; the timer-table check). Original filing follows: FOR REVIEW: filed at the owner's ask ("file these plans or update the operon plan to cater for these two plans"; replaces an earlier draft of this plan that was withdrawn before the decisions were complete). What and why only; the owning team writes `## Implementation`. Nothing built. The Woperon plans it follows are `FOR REVIEW` / `IN PROGRESS`, so details (the failure-list attempt limit, call names) may still change there. Not committed.
