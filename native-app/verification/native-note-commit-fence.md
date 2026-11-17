# Native note creation: uncertain local commit fence

Base: `1345874`, native preview12/code18. This patch does not change UI appearance,
navigation, versions, HTTP/sync protocols, remote versions, or permissions.

- Native note creation still commits the entity, per-entity UUID receipt,
  completed marker and exact frozen draft consumption together.
- The owner first resolves any existing local commit fence. The transaction
  candidate checks the same token again, even after a preceding reconciliation.
- Only after validation, immediately before `Store.write`, the complete submitted
  candidate is frozen. A store exception is not assumed to mean rollback.
- Reconciliation reads the store without writing. Exact candidate means the
  original receipt/key is accepted. Exact old state means no commit is claimed;
  the original error is returned and that same token may be retried.
- Unreadable, absent or third states retain the existing full-state fence.
  Subsequent `setDraft`, `edit`, UI-state and other `change` calls cannot replace
  the durable result using stale owner memory.
- The new owner-aware result overload performs this read-only check before
  receipt lookup. The existing result-check action calls it before taking its
  snapshot. Detached static lookup is not a substitute for owner reconciliation.
- Existing local remark reconciliation uses the same fence with unchanged
  old-state/candidate classification and no semantic write replay.

Tests distinguish real SQLite rollback from an injected exception *after* a
successful real `SqliteStateStore.write`. This is deliberate fault injection,
not a claim that SQLite spontaneously produced a post-commit failure. They cover
original keys/operations across reopen, newer queued drafts, unavailable reads,
third/absent states, same-token retry, ACK/remote receipt preservation, and the
unchanged remark outcome regressions. No production data or device is used.
