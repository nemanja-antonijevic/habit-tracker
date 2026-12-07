# Task: CSV export of a client's completions

## Goal

A caller should be able to download the completion history of all their active habits for a date
window as one CSV file, to open it in a spreadsheet or archive it. Today the only way is
`GET /habits/{id}/history`, one habit per call, paged JSON; a client with ten habits needs ten calls
plus paging, and gets no file.

## Current behavior (read from the code on 2026-11-30)

- `GET /habits/{id}/history` reads `habit_completions` directly, with optional inclusive `from` and
  `to` bound as `LocalDate` request parameters, paged, `completedOn` descending
  (`HabitCompletionRepository.findByHabitIdAndCompletedOnBetweenOptional`).
- `HabitCompletionRepository.findByHabitIdInAndCompletedOnBetween(habitIds, from, to)` already
  exists (added for `week-overview`): one inclusive `BETWEEN` query for many habits. No new
  repository method is needed.
- `habitMapper.findActive(ownerId)` returns all non-archived habits of a client in one call.
- `GET /habits/{id}` and the list endpoint run through `HabitResponseTransformer`, because tiers
  differ: `PUBLIC` does not see `scheduledDays`, `archived` or `createdAt`. The newer aggregate
  endpoints (`week-overview`, `leaderboard`) return the same fields for every tier.
- No endpoint returns anything but JSON today (`grep text/csv`, `Content-Disposition`: no hits).
- `ErrorResponse` is JSON, written by `GlobalExceptionHandler`.
- Query parameters of the newer endpoints are parsed from a `String` in the controller and rejected
  with `ResponseStatusException(400)` (the `calendar` lesson: binders accept `+10000-11`).
- A habit name is user input: `@NotBlank @Size(max = 255)`, any characters, including commas,
  quotes, line breaks and a leading `=`.

## Decisions (accepted on 2026-11-30; decisions 2, 3 and 7 confirmed by the owner as proposed)

1. **Endpoint.** `GET /habits/export?from=YYYY-MM-DD&to=YYYY-MM-DD`. Literal path, wins over
   `/{id}`. No `.csv` suffix and no `format` parameter: there is one format.
2. **Window is required and bounded.** Both `from` and `to` are mandatory, inclusive, strict
   `YYYY-MM-DD` (four ASCII year digits, a real calendar date, parsed from a `String`). `from` must
   not be after `to`, and the window may span at most **366 days** (inclusive count). Anything else
   is `400`. Reason: without a bound the response is every completion a client ever made, built in
   memory. `history` leaves both optional because it is paged; this endpoint is not.
3. **Who is listed.** Active habits only, as `week-overview`. A completion of an archived habit is
   not exported, including from before it was archived. Alternative to confirm: include archived
   habits, which would make the export a better backup but would expose `archived` to the `PUBLIC`
   tier by implication.
4. **Columns.** Header row `habit_id,habit_name,completed_on`, then one row per completion.
   `completed_on` is `YYYY-MM-DD`. Same columns for every client tier: no field here is gated by
   `HabitResponseTransformer`, and no `createdAt`, `scheduledDays` or `archived` column exists.
5. **Order.** `completed_on` ascending, then `habit_id` ascending. A total order, since
   (`habit_id`, `completed_on`) is unique. Not by name: a rename mid-window would reorder rows.
6. **Escaping (RFC 4180).** Fields containing a comma, a double quote, CR or LF are wrapped in double
   quotes, with each inner double quote doubled. Line separator is CRLF, also after the last row.
   Encoding UTF-8 without a BOM.
7. **Formula injection.** `habit_name` is the only user-controlled cell. If its first character is
   `=`, `+`, `-`, `@`, TAB or CR, the cell is prefixed with a single quote `'` before escaping, so a
   spreadsheet reads text instead of a formula. The export therefore differs from the stored name
   for such names; this is documented, not hidden. `habit_id` and `completed_on` are generated and
   never prefixed.
8. **Response headers.** `Content-Type: text/csv; charset=UTF-8` and
   `Content-Disposition: attachment; filename="habit-completions-<from>_<to>.csv"`, built only from
   the validated dates (no user input in the header). **Set on the `ResponseEntity`, not through
   `produces = "text/csv"`**: with `produces` the JSON error body of a `400` or `401` cannot be
   written for a caller that sends `Accept: text/csv`, and the real error turns into `406`.
9. **Source of truth and query count.** `habit_completions` (not the Kafka projection), two queries
   at most: `findActive`, then `findByHabitIdInAndCompletedOnBetween` for the listed habits. The
   completion query does not run when no habit is listed. Names come from the habits already
   loaded, never one lookup per row.
   **No database streaming, decided 2026-11-30:** the batch method returns the whole list and the
   response is written after it is complete. Streaming would commit `200` and the headers before the
   last row is read, so a database failure midway would give a truncated file that looks valid, and
   a slow client would hold a pool connection. A failure before the first byte is a clean `500`.
10. **Empty result.** `200` with the header row only, never `404` and never an empty body.
11. **Errors.** `401` for a missing, unknown or revoked `X-Api-Key`; `400` per decision 2, as the
    usual JSON `ErrorResponse`.
12. **Ownership and side effects.** Only the caller's habits; read-only, not cached, publishes no
    `DashboardChangedEvent`.

## Tests

- **Window parsing (no Spring):** valid pair; same day (one-day window); exactly 366 days accepted,
  367 rejected; `from` after `to`; missing `from`, missing `to`, both missing; `2026-2-1`,
  `2026-02-30`, `2026-13-01`, `+10000-01-01`, `2026-01-01 `, empty value.
- **CSV writer (no Spring):** plain row; name with a comma; with a double quote; with CR, with LF,
  with CRLF; with a non-ASCII character (`Šetnja`); each of the six formula prefixes gets the quote;
  a name that merely contains `=` in the middle does not; a name that already starts with `'` is
  not prefixed again; the last row ends with CRLF; header only for an empty input.
- **Service:** rows ordered by date, then habit id, with two habits completed on the same day;
  archived habits absent; another client's habits and completions never present; the boundary
  days `from` and `to` included, the days just outside excluded; one habit query and one
  completion query for several habits; a client with no active habits gets the header only and no
  completion query runs.
- **Controller:** exact header row and body for a known fixture; `Content-Type` and
  `Content-Disposition` exact values; same body for `INTERNAL`, `TRUSTED` and `PUBLIC`; `401`;
  `400` for each invalid window from decision 2 returns JSON `ErrorResponse`, **also when the request
  sends `Accept: text/csv`** (not `406`); routing is not captured by `/{id}`.
- **MySQL integration:** the completion query used here includes `from` and `to` and excludes the
  day before and the day after, on the real database. Already proved for the same repository
  method by `week-overview`; assert it again for a window of many days, not only a week.
- **Mutations the suite must kill:** no formula prefix; prefix applied to the id or date column;
  quote not doubled; comma without quoting; LF instead of CRLF; no CRLF after the last row; BOM
  added; order by name instead of habit id; ascending → descending; exclusive upper bound; accept
  367 days; accept 366 → 365 only; drop the archived filter; `produces = "text/csv"` instead of
  headers on the response (the `Accept: text/csv` error test must fail); header row omitted when
  empty; one completion query per habit.

## Docs

New endpoint 27 in `docs/api-reference.md` (overview table, columns, escaping and prefix rules,
behavior list, known limitations), a curl with `-o` and one with `-i` to show the headers in
`curls.md`, one line in `README.md` if it lists endpoints.

## Known limitations (to document, not fix here)

- **Active habits only**, including for past windows in which a now archived habit was active
  (decision 3).
- **Names are not stored verbatim in the file** when they start with a formula character
  (decision 7); a reader that imports the CSV back must strip the leading quote.
- **Excel and UTF-8 without a BOM.** Some Excel versions open the file with the wrong encoding;
  importing as UTF-8 works. Not fixed, since a BOM breaks other consumers.
- **Whole response in memory (accepted by the owner, 2026-11-30).** Rows are bounded by 366 days
  times the number of active habits, and the number of habits per client is **not capped** (verified
  by the owner in the create path, configuration and migrations), so the window does not bound
  memory. Accepted for this version: `findActive` already loads every active habit of a client in
  `week-overview`, `leaderboard`, `streaks-at-risk` and `due-today`. The fix is a separate task (cap
  on habits per client), not streaming (decision 9).
  **Narrowed on 2026-12-07 by the active-habit quota:** clients within
  `habits.max-active-per-client` have at most `366 × configured limit` export rows (36,600 at
  the default 100). Legacy clients already above the cap retain their habits and remain an
  exception, so whole-response memory is narrowed, not fully resolved. The original acceptance
  and no-streaming decision above remain history; this task adds no streaming.
- **Point-in-time.** A completion a second later is missing from a file produced a second earlier.
