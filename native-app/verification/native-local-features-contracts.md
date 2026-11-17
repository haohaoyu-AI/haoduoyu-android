# Standalone native feature foundation

This component is not wired to an Activity or runtime yet. It is independent of
the visual baseline. It uses the active `LocalRepository` owner, not a second
database/helper, and does not require any server identity or registry.

## API

`new LocalFeatureRepository(core)` provides detached local views and explicit
local changes:

- `snapshot()` returns the validated `native_local_features_v1` namespace.
- `labels()` returns rows with `name`, `builtin`, `archived`, `version` and
  timestamps. Built-ins are 生活 and 工作. `availableLabelNames()` returns active
  names directly; it is not a remote protocol registry and must not be passed to
  the remote registry validator.
- `createLabel(name)` trims and NFC-normalizes using the existing Unicode label
  rules. Repeating an active name returns the original name. An archived name
  must be explicitly restored. `archiveLabel(name)` / `restoreLabel(name)` also
  support built-ins. These actions never remove a name from existing notes.
- `templates(includeArchived)` excludes deleted templates. `template(id)` can
  also inspect a recoverable deleted template.
- `createTemplate(text)` returns its local UUID. Rename, archive, restore and
  delete take its expected local version. Stale versions fail without writes.
  Deletion is a recoverable tombstone; restoring keeps the same identity.
- `useTemplate(id, date)` returns a core todo key. The new core todo, its normal
  queued local upsert intent and its local association are one transaction.
  Repeated use of the same template/date returns the original key without a new
  write, including after restart, template rename/archive/delete, or todo soft
  deletion. New dates require an active template. Prior todo text and use-time
  template version are historical snapshots, not rewritten on template rename.
- `associationForTodo(key)` / `associationsForDate(date)` return detached use
  records. These links live only in the local namespace and are not fabricated
  server `template_id` fields in core rows or queued network payloads.
- `completedMode()` / `setCompletedMode("strike" | "hide")` persist a local
  presentation choice without changing remote preferences.

The local catalog retains up to 200 custom labels, 2,000 templates including
tombstones, and 10,000 uses. The existing whole-state size and queue limits still
apply. Malformed or unknown local schemas fail closed without being reset.

## Persistence and boundaries

`LocalRepository` adds only a detached namespace read/mutation and a narrow
`createTodoWithNativeFeatures` transaction primitive. A callback or storage
failure cannot expose a half-created todo or association. Namespace snapshots
and callback arguments are copied before ownership changes, so retained JSON
references cannot mutate committed state.

Account ID, scope ID, workspace/upload consent, drafts, existing entities,
remote `note_labels_v3` and `todo_features_v1` sidecars, conflicts and frozen
requests are preserved. Only a successful new template use appends a legitimate
core todo/upsert. No HTTP client is used. No production data, signing identity,
credentials, device installation or public publication is involved.

## Focused verification

- `LocalFeatureRepositoryTest`: 24 pure JVM tests, including Unicode, archives,
  local CAS, duplicate/concurrent use, restart, snapshot isolation, queue limits
  and injected failures.
- `LocalFeatureSqliteTest`: 6 API 28 Robolectric NATIVE SQLite tests, including
  reopen persistence, exact historical identity/text, untouched remote
  sentinels, and triggers aborting queue/chunk writes after earlier row changes
  to prove complete database rollback.

These focused checks are not an APK build, full application acceptance, a UI
integration check, or real-device evidence.
