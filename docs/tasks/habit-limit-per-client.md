# Task: cap on active habits per client

## Goal

A client should not be able to hold an unbounded number of active habits. Today `POST /habits`
always succeeds, so a single client can grow `findActive` (and everything built on it) without
limit. The cap makes the per-request memory and query cost of every aggregate endpoint bounded.

## Current behavior (read from the code on 2026-12-07)

- `HabitController.create` calls `HabitCommandService.create(ownerId, name, scheduledDays)`, which
  builds a `Habit`, saves it and publishes `DashboardChangedEvent`. There is no count, no limit and
  no property for one (checked `application.yml` and the migrations).
- `HabitCommandService.unarchive(ownerId, habitId)` calls `Habit.unarchive()`, which only sets
  `archived = false`. There is **no state guard**: unarchiving a habit that is already active
  succeeds and returns it unchanged (checked in `Habit.java`, 2026-12-07; the first draft of this
  contract wrongly said it returns `400`). It is also a second way to add an active habit: archive,
  create a new one, unarchive the old one.
- `PUT /habits/{id}` (`UpdateHabitRequest`: `version`, `name`, `scheduledDays`) cannot change
  `archived`, so it is not a way around the cap.
- `HabitMapper.findActive(ownerId)` loads every row with `archived = FALSE` for one owner and is
  used by `week-overview`, `leaderboard`, `streaks-at-risk`, `due-today` and the CSV export.
  `idx_habits_owner (owner_id)` exists; there is no index on `archived`.
- `bulk-complete` is already capped at 100 ids per request (`HabitCommandService.bulkComplete`).
- Errors are JSON `ErrorResponse`, written by `GlobalExceptionHandler`. Existing statuses: `404`
  not found, `400` invalid state and validation, `409` version conflict and skip conflicts, `401`.
- The `habit-csv-export` contract lists "number of habits per client is not capped" as a known
  limitation and names this task as the fix; `docs/api-reference.md` line 1242 repeats it.

## Decisions (accepted on 2026-12-07; decisions 1, 2, 4 and 6 confirmed by the owner as proposed, 3 and 9 corrected by the owner, see below)

1. **What is counted: active habits only** (`archived = FALSE`). Archived habits do not count. The
   cap protects `findActive`, which only reads active rows; counting archived rows would punish
   clients for history that no endpoint loads in bulk. Alternative to confirm: count all rows.
   Consequence: `archive` and `delete` free a slot.
2. **Limit value: 100**, one global value, from the property `habits.max-active-per-client`
   (default 100), read through a `@ConfigurationProperties` or `@Value` in the service. Reason:
   it equals the existing `bulk-complete` cap, so one request can always address every active
   habit. Not per tier: no tier concept for quotas exists, and adding one is a separate task.
   The property must be `>= 1`; a smaller value fails startup.
3. **Two operations are gated: `create` and `unarchive` of an archived habit.** Both add one active
   habit. `unarchive` of a habit that is **already active** stays idempotent exactly as today (`200`,
   habit unchanged, same save and event as today) and is **never** subject to the cap check, also for
   a client at or above the limit: it adds no active habit. `400` for that case would be new
   behavior and is out of scope. The cap check therefore runs only when the loaded habit is archived.
4. **Rejection: `422 Unprocessable Entity`**, JSON `ErrorResponse` whose message names the
   **configured** limit, not a constant (`Active habit limit reached (100). Archive or delete a habit
   first.` for the default, `(5)` when the property is 5). New exception
   `HabitLimitReachedException` in `domain`, mapped in `GlobalExceptionHandler`. Not `409`: here
   `409` already means a version conflict that a client may retry, and a retry of a rejected create
   never succeeds. Alternative to confirm: `400`, consistent with `InvalidHabitStateException`.
5. **Check `>=`, not `>`.** A client with 99 active habits can create one more; a client with 100
   cannot. Count and insert run in the **same transaction**. Clients already above the limit (a
   cap introduced after the fact) keep every habit and every read keeps working; they only cannot
   create or unarchive until they are back under it. No data migration, no deletion.
6. **Concurrency: lock the owner row.** A plain count-then-insert lets two parallel creates at 99
   both pass and leave 101. The service takes `SELECT id FROM api_clients WHERE id = ? FOR UPDATE`
   first inside the transaction, then counts, then inserts, so create and unarchive for one client
   are serialised and different clients never wait on each other. **In `unarchive` the lock comes
   before the habit is read** (`habitMapper.findById`), not after: under MySQL's repeatable-read
   snapshot a read taken before the lock could see a stale `archived` flag and a stale count. One lock, one order: no deadlock
   between `create` and `unarchive`. Alternative to confirm: accept a small overshoot and document
   it (cheaper, no lock, but the cap is then advisory under load).
7. **Count query.** New `HabitMapper.countActive(ownerId)` (`SELECT COUNT(*) ... archived = FALSE`),
   served by `idx_habits_owner`. No new migration. `findActive` is not reused for counting: that
   would load the very rows the cap exists to bound.
8. **Side effects.** A rejected create or unarchive writes nothing, publishes no
   `DashboardChangedEvent`, and logs one `info` line with the client id and the limit (no habit
   name). Successful paths are unchanged, including the event.
9. **`bulk-complete` keeps its own cap of 100 ids**, independent of the property. If the property is
   raised above 100, one bulk request no longer addresses every active habit; that is accepted and
   documented, not coupled. (The first draft claimed the two caps stay equal; that holds only for
   the default.)
10. **No change for reads.** `GET` endpoints, `complete`, `uncomplete`, `skip`, `update`, `archive`,
   `delete` and the export behave exactly as before.

## Tests

- **Service (no Spring, mocks):** create below the limit succeeds; at `limit - 1` succeeds; at
  `limit` throws `HabitLimitReachedException` and `save` is never called; above `limit` (legacy
  client) throws; the rejection publishes no event; same three boundaries for `unarchive` of an
  **archived** habit; `unarchive` of an already active habit succeeds unchanged at `limit - 1`, at
  `limit` and above `limit`, with no count query; the owner lock is taken before `findById` in
  `unarchive` and before the count in both operations (verify call order); another client's habits
  are never counted; the message carries the configured limit (run with a non-default value).
- **Property:** default is 100; a custom value is honoured; `0` and negative fail startup.
- **Controller / MVC:** `422` with JSON `ErrorResponse` for create and for unarchive of an archived
  habit at the limit, also for `INTERNAL`, `TRUSTED` and `PUBLIC`; `200` for unarchive of an active
  habit at the limit; `201` at `limit - 1`; `Location` and body unchanged
  on success; `401` still first.
- **MySQL integration (real database, like the completion concurrency IT):**
  1. fill a client to `limit - 1`, run two creates in parallel threads, exactly one gets `201`,
     the other `422`, and the table holds exactly `limit` active rows (this test must fail
     without the lock);
  2. archive one at the limit, create succeeds, unarchive of the old one then returns `422`;
     unarchiving an active habit at the limit still returns `200`;
  3. delete one at the limit frees a slot;
  4. two different clients at the limit do not block or affect each other;
  5. a client seeded above the limit can still read, complete and archive, and cannot create.
- **Mutations the suite must kill:** `>=` → `>`; counting archived rows; counting all owners;
  no check in `unarchive`; check in `unarchive` also for an already active habit; lock after
  `findById` in `unarchive`; check after the insert; count outside the transaction; lock removed;
  lock taken after the count; event published before the check; cap hard-coded instead of read
  from the property; message with a hard-coded 100; `422` → `409` or `400`.

## Docs

- `docs/api-reference.md`: the `422` response on `POST /habits` and `POST /habits/{id}/unarchive`,
  the property, and the legacy-client behavior; remove the "not capped" sentence at line 1242 of the
  export section and replace it with the bound for clients within the limit (`366 × configured limit` rows,
  36,600 at the default). State that clients above the limit (legacy) are an exception and the
  memory concern is therefore **narrowed, not fully resolved**. Also document that `bulk-complete`
  stays at 100 ids regardless of the property.
- `docs/tasks/habit-csv-export.md`: mark the "Whole response in memory" limitation as **narrowed** by this
  task, not resolved (keep the history, add the date and the legacy-client exception).
- `curls.md`: one create that hits the limit, with `-i` to show the status.
- `README.md`: one line under Design decisions or configuration, whichever lists properties.

## Known limitations (to document, not fix here)

- **One global value.** No per-client or per-tier quota; changing it needs a restart.
- **The cap bounds habits, not completions.** Rows per export or history are still
  window × habits; the window bound from the export contract stays.
- **Clients already above the limit are not trimmed.** They are only blocked from growing, so the
  bound on `findActive` and on the export does not hold for them.
- **`unarchive` of an already active habit is not an error** (idempotent, as before), so it also
  re-publishes `DashboardChangedEvent` as before; not changed here.
- **Archived habits are unbounded.** They are never loaded in bulk, but `search` with
  `includeArchived=true` is paged and can still scan many rows.
- **The owner-row lock serialises all habit creation per client**, including for clients far below
  the limit. Acceptable for a habit tracker; it would matter for a bulk import endpoint.
