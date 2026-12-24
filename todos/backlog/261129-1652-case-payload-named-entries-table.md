# Plan: A case keeps named payload entries (JSON for now) in a table of their own: written when the case opens or later, read only on request, each with its own expiry

**Status:** FOR REVIEW
**Requested by:** [A case keeps named payload entries in a new table `woperon_case_payload`](../../../../woperon/woperon-python/todos/261128-1400-json-payload-in-case-attributes.md) in `woperon-python` (the owner asked on 2026-11-29 for the same requirements to be filed for Operon).

## Context

An Operon case keeps only small, transient facts: the case attributes a step's action fills for the guards to read in the same call
are not stored. A service that starts a case from a message (for example the Treatwell sync, one case per queued booking message)
has nowhere in the engine to keep the message's content, or what its steps later find out, so it keeps it in tables of its own and
puts only an id in the case.

Woperon, the Python engine ported from Operon, is adding a small **cache attached to a case**, in a table of its own, for named
entries that hold a document (JSON for now, other content types later). The owner wants Operon to offer the same, so the two engines
behave alike. The Woperon plan is `PLANNED` and in build; its decisions are written here as requirements.

Intended outcome: a service can store named JSON entries with its case, read them lazily, update them while the case lives, and have
them expire and be removed with the case, with nothing loaded by ordinary case queries.

## Requirements

What and why only; Operon's team chooses the design.

1. **A table of named entries per case**: one row per entry, identified by the case and the entry's name (1 to 50 characters; one
   entry cannot exist twice for a case). No row for a case without entries. Each row has a content type (only `application/json`
   is accepted now; the design must leave room for other types later without a breaking change), the content, a version number that
   starts at 0 and goes up by 1 on each write (as the case, task and token tables use for concurrent rewrite), and created and
   updated times. The table follows the conventions of Operon's other tables.
2. **Methods on the case**: (a) `get_payload(name)` returns the entry's value, or nothing when absent or expired; (b) `update_payload(name,
   value, expected_version=optional)` is an **upsert**: creates the entry or replaces it, last write wins; when the caller passes
   `expected_version` the write succeeds only if the entry is at that version, otherwise it fails with a clear error and writes
   nothing; returns the new version; (c) `list_payloads()` returns, per entry, the name, content type, size, version and updated time,
   **never the content**. All three apply the same resource check as the case's manual calls (cancel, suspend, resume).
3. **Writes only while the case lives**: refused on an ended case (closed, cancelled, expired or errored), allowed on an open or
   suspended case; reads and the list still work on ended cases until the entries expire or the case is removed.
4. **Set when the case opens**: the caller (or the action that runs right after the case is created) can hand entries to the engine
   with the call that opens the case; they are checked first and written in the same transaction as the case, so a refused entry
   means no case at all. Most writes are expected later, from steps.
5. **Lazy**: no ordinary case query and no case value object loads entries; guards never see them; nothing changes for cases that
   have none.
6. **A size limit**: a setting with a stated default (Woperon: 262144 bytes of compact JSON per entry), checked before the write,
   with an error that names the entry and the sizes, never the content.
7. **Its own expiry**: a setting (Woperon: 30 days by default, counted from the entry's last write, read by each host from its own
   environment). An expired entry reads as absent at once, and the cleanup removes it even while its case is still open. When a case
   is removed, its entries go first, so a foreign key can never block the removal.
8. **No audit row** for payload writes (a payload write is not a status change), and no history of old contents.

## Verification

- An entry written at open, and one written later, read back; a second write replaces the first; an `expected_version` that does
  not match writes nothing; the list shows names and metadata and no content.
- A write on an ended case is refused; a read is not.
- An over-limit entry is refused and, at open, no case is created.
- An expired entry reads as absent, is removed by the next cleanup run, and a purged case's entries are removed with it.

## Open questions

1. **Is Operon still maintained?** If it is kept only as the reference the Woperon port came from, the right outcome may be to close
   this plan as "won't do". The owning team decides.
2. **Operon has no cleanup job today** (see the cleanup plan filed with this one). The expiry (requirement 7) needs one: this plan
   waits for it, or brings a minimal expiry step of its own. The owning team decides.

## Dependencies

### Blocks this plan
- [Built-in cleanup with a retention per case type, and error calls](261129-1652-built-in-cleanup-per-case-type-retention-and-error-calls.md) (`FOR REVIEW`, same folder): the expiry of entries and their removal with a purged case. **blocked** unless open question 2 is answered the other way.

### Blocked by this plan
None. The Woperon work does not wait on this plan.

## Status

- 2026-11-29 (woperon-python, author team): FOR REVIEW: filed at the owner's ask ("file these plans or update the operon plan to cater for these two plans"). What and why only; the owning team writes `## Implementation`. Nothing built. The Woperon plan it follows is itself `IN PROGRESS`, so details may still change there. Not committed.
