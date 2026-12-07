# Habit Tracker — API Reference

Full specification of every HTTP endpoint. This is the source of truth for the API contract — update it with every endpoint change.

- **Base URL (local):** `http://localhost:8080`
- **Content-Type:** `application/json` (requests with a body)
- **Setup and run:** see [README.md](../README.md)
- **Quick copy-paste curl examples:** see [curls.md](../curls.md)

All routes live under `/habits`. JSON endpoints use `HabitController`; CSV export uses `HabitCsvExportController`.

## Authentication

`X-Api-Key` is **required on every `/habits` endpoint**. A `HandlerInterceptor` resolves the key before the controller runs and rejects the request with `401 Unauthorized` when the header is missing, when the key is unknown, or when the client row has `active = FALSE` (revoked). Authentication runs before request-body validation, so an invalid body sent with an unknown key returns `401`, not `400`.

There is no anonymous access. A client with tier `PUBLIC` is a provisioned identity like any other; it receives fewer response fields, not weaker authentication.

`X-Api-Key` also determines which data the caller sees. Every habit belongs to the API client that created it, and every read, write and delete is scoped to that owner, so a client can only reach its own habits. Requesting a habit owned by another client returns `404 Not Found`, identical to requesting an ID that does not exist — the two cases are deliberately indistinguishable, so no response reveals whether another owner's habit exists. See [ADR 0005](adr/0005-scope-habits-to-api-client-owners.md).

`owner_id` is `NOT NULL`: every habit row has an owner, including legacy rows created before ownership existed, which were backfilled to the `Local dev` client before this constraint was added. See [ADR 0005](adr/0005-scope-habits-to-api-client-owners.md).

Keys are provisioned directly in `api_clients`, but only their lowercase SHA-256 hashes are stored. SHA-256 is intentionally deterministic so the high-entropy API key can be resolved through a unique indexed lookup; unlike a user password, it is not verified by scanning salted password hashes. No credential is seeded by Flyway, so a fresh database rejects every request to `/habits` until a key is provisioned. Secure provisioning, rotation, and rate limiting are deferred backlog work.

Identity resolution is not cached: every request performs one database lookup. Revocation therefore takes effect immediately. The former 60-second `api-client-tiers` cache was removed together with the tier-only resolver — see [ADR 0004](adr/0004-accept-stale-client-tier-bounded-by-ttl.md), now superseded.

## Client tiers and response filtering

Once authenticated, habit responses are filtered according to the client's tier, resolved through the `api_clients` table to one of three values.

| Tier | `scheduledDays` | `archived` | `createdAt` |
|------|-----------------|------------|-------------|
| `INTERNAL` | included | included | included |
| `TRUSTED` | included | included | omitted |
| `PUBLIC` | omitted | omitted | omitted |

The fields `id`, `name`, `completionCount`, and `currentStreak` are returned for every tier. Hidden fields are physically absent from the JSON response rather than serialized as `null`.

Filtering applies to all endpoints that return `HabitResponse`, including paginated and list responses: endpoints 1, 2, 3, 4, 6, 7, 8, 9, and 12. Pagination metadata is unchanged by filtering.

## Endpoint overview

| # | Method | Path | Purpose | CQRS side |
|---|--------|------|---------|-----------|
| 1 | `POST` | `/habits` | Create a habit | Write |
| 2 | `GET` | `/habits` | List habits (paginated) | Write |
| 3 | `GET` | `/habits/{id}` | Get one habit by id | Write |
| 4 | `PUT` | `/habits/{id}` | Update the name and/or schedule (optimistic lock) | Write |
| 5 | `DELETE` | `/habits/{id}` | Delete a habit | Write |
| 6 | `POST` | `/habits/{id}/complete` | Mark as done today | Write + event |
| 7 | `POST` | `/habits/{id}/uncomplete` | Undo today's completion | Write + event |
| 8 | `POST` | `/habits/{id}/archive` | Archive (soft delete) | Write |
| 9 | `POST` | `/habits/{id}/unarchive` | Restore from archive | Write |
| 10 | `GET` | `/habits/{id}/history` | Days the habit was completed | Write (direct read) |
| 11 | `GET` | `/habits/{id}/stats` | Aggregate statistics | Read model (Kafka projection) |
| 12 | `GET` | `/habits/due-today` | Active habits scheduled for today and not yet completed | Write (direct read) |
| 13 | `POST` | `/habits/bulk-complete` | Mark many habits as done today (best-effort, per-item result) | Write + event |
| 14 | `GET` | `/habits/due-today/count` | Number of habits due today | Write (direct read) |
| 15 | `GET` | `/habits/stats` | Cross-habit dashboard summary over all active habits | Write + read model (Kafka projection) |
| 16 | `GET` | `/habits/{id}/completion-rate` | Completion rate over a date window | Read model (Kafka projection) |
| 17 | `POST` | `/habits/{id}/skip` | Forgive one scheduled day this calendar month without breaking the streak | Write + event |
| 18 | `GET` | `/habits/{id}/skip` | Read this calendar month's skip | Write (direct read) |
| 19 | `DELETE` | `/habits/{id}/skip` | Remove this calendar month's skip, freeing the month's allowance | Write + event |
| 20 | `GET` | `/habits/{id}/weekday-breakdown` | Completion rate over a window, split by weekday | Read model (Kafka projection) |
| 21 | `GET` | `/habits/{id}/monthly-breakdown` | Completions per calendar month, from creation to today | Read model (Kafka projection) |
| 22 | `GET` | `/habits/{id}/streak-history` | Streak series intersecting a date window | Write (direct read) |
| 23 | `GET` | `/habits/{id}/calendar` | Daily statuses for one calendar month | Write (direct read) |
| 24 | `GET` | `/habits/streaks-at-risk` | Live streaks that need a completion today | Write (direct read) |
| 25 | `GET` | `/habits/leaderboard` | Ranked list of the caller's habits by one metric | Write (direct read) |
| 26 | `GET` | `/habits/week-overview` | Daily statuses for all active habits in one ISO week | Write (direct read) |
| 27 | `GET` | `/habits/export` | CSV completion history for active habits in a bounded date window | Write (direct read) |

## Data model

### HabitResponse

Standard habit representation. Returned directly or inside a page/list by endpoints 1, 2, 3, 4, 6, 7, 8, 9, and 12. The fields present in JSON depend on the client tier described above.

| Field | Type | Description |
|-------|------|-------------|
| `id` | `long` | Habit identifier |
| `name` | `string` | Name |
| `scheduledDays` | `string[]` | Days of the week the habit is due, as `DayOfWeek` names (`"MONDAY"` … `"SUNDAY"`). A habit with all 7 days behaves like a daily habit. |
| `completionCount` | `int` | Total number of completed days |
| `currentStreak` | `int` | Current run of consecutive scheduled days, corrected at read time: the stored streak if the last completion was today, the previous scheduled day, or reachable by walking back through scheduled days that were skipped (see [endpoint 17](#17-skip-a-scheduled-day)), otherwise `0` |
| `archived` | `boolean` | Whether the habit is archived (soft delete) |
| `createdAt` | `string` (ISO-8601 instant) | Creation time |

Deliberately not exposed (internal fields): `version` (except as update input), `longestStreak`, `lastCompletedAt`.

### HabitCompletionResponse

One completed day. Returned by endpoint 10 as an array.

| Field | Type | Description |
|-------|------|-------------|
| `completedOn` | `string` (ISO-8601 date) | Date (`YYYY-MM-DD`) |

### HabitStatsResponse

Aggregate statistics. Returned by endpoint 11.

| Field | Type | Description |
|-------|------|-------------|
| `completionCount` | `long` | Total number of completed days |
| `longestStreak` | `int` | Longest streak ever recorded |
| `lastCompletedOn` | `string` (ISO-8601 date) \| `null` | Last completed date |
| `currentStreak` | `int` | Current streak, corrected at read time against the schedule (see endpoint 11) |

### HabitCompletionRateResponse

Completion rate over a date window. Returned by endpoint 16.

| Field | Type | Description |
|-------|------|-------------|
| `scheduled` | `long` | Number of scheduled occurrences in the effective window |
| `completed` | `long` | Of those, how many were actually completed |
| `rate` | `number` (0..1, scale 4) \| `null` | `completed / scheduled`, rounded `HALF_UP` to 4 decimals; `null` when `scheduled` is `0` (rate is undefined, not `0`) |

### WeekOverviewResponse

One active habit's seven-day view. Returned by endpoint 26, ordered by habit name and ID.

| Field | Type | Description |
|-------|------|-------------|
| `id` | `long` | Habit ID |
| `name` | `string` | Habit name |
| `days` | `object` | Seven ISO date keys, Monday through Sunday, each holding [CalendarDayResponse](#calendardayresponse) |

### WeekdayBreakdownResponse

Counts for one day of the week. Returned by endpoint 20, as the value of a map keyed by `DayOfWeek` (`MONDAY` to `SUNDAY`).

| Field | Type | Description |
|-------|------|-------------|
| `scheduled` | `long` | Number of times that weekday occurs in the effective window |
| `completed` | `long` | Of those, how many were actually completed |

### MonthlyBreakdownResponse

Count for one calendar month. Returned by endpoint 21, as the value of a map keyed by month in ISO `YYYY-MM` form.

| Field | Type | Description |
|-------|------|-------------|
| `completed` | `long` | Number of completions recorded in that month, within the habit's lifetime window |

### StreakAtRiskResponse

One habit whose positive live streak needs a completion today. Returned by endpoint 24 as an
unpaginated array, with identical fields for all client tiers.

| Field | Type | Description |
|-------|------|-------------|
| `id` | `long` | Habit ID |
| `name` | `string` | Habit name |
| `currentStreak` | `int` | Positive streak from the synchronous habit row, checked for liveness with skips |

### LeaderboardEntryResponse

One ranked habit. Returned by endpoint 25 as an unpaginated array, with identical fields for all
client tiers.

| Field | Type | Description |
|-------|------|-------------|
| `rank` | `int` | Competition rank (1, 1, 3): equal values share a rank and the next rank is skipped |
| `id` | `long` | Habit ID |
| `name` | `string` | Habit name |
| `value` | `int` | The value of the metric the caller asked for, always greater than zero |

### CalendarDayResponse

Status for one calendar day. Returned by endpoint 23 as the value of a map keyed by ISO date (`YYYY-MM-DD`).

| Field | Type | Description |
|-------|------|-------------|
| `status` | `string` | `COMPLETED`, `SKIPPED`, `BEFORE_CREATION`, `NOT_SCHEDULED`, `PENDING`, or `MISSED` |

### StreakSeriesResponse

One complete streak series intersecting the requested window. Returned by endpoint 22 in
chronological order.

| Field | Type | Description |
|-------|------|-------------|
| `start` | `string` (ISO-8601 date) | First completed date in the series |
| `end` | `string` (ISO-8601 date) | Last completed date in the series |
| `length` | `int` | Number of actual completion dates; a forgiven skip does not add to this count |
| `current` | `boolean` | Whether this series is currently alive under the habit's streak rules |

### HabitSkipResponse

One recorded skip. Returned by [endpoint 17](#17-skip-a-scheduled-day) and [endpoint 18](#18-read-this-months-skip).

| Field | Type | Description |
|-------|------|-------------|
| `skippedOn` | `string` (ISO-8601 date) | The scheduled date that was forgiven |

### ErrorResponse

Body of every error.

| Field | Type | Description |
|-------|------|-------------|
| `error` | `string` | Error message |

## Status codes

| Code | When |
|------|------|
| `200 OK` | Success with a body |
| `201 Created` | Habit created (with a `Location` header) |
| `204 No Content` | Success with no body (delete, remove skip) |
| `400 Bad Request` | Validation failed, malformed JSON, or an illegal state transition (`InvalidHabitStateException`) |
| `401 Unauthorized` | `X-Api-Key` missing, unknown, or belonging to a revoked client (`InvalidApiKeyException`). Raised by the interceptor before validation, so it takes precedence over `400` |
| `404 Not Found` | Habit does not exist, or is owned by another client (`HabitNotFoundException`) — the two cases are deliberately indistinguishable. On the skip read and remove endpoints also when the habit has no skip in the current calendar month (`HabitSkipNotFoundException`) |
| `409 Conflict` | Version mismatch on update; on `complete`, only when the single automatic retry loses the optimistic-lock race again (`HabitVersionConflictException`); on `skip`, a skip already exists for that habit in the current calendar month (`HabitSkipAlreadyUsedException`); on skip removal, the streak would change (`HabitSkipInUseException`) |
| `422 Unprocessable Entity` | The configured active-habit limit would be exceeded by create or by restoring an archived habit (`HabitLimitReachedException`) |

`GlobalExceptionHandler` (`@RestControllerAdvice`) centralizes the exception-to-status mapping.

### Active habits per client

`habits.max-active-per-client` is a global startup property, default **100**, validated to be at
least 1. Zero and negative values fail application startup. It applies equally to every client tier.
Only active (`archived = FALSE`) habits count. Archiving or deleting one frees a slot.

Create and restoring an archived habit lock the owner's `api_clients` row before counting and
writing in the same transaction. Restore locks before reading the habit as well, to avoid a stale
repeatable-read snapshot. Same-owner additions are serialized; distinct owners use distinct row locks.
At or above the configured limit, the request returns `422` with the actual configured limit:

```json
{ "error": "Active habit limit reached (100). Archive or delete a habit first." }
```

Rejected requests save no habit, publish no `DashboardChangedEvent`, and log one info line with
client ID and limit, without the habit name. Restoring an already active habit remains idempotent:
`200`, no count query, and the same save and event as before, even at or above the limit.

Legacy clients above the limit retain all their data and normal reads, completions, updates,
archiving and deletion. They cannot add an active habit until their count is below the limit.
No trimming or migration is performed. `bulk-complete` keeps its independent **100-ID** request
limit; raising the active-habit property above 100 does not enlarge a bulk request.

Known limitations: the quota is global and changes require restart; archived rows remain
unbounded; already-over-limit clients are an exception to active-result-size bounds. With the
existing owner-only index, count/filter work can still grow with archived history; no new index
is introduced. Owner-row locking also serializes additions for clients below the quota.

---

## 1. Create a habit

```
POST /habits
```

Request body:

| Field | Type | Constraints |
|-------|------|-------------|
| `name` | `string` | `@NotBlank`, `@Size(max = 255)` |
| `scheduledDays` | `string[]` | Optional. `DayOfWeek` names (`"MONDAY"` … `"SUNDAY"`). `@Size(min = 1)`: omit the field entirely to default to all 7 days (daily), but an empty array `[]` is rejected. |

Minimal (daily habit — no schedule sent):

```json
{ "name": "Read 30 min" }
```

With an explicit schedule (Mon/Wed/Fri):

```json
{ "name": "Workout", "scheduledDays": ["MONDAY", "WEDNESDAY", "FRIDAY"] }
```

**Response:** `201 Created`, header `Location: /habits/{id}`, body `HabitResponse`.

```json
{ "id": 42, "name": "Read 30 min", "scheduledDays": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"], "completionCount": 0, "currentStreak": 0, "archived": false, "createdAt": "2026-06-26T08:30:00Z" }
```

| Status | Condition |
|--------|-----------|
| `201` | Created |
| `400` | `name` empty or longer than 255 / `scheduledDays` is an empty array / malformed body |
| `422` | Active-habit count is at or above the configured limit |

**Active-habit quota:** `201` is unchanged when the count is below the configured limit, including
at `limit - 1`. At or above it, `422` with JSON `ErrorResponse` is returned. Authentication still
runs first. See [active habits per client](#active-habits-per-client).

## 2. List habits

```
GET /habits
```

Query parameters:

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `name` | `string` | _(no filter)_ | Filters by name, substring and case-insensitive (`SwIm` matches `Swim`). Empty or whitespace-only means no filter (returns all). |
| `includeArchived` | `boolean` | `false` | `false` = active only; `true` = include archived |
| `page` | `int` | `0` | Page index (zero-based) |
| `size` | `int` | `20` | Page size |
| `sort` | `string` | `createdAt,desc` (with `id,desc` as tie-breaker) | `field,asc\|desc` (e.g. `name,asc`) |

`page`/`size`/`sort` are Spring `Pageable` parameters. Both filters (name and archive) run in a single query (`search`, both conditions optional), so `totalElements` and the page count match the returned set.

**Default order:** when the client sends no `sort`, the list comes back `createdAt` descending (newest habits first), with `id` descending as a tie-breaker for habits created at the same instant. An explicit `?sort=` from the client takes precedence. The contract holds for both branches (`includeArchived=true` and `false`).

**Response:** `200 OK`, Spring `Page<HabitResponse>`.

```json
{
  "content": [ { "id": 42, "name": "Read 30 min", "scheduledDays": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"], "completionCount": 0, "currentStreak": 0, "archived": false, "createdAt": "2026-06-26T08:30:00Z" } ],
  "totalElements": 1,
  "totalPages": 1,
  "number": 0,
  "size": 20
}
```

By default the list returns active habits only; `?includeArchived=true` includes archived ones. `?name=` filters by name (substring, case-insensitive) and combines with `includeArchived` (e.g. `?name=read&includeArchived=true`).

## 3. Get one habit by id

```
GET /habits/{id}
```

| Path param | Type | Description |
|------------|------|-------------|
| `id` | `long` | Habit identifier |

**Response:** `200 OK`, `HabitResponse`.

| Status | Condition |
|--------|-----------|
| `200` | Found |
| `404` | Does not exist, or is owned by another client |

## 4. Update a habit

```
PUT /habits/{id}
```

Request body:

| Field | Type | Constraints |
|-------|------|-------------|
| `version` | `long` | `@NotNull` — current habit version (optimistic locking) |
| `name` | `string` | `@NotBlank`, `@Size(max = 255)` — new name |
| `scheduledDays` | `string[]` | Optional. `DayOfWeek` names. `@Size(min = 1)`: **patch-style** — omit the field to leave the existing schedule unchanged; send an array to replace it. An empty array `[]` is rejected. |

Rename only (schedule left untouched):

```json
{ "version": 3, "name": "Read 45 min" }
```

Change the schedule too:

```json
{ "version": 3, "name": "Read 45 min", "scheduledDays": ["TUESDAY", "THURSDAY"] }
```

**Response:** `200 OK`, `HabitResponse` (with `version` incremented in the database).

| Status | Condition |
|--------|-----------|
| `200` | Updated |
| `400` | Validation failed / `scheduledDays` is an empty array / malformed body |
| `404` | Does not exist, or is owned by another client |
| `409` | Request `version` does not match the database version (someone updated it in the meantime) |

## 5. Delete a habit

```
DELETE /habits/{id}
```

| Path param | Type | Description |
|------------|------|-------------|
| `id` | `long` | Habit identifier |

**Response:** `204 No Content`, no body.

| Status | Condition |
|--------|-----------|
| `204` | Deleted |
| `404` | Does not exist, or is owned by another client (including a repeated `DELETE` of an already-deleted habit) |

## 6. Mark as done

```
POST /habits/{id}/complete
```

No body. The server takes the date (`LocalDate.now()`). Increments `completionCount`, updates `currentStreak`/`longestStreak`, writes a history row, and emits `HabitCompletedEvent` to the Kafka topic `habit-completed`.

A repeated `complete` on the same day is a no-op — no duplicate row, no new event, streak unchanged.

Concurrent same-day completions converge to the same result regardless of timing: the request that loses the optimistic-lock race retries once against the fresh state (in a new transaction), so both callers receive `200` and all side effects (completion row, Kafka event, version bump) apply exactly once. `409` remains possible only when that single retry loses another optimistic-lock race.

**The habit can only be completed on a scheduled day.** If today is not in the habit's `scheduledDays`, the call is rejected with `400`. The streak counts consecutive *scheduled* days: completing on Friday and then Monday keeps the streak alive for a Mon/Wed/Fri habit, because Saturday and Sunday are not scheduled. It also stays alive across one scheduled day forgiven via [endpoint 17](#17-skip-a-scheduled-day) between the two completions.

**Cannot complete a day already skipped.** If today was already recorded as skipped for this habit, `complete` is rejected with `400` — a day is either completed or skipped, never both.

**Response:** `200 OK`, `HabitResponse`.

| Status | Condition |
|--------|-----------|
| `200` | Marked (or a no-op if already marked today) |
| `400` | Habit is archived, today is not a scheduled day, or today was already skipped |
| `404` | Does not exist, or is owned by another client |
| `409` | The single automatic retry lost another optimistic-lock race (rare) |

## 7. Undo today's completion

```
POST /habits/{id}/uncomplete
```

No body. Deletes today's history row, then recomputes `completionCount`, `currentStreak`, and `longestStreak` from the remaining completion history (walking consecutive scheduled days, so a gap breaks the run *unless the missed day was skipped* via [endpoint 17](#17-skip-a-scheduled-day)), and emits `HabitUncompletedEvent`. `currentStreak` is gated to the live window — if the latest remaining completion is not reachable from today (directly, via the previous scheduled day, or across a skipped day) it becomes `0`, while `longestStreak` still reflects the best past run, itself reconstructed with the same skip-forgiveness.

**Response:** `200 OK`, `HabitResponse`.

| Status | Condition |
|--------|-----------|
| `200` | Undone |
| `400` | Habit was not completed today, or is archived |
| `404` | Does not exist, or is owned by another client |

## 8. Archive a habit

```
POST /habits/{id}/archive
```

No body. Sets `archived = true` (soft delete — the habit and its history stay in the database). An archived habit cannot be completed or uncompleted (returns `400`).

Idempotent — a repeated `archive` is a no-op.

**Response:** `200 OK`, `HabitResponse`.

| Status | Condition |
|--------|-----------|
| `200` | Archived |
| `404` | Does not exist, or is owned by another client |

## 9. Restore from archive

```
POST /habits/{id}/unarchive
```

No body. Sets `archived = false`.

Idempotent for the archive flag — a repeated `unarchive` still performs its save and publishes the dashboard event.

**Response:** `200 OK`, `HabitResponse`.

| Status | Condition |
|--------|-----------|
| `200` | Restored from archive |
| `404` | Does not exist, or is owned by another client |
| `422` | The habit is archived and restoring it would exceed the active-habit quota |

**Active-habit quota:** restoring an archived habit returns `422` when the client's active count
is at or above the configured limit. The habit stays archived. An already active habit still
returns `200`, is saved and emits its dashboard event as before, with no quota count query.
The existing `404` ownership behavior is unchanged. See [active habits per client](#active-habits-per-client).

## 10. Completion history

```
GET /habits/{id}/history
```

| Path param | Type | Description |
|------------|------|-------------|
| `id` | `long` | Habit identifier |

Query parameters:

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `page` | `int` | `0` | Page index (zero-based) |
| `size` | `int` | `20` | Page size |
| `from` | `LocalDate` (`YYYY-MM-DD`) | _none_ | Only completions on or after this date. Omitted means unbounded below. |
| `to` | `LocalDate` (`YYYY-MM-DD`) | _none_ | Only completions on or before this date. Omitted means unbounded above. |

Read directly from the write-side table `habit_completions` (always accurate, synchronous). The order is fixed `completedOn` descending (most recent day first) — the client's `?sort=` does not apply, since history has one meaningful order.

Both `from` and `to` are optional and inclusive. Supplying only one bounds that side and leaves the other open; supplying neither returns the full history. When both are given, `from` must not be after `to`.

**Response:** `200 OK`, Spring `Page<HabitCompletionResponse>`.

```json
{
  "content": [
    { "completedOn": "2026-06-25" },
    { "completedOn": "2026-06-24" }
  ],
  "totalElements": 2,
  "totalPages": 1,
  "number": 0,
  "size": 20
}
```

| Status | Condition |
|--------|-----------|
| `200` | OK (empty `content: []` when there are no completed days, or none fall in the requested range) |
| `400` | `from` is after `to` |
| `404` | Does not exist, or is owned by another client |

## 11. Aggregate statistics

```
GET /habits/{id}/stats
```

| Path param | Type | Description |
|------------|------|-------------|
| `id` | `long` | Habit identifier |

Read from the read model `habit_completion_stats` (Kafka projection).

**Response:** `200 OK`, `HabitStatsResponse`.

```json
{ "completionCount": 7, "longestStreak": 5, "lastCompletedOn": "2026-06-25", "currentStreak": 4 }
```

| Status | Condition |
|--------|-----------|
| `200` | OK (zeros / `null` when there is no data) |
| `404` | Does not exist, or is owned by another client |

Behavior:
- **Eventual consistency** — the read model is filled asynchronously over Kafka. A call right after `complete` may return the old state until the consumer processes the event.
- **`currentStreak` is corrected at read time against the schedule** — the read model stores the streak from the last completion. If the last completion is reachable from today (today itself, the previous scheduled day, or across one or more scheduled days forgiven via [endpoint 17](#17-skip-a-scheduled-day)), it returns the stored value; otherwise `0` (the streak expired before an event arrived to reset it). For a daily habit (all 7 days) the previous scheduled day is simply yesterday.

## 12. Habits due today

```
GET /habits/due-today
```

Returns the active habits that are **due today**: scheduled for today's day of week and not yet completed today. "Today" is resolved server-side from the system clock — there is no date query parameter.

Query parameters:

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `page` | `int` | `0` | Page index (zero-based) |
| `size` | `int` | `20` | Page size |
| `sort` | `string` | _(unspecified)_ | `field,asc\|desc` Spring `Pageable` sort |

A habit is included only when **all four** hold:
- it is active (archived habits are excluded);
- today's `DayOfWeek` is in its `scheduledDays`;
- it has not been completed today;
- it has not been skipped today (see [endpoint 17](#17-skip-a-scheduled-day)).

Filtering runs in memory over the active habits (the schedule is a converted column, not queryable in SQL), then the result is paginated. This is fine at personal scale; it is not intended for large data sets.

**Response:** `200 OK`, Spring `Page<HabitResponse>`.

```json
{
  "content": [ { "id": 42, "name": "Workout", "scheduledDays": ["MONDAY","WEDNESDAY","FRIDAY"], "completionCount": 3, "currentStreak": 3, "archived": false, "createdAt": "2026-06-26T08:30:00Z" } ],
  "totalElements": 1,
  "totalPages": 1,
  "number": 0,
  "size": 20
}
```

| Status | Condition |
|--------|-----------|
| `200` | OK (empty `content: []` when nothing is due today) |

## 13. Bulk complete

```
POST /habits/bulk-complete
```

Mark many habits as done today in one call. "Today" is resolved server-side from the system clock — there is no date in the request.

**Why this exists alongside [endpoint 6](#6-mark-as-done).** The two are not redundant — they are two different *contracts* over the same operation, the same way Spring Data exposes both `save` and `saveAll`. Endpoint 6 is resource-scoped and fail-fast: it targets one habit and reports the outcome through the HTTP status (`404` for a missing habit, `400` for archived / off-day), which is the right ergonomics for the common single-habit case. Bulk-complete is best-effort: expected per-item outcomes always return `200` with each id's verdict in the body, and every id runs in its own transaction, so one bad id never rolls back the others — the right shape for a "close out the day" action over several habits. The shared domain logic is not duplicated: both paths funnel through the same `completeExistingHabit` method in `HabitCommandService`, so only the contract (error model, response shape, target cardinality) differs.

Request body (`BulkCompleteRequest`):

```json
{ "habitIds": [1, 2, 3] }
```

| Field | Type | Constraints |
|-------|------|-------------|
| `habitIds` | `long[]` | Required, non-empty, at most 100 ids |

**Best-effort semantics.** Each id is processed independently, in **its own transaction** — one bad id never rolls back the others. All expected per-item outcomes return `200 OK` with a per-item breakdown; the outcome is in the body, not the status code. For each id, exactly one bucket applies (checked in this order):

- `notFound` — no habit with that id, or the habit is owned by another client (the two are indistinguishable, and a foreign habit is never modified);
- `failed` — the habit exists but cannot be completed today (archived, or today is not a scheduled day); a permanent reason — retrying without changing the habit cannot succeed;
- `skipped` — already completed today (idempotent no-op, not an error);
- `conflicted` — a concurrent write raced this item and the bounded retry (one fresh-read attempt in a new transaction) also hit a conflict; a transient reason — the item produced no write and **may be retried**;
- `completed` — newly marked done today.

**Per-item transactions and concurrency.** Each id gets a fresh read, all checks, and the write in one transaction; an optimistic-lock conflict triggers at most one retry in a new transaction against fresh state (mirroring [endpoint 6](#6-mark-as-done), which converges to an idempotent `200` the same way). Only an exhausted retry lands in `conflicted`. Because items commit independently, an *unexpected* infrastructure or programming failure mid-request (not an expected per-item outcome) surfaces as `500` — items committed before the failure stay committed. The "always `200`" promise covers expected per-item outcomes, not system failures.

Each newly `completed` habit follows the same path as [endpoint 6](#6-mark-as-done): it writes a history row and emits `HabitCompletedEvent` after **its own** commit. `skipped`/`failed`/`notFound`/`conflicted` produce no write and no event.

A duplicate id within the same request (e.g. `[1, 1]`) completes on the first occurrence and is `skipped` on the second (the second attempt's fresh read sees the first one's commit), so the same id can appear in both `completed` and `skipped`.

**Response:** `200 OK`, `BulkCompleteResponse`.

```json
{ "completed": [1], "skipped": [2], "failed": [3], "notFound": [999], "conflicted": [] }
```

| Field | Type | Description |
|-------|------|-------------|
| `completed` | `long[]` | Newly marked done today |
| `skipped` | `long[]` | Already completed today |
| `failed` | `long[]` | Archived, or today is not a scheduled day (permanent — do not retry) |
| `notFound` | `long[]` | No habit with that id, or owned by another client |
| `conflicted` | `long[]` | Lost a concurrent race after one retry (transient — safe to retry) |

| Status | Condition |
|--------|-----------|
| `200` | Processed (see body for the per-item breakdown) |
| `400` | `habitIds` is missing, empty, or has more than 100 ids |
| `500` | Unexpected system failure mid-request; items committed before it stay committed |

## 14. Count of habits due today

```
GET /habits/due-today/count
```

Returns just the **count** of habits due today, without the habit payloads. "Due today" is defined exactly as for [endpoint 12](#12-habits-due-today) — the same predicate is shared in `HabitQueryService` so the two can never disagree. "Today" is resolved server-side from the system clock; there is no date query parameter and no pagination.

A habit is counted only when **all four** hold:
- it is active (archived habits are excluded);
- today's `DayOfWeek` is in its `scheduledDays`;
- it has not been completed today;
- it has not been skipped today (see [endpoint 17](#17-skip-a-scheduled-day)).

Like endpoint 12, the count is computed in memory over the active habits (the schedule is a converted column, not queryable in SQL). Fine at personal scale; not intended for large data sets.

**Response:** `200 OK`, `DueTodayCountResponse`.

```json
{ "count": 3 }
```

| Field | Type | Description |
|-------|------|-------------|
| `count` | `long` | Number of habits due today |

| Status | Condition |
|--------|-----------|
| `200` | OK (`{ "count": 0 }` when nothing is due today) |

## 15. Cross-habit dashboard stats

```
GET /habits/stats
```

Returns a single aggregate summary across **all active habits** — a dashboard header, not per-habit detail. Archived habits are excluded from every field. "Today" is resolved server-side from the system clock; there is no date query parameter and no pagination.

**Response:** `200 OK`, `HabitDashboardResponse`.

```json
{ "dueToday": 2, "completedToday": 1, "activeStreaks": 1, "longestActiveStreak": 4, "totalHabits": 3 }
```

| Field | Type | Description |
|-------|------|-------------|
| `dueToday` | `long` | Active habits scheduled for today, excluding any skipped today (see [endpoint 17](#17-skip-a-scheduled-day)) |
| `completedToday` | `long` | Of those due today, how many are already completed |
| `activeStreaks` | `long` | Active habits whose streak is still alive today |
| `longestActiveStreak` | `int` | Largest live streak among active habits; `0` when none is alive |
| `totalHabits` | `long` | Total active habits |

| Status | Condition |
|--------|-----------|
| `200` | OK (all fields `0` when there are no active habits) |

Behavior:
- **Two data sources, by design.** `dueToday` / `completedToday` / `totalHabits` come from the write side (direct read of active habits), so they are immediately consistent. `activeStreaks` / `longestActiveStreak` come from the read model `habit_completion_stats` (Kafka projection), so they are **eventually consistent** — in the short window after a `complete` before the consumer processes the event, a habit can count toward `completedToday` while its streak has not yet landed in the read model.
- **Streak liveness is corrected at read time against the schedule** — same rule as [endpoint 11](#11-habit-stats): a stored streak counts only if the last completion is reachable from today (today, the previous scheduled day, or across days forgiven via [endpoint 17](#17-skip-a-scheduled-day)), otherwise it is treated as `0`. The rule lives in one place (`Habit.isStreakAliveGiven`) shared by both endpoints so the two can never disagree.
- **No N+1.** The summary is computed with exactly two queries regardless of habit count: one for the active habits, one batch query for their latest completion stats.
- **Cached in Redis (cache-aside), keyed by date.** The response is cached under `dashboard-stats::<today>` with a 5-minute TTL. The cache is invalidated (whole `dashboard-stats` region cleared) *after commit* on any write that can affect the summary — `create`, `update`, `archive`, `unarchive`, `delete`, `complete`, `uncomplete`, `skip` and skip removal ([endpoint 17](#17-skip-a-scheduled-day), [endpoint 19](#19-remove-this-months-skip)), `bulkComplete` (once per completed item, after that item's own commit) — and again after the Kafka consumer updates the read model for `complete` / `uncomplete`. Because invalidation fires only after the transaction commits, a concurrent read cannot repopulate the cache with pre-commit state. The TTL is a safety net (missed invalidation, stalled consumer, manual data change), not the primary mechanism; it bounds how long a stale entry can live, but does not by itself close the eventual-consistency window described above.

## 16. Completion rate over a window

```
GET /habits/{id}/completion-rate?from=2026-07-01&to=2026-07-31
```

Returns how consistently a habit was kept over a date window: the ratio of completed scheduled days to total scheduled days. This is a historical consistency metric, not a current snapshot (see [endpoint 11](#11-habit-stats) for the snapshot). For the same window split by weekday, see [endpoint 20](#20-weekday-breakdown-over-a-window).

Query parameters:

| Param | Type | Required | Description |
|-------|------|----------|-------------|
| `from` | `LocalDate` (`YYYY-MM-DD`) | yes | Start of the window (inclusive) |
| `to` | `LocalDate` (`YYYY-MM-DD`) | yes | End of the window (inclusive) |

**Response:** `200 OK`, `HabitCompletionRateResponse`.

```json
{ "scheduled": 4, "completed": 3, "rate": 0.7500 }
```

| Status | Condition |
|--------|-----------|
| `200` | OK |
| `400` | `from` after `to`, or a required parameter is missing / unparseable |
| `404` | Habit does not exist, or is owned by another client |

Behavior:
- **Inclusive window, clamped to the habit's age.** Both `from` and `to` count. The effective start is `max(from, habitCreatedDate)` — scheduled occurrences before the habit existed are never counted (`createdAt` is converted to a date with the system default zone, consistent with the rest of the domain). If the effective start is after `to` the window is empty and the response is `{ "scheduled": 0, "completed": 0, "rate": null }` without touching the read model.
- **Numerator and denominator share the same effective window.** `completed` can therefore never exceed `scheduled`, so `rate` is always in `0..1`. The `UNIQUE(habit_id, completed_on)` constraint (migration V10) guarantees one completion row per day, so there is no double counting.
- **Day-of-week filtering happens in Java, not SQL.** Completed dates are read with a plain `BETWEEN` query, then filtered against the current `scheduledDays` using `LocalDate.getDayOfWeek()`. This deliberately avoids the database `DAYOFWEEK` function, whose weekday numbering differs between H2 and MySQL (and from Java's `DayOfWeek`).
- **`rate` is `null` vs `0`, on purpose.** `scheduled == 0` (nothing was ever scheduled in the window) returns `rate: null` — undefined, not zero. `scheduled > 0` with `completed == 0` returns `rate: 0.0000` — a defined zero rate. The rate is rounded `HALF_UP` to scale 4 (e.g. `1/3` → `0.3333`).
- **Eventual consistency.** Completed dates come from the read model `habit_completion_stats` (Kafka projection), so a very recent `complete` may not yet be reflected.

### Known limitation — schedule history

The rate is computed against the habit's **current** `scheduledDays` for the whole window. There is no schedule-change history, so if the schedule changed within the window the older portion is measured against today's schedule. A completion on a day that is no longer scheduled does not count toward `completed`. Historically accurate rates across schedule changes would require a separate schedule-history model, which is out of scope.

## 17. Skip a scheduled day

```
POST /habits/{id}/skip
```

No body. Records today (`LocalDate.now()`, server clock) as a forgiven miss for this habit, so the streak survives without a completion. At most one skip per habit per calendar month is allowed; the month is derived from the skipped date, not from when the call is made.

**The habit must be scheduled for today, active, and not already completed today.** Skipping a day that is not in `scheduledDays`, an archived habit, or a day already completed all return `400`. Symmetrically, [endpoint 6](#6-mark-as-done) rejects completing a day already skipped — a day is either completed or skipped, never both.

**At most one skip per calendar month.** A second skip attempt in the same month — even for a different date — returns `409`. To see whether the month's skip is used, call [endpoint 18](#18-read-this-months-skip); to take it back and free the month, call [endpoint 19](#19-remove-this-months-skip). The check runs twice: once against existing data before the insert (fast, common-case path) and once more via the database's `UNIQUE (habit_id, month_start)` constraint (`habit_skips` table), which is what actually closes the race if two skip requests for the same month land concurrently.

Skipping does not affect `completionCount`, does not appear in [history](#10-completion-history) or feed [completion rate](#16-completion-rate-over-a-window), and does not set `completedToday` in the [dashboard](#15-cross-habit-dashboard-stats). It removes the habit from [due-today](#12-habits-due-today) and its [count](#14-count-of-habits-due-today) for that day, and lets `currentStreak` survive the gap once a later completion is recorded (see [endpoint 6](#6-mark-as-done) and [endpoint 7](#7-undo-todays-completion)).

**Response:** `201 Created`, `HabitSkipResponse`.

```json
{ "skippedOn": "2026-07-08" }
```

| Status | Condition |
|--------|-----------|
| `201` | Skip recorded |
| `400` | Habit is archived, today is not a scheduled day, or today was already completed |
| `404` | Does not exist, or is owned by another client |
| `409` | A skip already exists for this habit in the current calendar month |

## 18. Read this month's skip

```
GET /habits/{id}/skip
```

Returns the skip recorded for this habit in the current calendar month (server clock). It answers "has this month's skip been used, and on which day" without having to trigger a `409` on [endpoint 17](#17-skip-a-scheduled-day).

**Response:** `200 OK`, `HabitSkipResponse`.

```json
{ "skippedOn": "2026-07-08" }
```

| Status | Condition |
|--------|-----------|
| `200` | A skip exists in the current calendar month |
| `404` | The habit does not exist or is owned by another client, or no skip has been used this month |

Only the current calendar month is exposed. Skips from earlier months are kept as history and are not returned here.

## 19. Remove this month's skip

```
DELETE /habits/{id}/skip
```

No body. Deletes the skip recorded in the current calendar month, so the month's single skip is available again and a new one can be recorded with [endpoint 17](#17-skip-a-scheduled-day). Use it to take back a skip pressed by mistake.

**Only the current calendar month's skip can be removed.** Skips from earlier months are historical records and are not reachable through this endpoint. A repeated `DELETE` returns `404` (nothing left to remove), not an idempotent `204`.

**Removal is refused when the streak depends on the skip.** The service recomputes `currentStreak` and `longestStreak` from the completion history twice, with and without the skip, using the same `Habit.calculateStreaks` calculation as [endpoint 7](#7-undo-todays-completion). If either value would change, the call returns `409` and nothing is deleted. This keeps the stored `longest_streak` derivable from completion and skip history. A skip that changes neither value is removable, including a redundant one whose day was completed afterwards and a skip on a streak that is already dead with or without it.

On success the dashboard cache is invalidated (`DashboardChangedEvent`), because [due-today](#12-habits-due-today), its [count](#14-count-of-habits-due-today) and the [dashboard](#15-cross-habit-dashboard-stats) all depend on whether today is skipped.

**Response:** `204 No Content`.

| Status | Condition |
|--------|-----------|
| `204` | Skip removed |
| `404` | The habit does not exist or is owned by another client, or there is no skip in the current calendar month (including a repeated `DELETE`) |
| `409` | Removing the skip would change `currentStreak` or `longestStreak` |

## 20. Weekday breakdown over a window

```
GET /habits/{id}/weekday-breakdown?from=2026-07-01&to=2026-07-12
```

Splits the window of [endpoint 16](#16-completion-rate-over-a-window) by day of the week: for every weekday in the habit's current schedule, how many times it occurred and how many of those were completed. Use it to see which days a habit is kept on and which it is missed on.

Query parameters:

| Param | Type | Required | Description |
|-------|------|----------|-------------|
| `from` | `LocalDate` (`YYYY-MM-DD`) | yes | Start of the window (inclusive) |
| `to` | `LocalDate` (`YYYY-MM-DD`) | yes | End of the window (inclusive) |

**Response:** `200 OK`, a map of `DayOfWeek` to [`WeekdayBreakdownResponse`](#weekdaybreakdownresponse). For a habit scheduled on Wednesday and Friday, with a completion on Saturday 2026-07-04 that is ignored because Saturday is not scheduled:

```json
{
  "WEDNESDAY": { "scheduled": 2, "completed": 1 },
  "FRIDAY": { "scheduled": 2, "completed": 2 }
}
```

| Status | Condition |
|--------|-----------|
| `200` | OK |
| `400` | `from` after `to`, or a required parameter is missing / unparseable |
| `404` | Habit does not exist, or is owned by another client |

Behavior:
- **Same calculation as endpoint 16.** Both endpoints run one shared window calculation (range check, owner lookup, clamp to the habit's age, counting, filtering by schedule). The `scheduled` and `completed` totals of endpoint 16 are the sums of the values returned here, so the two can never disagree.
- **Only scheduled weekdays appear, and they always appear.** The keys are exactly the habit's current `scheduledDays`. A scheduled weekday that does not occur in the window is present with `{ "scheduled": 0, "completed": 0 }`, so the shape of the response does not depend on the window.
- **Inclusive window, clamped to the habit's age.** Both `from` and `to` count, and the effective start is `max(from, habitCreatedDate)`. If the effective start is after `to`, every scheduled weekday is returned with zeros and the read model is not queried.
- **Completions on unscheduled days are ignored.** A completion on a weekday that is no longer in the schedule does not appear in the response, as in endpoint 16.
- **Read-only.** The endpoint changes nothing and publishes no `DashboardChangedEvent`.
- **Eventual consistency.** Completed dates come from the read model `habit_completion_stats` (Kafka projection), so a very recent `complete` may not yet be reflected.

### Known limitations

- **Schedule history.** The breakdown is computed against the habit's **current** `scheduledDays` for the whole window, the same limitation as [endpoint 16](#known-limitation--schedule-history).
- **The window is not bounded.** The service walks the window day by day, so the cost grows with its length, and a `to` far in the future (for example `9999-12-31`) means millions of iterations. Future days also count as scheduled. Only `from` is clamped (to the creation date); `to` is not.

## 21. Monthly breakdown

```
GET /habits/{id}/monthly-breakdown
```

No parameters. Returns how many times the habit was completed in each calendar month, from the month it was created through the current month. Use it to see the shape of a habit over its whole life. For a chosen window split by weekday instead, see [endpoint 20](#20-weekday-breakdown-over-a-window).

**Response:** `200 OK`, a map of month (`YYYY-MM`) to [`MonthlyBreakdownResponse`](#monthlybreakdownresponse), in ascending month order. For a habit created on 2026-07-20 with two completions in July, none in August, three in September and one on 2026-10-11 (today):

```json
{
  "2026-07": { "completed": 2 },
  "2026-08": { "completed": 0 },
  "2026-09": { "completed": 3 },
  "2026-10": { "completed": 1 }
}
```

| Status | Condition |
|--------|-----------|
| `200` | OK |
| `400` | `id` is not a number |
| `401` | Missing or unknown `X-Api-Key` |
| `404` | Habit does not exist, or is owned by another client |

Behavior:
- **Every month appears, including empty ones.** The keys are all months from the creation month to the current month, so a month without completions is present with `{ "completed": 0 }` and the shape does not depend on the data.
- **The window is the habit's lifetime, in the business time zone.** It starts on the creation date and ends today, and both days count. Month boundaries and "today" come from the application `Clock` and its business time zone, not UTC. The first month counts only from the creation date, and the current month only through today.
- **A habit created in the future returns `{}`.** The read model is not queried in that case.
- **Archived habits stay readable.** There is no archive date to shorten the window, so an archived habit keeps trailing months with `0` up to the current month.
- **Skips are not completions.** A [skip](#17-skip-a-scheduled-day) never adds to a month.
- **The current schedule is not applied.** Unlike [endpoint 16](#16-completion-rate-over-a-window) and [endpoint 20](#20-weekday-breakdown-over-a-window), a completion on a weekday that is no longer in `scheduledDays` still counts, because the endpoint reports what happened, not what was due.
- **Read-only.** The endpoint changes nothing, is not cached, and publishes no `DashboardChangedEvent`.
- **Eventual consistency.** Completed dates come from the read model `habit_completion_stats` (Kafka projection), so a very recent `complete` may not yet be reflected.

### Known limitations

- **One entry per month, unpaginated.** A habit that is years old returns one entry for every month since its creation (12 per year).
- **Out-of-window dates fail loudly.** The repository query is bounded to the creation date and today, so every returned date falls into a month of the response. If that contract were ever broken, the endpoint would return `500` rather than silently drop the completion.

## 22. Streak history

```
GET /habits/{id}/streak-history?from=YYYY-MM-DD&to=YYYY-MM-DD
```

Both date parameters are required and use ISO-8601 `YYYY-MM-DD` form. The endpoint returns each
streak series that intersects the inclusive requested window. It is useful for seeing both intact
runs and gaps in a habit's completion history.

**Response:** `200 OK`, a chronological array of [`StreakSeriesResponse`](#streakseriesresponse).
Each series is returned whole rather than clipped to the window. A series is included when
`start <= effectiveTo` and `end >= effectiveFrom`; therefore, a series ending on `from` or starting
on `to` is included, while one wholly outside the window is excluded.

Example response observed in a local Debug run on 2026-11-02 for a daily habit with one broken run
and a later run bridged by a skip (`from=2026-10-19&to=2026-10-27`):

```json
[
  { "start": "2026-10-20", "end": "2026-10-21", "length": 2, "current": false },
  { "start": "2026-10-23", "end": "2026-10-25", "length": 2, "current": false }
]
```

| Status | Condition |
|--------|-----------|
| `200` | OK; an empty effective window or no intersecting series returns `[]` |
| `400` | Missing or malformed date parameter, or `from` is after `to` |
| `401` | Missing, unknown, or revoked `X-Api-Key` |
| `404` | Habit does not exist, or is owned by another client |

Behavior:
- **Validation and effective window.** The raw range is validated first, so `from > to` returns
  `400`. Then `from` is clamped to the habit's creation date and `to` to today, using the
  application clock and its business time zone. If the effective start is after the effective end,
  the response is `[]` and neither completion nor skip history is read.
- **Whole-history calculation, window selection afterward.** The direct repository read loads
  completions from the habit's creation date through today, inclusive. The service calculates the
  streak series from that full history and then applies the inclusive window intersection in Java.
  The database bounds history; it does not apply the requested-window filter.
- **Completion and skip semantics.** Completions come from the authoritative `habit_completions`
  table. Skip dates can join scheduled gaps according to the existing domain streak rule, but a skip
  does not increment `length`. Continuity uses the habit's current schedule, not historical schedule
  versions; completions on unscheduled dates follow the existing domain rule.
- **Current marker.** `current` is calculated from the completion history and skip dates using the
  domain streak rule. `/stats` reads the Kafka-fed stats projection, so its current value may briefly
  differ after a completion.
- **Archived habits remain readable.** Ownership, not archive state, controls access.
- **Read-only.** The endpoint is not cached and publishes no `DashboardChangedEvent`.

### Known limitations

- The full completion and skip histories are loaded for each request; the endpoint is unpaginated
  and has no history cutoff.
- Historical schedule changes are not retained for this calculation. The current schedule is used
  throughout the requested history.

## 23. Habit calendar

```
GET /habits/{id}/calendar?month=YYYY-MM
```

`month` is required and must have exactly four year digits and two month digits, for example
`2026-11`. The response is a map of ISO dates to [CalendarDayResponse](#calendardayresponse),
with every day of the requested month in ascending order.

Example entries from November 2026 (the actual response contains all 30 days):

```json
{
  "2026-11-01": { "status": "BEFORE_CREATION" },
  "2026-11-07": { "status": "COMPLETED" },
  "2026-11-08": { "status": "SKIPPED" },
  "2026-11-09": { "status": "MISSED" },
  "2026-11-16": { "status": "PENDING" },
  "2026-11-17": { "status": "NOT_SCHEDULED" }
}
```

The first matching status wins, in this order:

| Status | Condition |
|--------|-----------|
| `COMPLETED` | An authoritative completion exists on the date |
| `SKIPPED` | A skip exists on the date |
| `BEFORE_CREATION` | The date is strictly before the habit's creation date |
| `NOT_SCHEDULED` | The weekday is outside the habit's current schedule |
| `PENDING` | Scheduled and today or later, with no completion or skip |
| `MISSED` | Scheduled and strictly before today, with no completion or skip |

| HTTP status | Condition |
|-------------|-----------|
| `200` | Calendar returned, including future months and months before creation |
| `400` | Missing or malformed `month` (e.g. `2026-13`, `2026-1`, `2026-11-05`), or non-numeric `id` |
| `401` | Missing, unknown, or revoked `X-Api-Key` |
| `404` | Habit does not exist or belongs to another client |

Behavior:
- **Every day appears.** There are exactly `YearMonth.lengthOfMonth()` entries, including leap days.
- **Calendar boundaries use the business clock.** Creation date and today use the application `Clock`
  and its time zone. Today is `PENDING` when scheduled and still undone.
- **Recorded events take precedence.** A completion stays `COMPLETED` after its weekday is removed
  from the schedule; a skip similarly stays `SKIPPED`. A completion wins if a corrupt date has both
  records. Within a month overlapping the habit's lifetime, recorded events also win before creation.
- **Months outside the habit's lifetime are valid.** An entire month before creation is all
  `BEFORE_CREATION`; an entire future month is `PENDING` / `NOT_SCHEDULED`. Neither history repository
  is read for these months, so even inconsistent records there do not override these responses.
- **Authoritative, immediate reads.** Both `habit_completions` and `habit_skips` are queried with
  inclusive first-day and last-day bounds. The Kafka projection is not used.
- **Archived habits stay readable.** Ownership controls access.
- **Read-only.** The endpoint is not cached, changes nothing, and publishes no `DashboardChangedEvent`.

### Known limitations

- **Current schedule, not historical.** Changing `scheduledDays` can change past `MISSED` days to
  `NOT_SCHEDULED`, or the reverse, as with `completion-rate` and `weekday-breakdown`.
- **Archived habits keep trailing `MISSED` days.** There is no archive date; scheduled undone days
  strictly before today remain `MISSED`, as `monthly-breakdown` keeps trailing zero months.
- **Skipped day after a schedule change.** A recorded skip remains `SKIPPED` even if its weekday is
  later removed from the schedule.


## 24. Streaks at risk

```
GET /habits/streaks-at-risk
```

There are no request parameters. The endpoint answers which of the caller's streaks will break
if their scheduled habits are not completed today. The result is a subset of `due-today`.

**Response:** `200 OK`, an unpaginated array of [StreakAtRiskResponse](#streakatriskresponse),
ordered by `currentStreak` descending, then `name` ascending (Java string order), then `id` ascending:

```json
[
  { "id": 7, "name": "Read", "currentStreak": 12 },
  { "id": 2, "name": "Walk", "currentStreak": 4 }
]
```

| Status | Condition |
|--------|-----------|
| `200` | Ranking returned; an empty result is `[]` |
| `401` | Missing, unknown, or revoked `X-Api-Key` |

Behavior:
- **All five conditions must hold.** The habit is active, scheduled today, not completed today,
  not skipped today, and has a positive streak still alive today. A habit without a last completion
  or with a stored streak of zero is never returned.
- **Synchronous source of truth.** The streak and last completion come from the habit row.
  `Habit.isStreakAtRisk` checks liveness through `isStreakAliveGiven` using recorded skips.
  Neither `HabitResponse.effectiveCurrentStreak` nor the Kafka projection is used.
- **One batch skip read.** Scheduled, not-completed-today candidates with a last completion are
  loaded for the caller. Their skips are read in one inclusive `BETWEEN` from the earliest last
  completion date to today, then grouped by habit ID. No per-habit queries are made; when there
  are no candidates, the skip repository is not called.
- **Business clock.** Today and last-completion dates use the injected application `Clock` and
  its business time zone.
- **Ownership and tiers.** Only the caller's active habits are considered. Every tier sees exactly
  `id`, `name` and `currentStreak`; no `HabitResponseTransformer` is applied.
- **Literal route.** `/habits/streaks-at-risk` is selected instead of `/{id}`.
- **Read-only.** Not cached, no state changes, and no `DashboardChangedEvent` is published.

### Known limitations

- **Two existing streak definitions.** `HabitResponse.currentStreak` ignores skips, while stats,
  the dashboard and this endpoint honor them. Stats and the dashboard use an eventually consistent
  Kafka projection; this endpoint uses the synchronous row. The new endpoint does not change the
  older APIs. The domain difference for a skip bridge is reproduced in a unit test; the relative
  legacy HTTP responses have not been measured here.
- **Current schedule, not historical.** Schedule changes can alter streak liveness, as with
  `streak-history` and `calendar`.
- **Point-in-time answer.** A later completion removes the habit from the ranking on the next request.

## 25. Leaderboard

```
GET /habits/leaderboard?metric=<metric>&limit=<n>
```

| Parameter | Required | Meaning |
|-----------|----------|---------|
| `metric` | yes | Exactly `currentStreak`, `longestStreak` or `completionCount` (case-sensitive, no surrounding spaces) |
| `limit` | no | Integer in `1..50` written as plain digits (no sign), default `10` |

**Response:** `200 OK`, an unpaginated array of [LeaderboardEntryResponse](#leaderboardentryresponse),
ordered by `value` descending, then `name` ascending (Java string order), then `id` ascending:

```json
[
  { "rank": 1, "id": 7, "name": "Read", "value": 12 },
  { "rank": 2, "id": 2, "name": "Run", "value": 5 },
  { "rank": 2, "id": 9, "name": "Walk", "value": 5 }
]
```

| Status | Condition |
|--------|-----------|
| `200` | Ranking returned; an empty result is `[]` |
| `400` | `metric` missing, unknown or differently cased; `limit` not an integer or outside `1..50` |
| `401` | Missing, unknown, or revoked `X-Api-Key` |

Behavior:
- **Metrics.** `longestStreak` and `completionCount` are the stored columns of the habit row.
  `currentStreak` is the *live* streak: the stored value if the streak is still alive today
  (`Habit.liveCurrentStreak`, which uses `isStreakAliveGiven` with recorded skips), otherwise `0`.
  The raw stored `currentStreak` is not used because it is not reset when a streak breaks.
- **Who is listed.** Only the caller's active habits, and only those whose value is greater than zero.
- **Rank.** Standard competition ranking over the whole ordered list, computed before `limit` is
  applied. `limit` cuts the list afterwards, so a tie that straddles the cut keeps its true rank and
  the tied habits beyond the cut are not shown.
- **One batch skip read, only for `currentStreak`.** Skips of the habits that have a last completion
  are read in one inclusive `BETWEEN` from the earliest last completion date to today, then grouped
  by habit ID. The other two metrics read no skips, and no per-habit queries are made.
- **Business clock.** Today and last-completion dates use the injected application `Clock` and its
  business time zone.
- **Tiers.** Every tier sees exactly `rank`, `id`, `name` and `value`; no `HabitResponseTransformer`
  is applied.
- **Literal route.** `/habits/leaderboard` is selected instead of `/{id}`.
- **Read-only.** Not cached, no state changes, and no `DashboardChangedEvent` is published.

### Known limitations

- **Three streak sources now coexist.** `HabitResponse.currentStreak` ignores skips; stats and the
  dashboard read the eventually consistent Kafka projection; this endpoint and endpoint 24 read the
  synchronous row and honor skips.
- **`longestStreak` is the row column here**, while `GET /habits/{id}/stats` reports
  `MAX(currentStreak)` of the projection. The two can differ while the projection lags.
- **Current schedule, not historical.** Schedule changes can alter streak liveness, as with
  `streak-history`, `calendar` and endpoint 24.
- **No completion rate.** It needs a date window and per-habit queries and is not a metric here.
- **Point-in-time answer.** A completion made a moment later changes the next response.


## 26. Week overview

```
GET /habits/week-overview?week=YYYY-Www
```

`week` is optional. When absent, the current ISO week in the application's business time zone is
used. When supplied, it must be exactly four ASCII year digits, `-W`, and two week digits valid
for that ISO week-based year. It is not locale-dependent or based on the calendar year:
`2026-W01` is 2025-12-29..2026-01-04; `2026-W53` is 2026-12-28..2027-01-03;
`2025-W53` is invalid because 2025 has only 52 ISO weeks.

**Response:** `200 OK`, an array of [WeekOverviewResponse](#weekoverviewresponse). Rows are ordered
by `name` ascending (Java string order), then `id` ascending. All client tiers receive exactly
`id`, `name` and `days`. Every row has exactly seven days in ascending date order.

Example for a weekday habit in `2026-W49`, with today at 2026-12-02:

```json
[
  {
    "id": 7,
    "name": "Read",
    "days": {
      "2026-11-30": { "status": "SKIPPED" },
      "2026-12-01": { "status": "SKIPPED" },
      "2026-12-02": { "status": "COMPLETED" },
      "2026-12-03": { "status": "PENDING" },
      "2026-12-04": { "status": "PENDING" },
      "2026-12-05": { "status": "NOT_SCHEDULED" },
      "2026-12-06": { "status": "NOT_SCHEDULED" }
    }
  }
]
```

| Status | Condition |
|--------|-----------|
| `200` | Week view returned; no eligible habits returns `[]` |
| `400` | Supplied `week` is malformed or does not exist in that ISO year |
| `401` | Missing, unknown, or revoked `X-Api-Key` |

Malformed examples include `2026-W1`, `2026-W00`, `2026-W54`, `2026-48`, `2026-w48`,
`2026-W48-1`, `+10000-W01`, surrounding whitespace and an empty value. An empty value is not
treated as the default week.

Behavior:
- **Active and owned habits only.** Only the caller's active habits created on or before Sunday
  are listed. A habit created during the week is included, with `BEFORE_CREATION` on earlier days.
  A habit created after Sunday is absent. A habit created on Sunday is included.
- **Same classification as calendar.** Every day uses `HabitCalendarClassifier.classify` and
  [calendar's status precedence](#23-habit-calendar); no second status rule is introduced.
- **Authoritative batch reads.** At most three habit-data queries are made: one active-habit
  query, one completion batch and one skip batch, independent of habit count. Both history
  reads include Monday and Sunday. Neither runs if no habit is listed or the entire week is
  after today. The Kafka projection is not used. Authentication performs its separate identity lookup.
- **Month and year boundaries are transparent.** One week can contain two skips of the same
  habit when they belong to different calendar months; both are retained.
- **Business clock.** Today, creation dates and the default ISO week use the injected application
  `Clock` and its time zone. Monday 00:30 in Europe/Belgrade belongs to the new ISO week even while
  UTC is still on Sunday. A scheduled undone today is `PENDING`, while an earlier day is `MISSED`.
- **Literal route and tiers.** `/habits/week-overview` is selected instead of `/{id}`. No
  `HabitResponseTransformer` is applied.
- **Read-only.** Not cached, no state changes, and no `DashboardChangedEvent` is published.

### Known limitations

- **Current schedule, not historical.** Past days use today's `scheduledDays`, as in calendar,
  streak history and leaderboard.
- **No archive date.** An archived habit is absent even from weeks in which it was active;
  the per-habit calendar remains readable for archived habits.
- **Point-in-time answer.** A completion made a moment later changes the next response.


## 27. CSV completion export

```
GET /habits/export?from=YYYY-MM-DD&to=YYYY-MM-DD
```

Both date parameters are required, with exactly four ASCII year digits, two month digits and two
day digits forming a real calendar date. The range is inclusive: `from <= to`, with at most
366 days counting both ends. A same-day range is valid. A 366-day range such as
`2024-01-01..2024-12-31` is valid; extending it through `2025-01-01` is not.

**Response:** `200 OK`, UTF-8 CSV without a BOM. The headers for the example range are:

```http
Content-Type: text/csv;charset=UTF-8
Content-Disposition: attachment; filename="habit-completions-2026-01-01_2026-03-31.csv"
```

The filename is constructed exclusively from validated dates. Every record, including the header
and the last data row, ends in CRLF. There are exactly three columns for every client tier:

| Column | Meaning |
|--------|---------|
| `habit_id` | Habit ID |
| `habit_name` | Current name of the habit, protected and escaped as described below |
| `completed_on` | Completed date in `YYYY-MM-DD` format |

The first row is always `habit_id,habit_name,completed_on`. With no matching completions, the
file consists of that header and its final CRLF; it is never an empty body. Data rows are ordered
by `completed_on` ascending, then `habit_id` ascending. Names are not used for ordering.

### Escaping and formula protection

Fields containing a comma, double quote, CR or LF are enclosed in double quotes, and each inner
double quote is doubled (RFC 4180). Non-ASCII characters such as `Š` remain UTF-8.

Only `habit_name` is user-controlled. If its first character is `=`, `+`, `-`, `@`, TAB or CR,
a single quote (`'`) is prepended **before** CSV escaping. Generated IDs and dates are never
prefixed. An equals sign in the middle of a name is left alone, and a name already starting with
a single quote receives no additional prefix. For example, `=SUM(1,2)` becomes the CSV cell
`"'=SUM(1,2)"`, including the CSV quoting required by the comma.

| Status | Condition |
|--------|-----------|
| `200` | CSV file, including a header-only file when there is no matching data |
| `400` | A date is missing, malformed, impossible, reversed, or the inclusive range exceeds 366 days |
| `401` | Missing, unknown, or revoked `X-Api-Key` |

Errors use JSON `ErrorResponse` (`{ "error": "..." }`), including for `Accept: text/csv` callers.
The CSV controller explicitly sets JSON on its scoped error responses. Successful responses set
CSV on the `ResponseEntity`; the route does not declare `produces = "text/csv"`, so it remains
selectable for JSON error requests as well. Other endpoints retain their existing error handling.

Behavior:
- **Only the caller's active habits.** Archived and other clients' habits are excluded. A completion
  from before a habit was archived is also excluded once that habit is archived.
- **Authoritative and inclusive.** Completions come directly from `habit_completions`, with inclusive
  `from` and `to` bounds. No projection, skips or current-schedule classification is involved.
- **Two habit-data queries at most.** One `findActive(ownerId)` call supplies IDs and names, then one
  batch completion query. No completion query runs for a client without active habits, and no
  per-row name lookup is performed. Authentication performs its separate identity lookup.
- **Same columns for every tier.** There are no `createdAt`, `scheduledDays` or `archived` columns,
  and no `HabitResponseTransformer` is applied.
- **Buffered response.** All database reads and CSV generation finish before successful response
  headers and bytes are returned. No database streaming is used; a read failure occurs before a
  successful download is committed.
- **Read-only.** Not cached, no changes to habit state, and no `DashboardChangedEvent` is published.

### Known limitations

- **Active habits only.** Past windows omit habits that are archived now.
- **Names are not always verbatim.** Formula protection adds a quote to certain names. Because an
  original name can already contain that leading quote, the CSV alone cannot guarantee a lossless
  name round trip; a reader must account for this when importing it back.
- **Excel and UTF-8 without a BOM.** Some Excel versions require explicitly importing the file as
  UTF-8 to display names correctly. A BOM is intentionally not added.
- **Whole response in memory, narrowed by the active-habit quota (2026-12-07).** For clients
  within the configured limit, an export has at most `366 × habits.max-active-per-client` rows,
  **36,600** at the default 100. Legacy clients already above the limit are not trimmed and remain
  an exception. The memory concern is narrowed, not fully resolved; the response is still buffered.
  The bulk-complete limit remains an independent 100 IDs.
- **Point-in-time.** A completion made a moment later is absent from an earlier export.
