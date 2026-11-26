# Task: week overview of a client's habits

## Goal

A caller should be able to see, for one ISO week, what happened on each of the seven days for every
active habit at once: kept, skipped, missed, still to come, or not part of the schedule. Today the
per-day answer exists only per habit and per month (`GET /{id}/calendar`); a client with ten habits
needs ten calls and then has to cut a week out of two months when the week crosses a month boundary.

## Current behavior (read from the code on 2026-11-26)

- `HabitCalendarClassifier.classify(date, createdDate, today, scheduledDays, completedDates,
  skippedDates)` is the single owner of the per-day status rule (calendar decision 13). Six
  statuses in `HabitCalendarStatus`, first match wins: `COMPLETED`, `SKIPPED`, `BEFORE_CREATION`,
  `NOT_SCHEDULED`, `PENDING`, `MISSED`.
- `getCalendar` loads one habit, then reads `habit_completions` and `habit_skips` for that habit with
  an inclusive `BETWEEN`, and skips both reads when the whole month is before creation or after
  today.
- `habitMapper.findActive(ownerId)` returns all non-archived habits of a client in one call.
- Skips for many habits load in one query: `skipRepository.findByHabitIdInAndSkippedOnBetween`.
  **Completions have no batch method.** `HabitCompletionRepository` only has per-habit queries, so
  reusing them here would be one query per habit.
- Skips are limited to one per habit per calendar month (`UNIQUE (habit_id, month_start)`), so a
  week that crosses a month boundary can contain two skips of the same habit.
- The creation date is `LocalDate.ofInstant(createdAt, clock.getZone())` (`habitCreationDate`);
  today is `LocalDate.now(clock)`. Both use the business zone, not UTC.
- Query parameters are validated in the controller with `ResponseStatusException(400)`, parsed from
  a `String` (the `calendar` lesson: the `YearMonth` binder accepted `+10000-11`).

## Decisions (accepted on 2026-11-26; decisions 1, 4 and 5 confirmed by the owner, implemented as proposed)

1. **Endpoint and parameter.** `GET /habits/week-overview?week=YYYY-Www`, an ISO-8601 week
   (`2026-W48`). `week` is optional; when it is missing, the current ISO week in the business zone
   is used. Literal path, wins over `/{id}`.
2. **Week definition.** ISO weeks: Monday to Sunday, week 1 is the week containing the first
   Thursday of the year. The year in `YYYY-Www` is the **week-based year**, not the calendar year,
   so `2026-W01` starts on 2025-12-29 and `2026-W53` ends on 2027-01-03. Never locale-dependent.
3. **Valid weeks.** Exactly four ASCII year digits, `-W`, two week digits from `01` to the number
   of weeks in that week-based year (52 or 53). `2026-W53` is valid (2026 has 53 weeks),
   `2025-W53` is `400`. Anything else is `400`: `2026-W1`, `2026-W00`, `2026-W54`, `2026-48`,
   `2026-w48`, `2026-W48-1`, `+10000-W01`, surrounding whitespace, empty value.
4. **Who is listed.** Active habits only (as `leaderboard`, `streaks-at-risk`, `due-today`).
   A habit whose creation date is **after the Sunday** of the requested week is not listed: its row
   would be seven `BEFORE_CREATION` days. A habit created during the week is listed, with
   `BEFORE_CREATION` on the days before its creation date.
5. **Response shape.** JSON array, one object per habit:
   `{ "id", "name", "days": { "<YYYY-MM-DD>": { "status": "<STATUS>" }, ... } }`. `days` always
   has exactly seven entries, Monday to Sunday in ascending order, and each value is the existing
   `CalendarDayResponse`, so a day looks the same here as in `calendar`. Same fields for every
   client tier (no `HabitResponseTransformer`).
6. **Order.** `name` ascending, then `id` ascending (total order).
7. **Classification.** Every day goes through `HabitCalendarClassifier.classify`. No status logic
   in the service, the controller or the DTO; the rule and its precedence stay in one place.
8. **Source of truth and query count.** Completions from `habit_completions`, skips from
   `habit_skips`, both read with an inclusive `BETWEEN Monday AND Sunday` for all listed habits at
   once. At most three queries per request regardless of habit count: `findActive`, one completion
   query (a new batch repository method), one skip query. Neither history query runs when no habit
   is listed or when the whole week is after today. Not the Kafka projection, so a completion made
   a moment ago is visible at once.
9. **Empty result.** `200` with `[]`, never `404`.
10. **Errors.** `401` for a missing, unknown or revoked `X-Api-Key`; `400` per decision 3.
11. **Ownership and side effects.** Only the caller's habits; read-only, not cached, publishes no
    `DashboardChangedEvent`.

## Tests

- **Week parsing (no Spring):** every valid and invalid example from decision 3; `2026-W01` maps to
  2025-12-29..2026-01-04; `2026-W53` maps to 2026-12-28..2027-01-03.
- **Service:** seven days per row in ascending order; a habit created on Wednesday has
  `BEFORE_CREATION` Monday and Tuesday; a habit created after Sunday is absent; archived habits
  absent; order by name, then id; a week crossing a month boundary (`2026-W49`,
  2026-11-30..2026-12-06) shows both skips of one habit; a future week reads neither history
  repository; a client with no active habits gets `[]` and no history query runs; one completion
  query and one skip query for several habits; another client's habits are never returned.
- **Clock boundary:** `Clock.fixed` just after midnight in a business zone that differs from UTC,
  so that both the default week and `PENDING`/`MISSED` for today come out wrong if the
  implementation uses the UTC date. Include a Monday 00:30 in the business zone, where the UTC
  date is still the previous Sunday and therefore the previous ISO week.
- **Controller:** exact response fields, default week when `week` is missing, `[]`, `401`, routing
  is not captured by `/{id}`, `400` for each invalid `week` from decision 3.
- **MySQL integration (`Between` boundaries):** the new batch completion query includes Monday and
  Sunday, excludes the Sunday before and the Monday after, and does not return completions of a
  habit whose id is not in the list. Lesson of `BetweenBoundsMySqlIT`: inclusivity is proved by
  the database, not by the endpoint test.
- **Mutations the suite must kill:** Sunday-start week (`WeekFields.SUNDAY_START` or a locale);
  calendar year instead of week-based year; accept `2025-W53` (lenient parsing rolls it into
  2026-W01); exclusive upper bound on the completion query; drop the "created after Sunday" filter;
  include archived habits; order by id only; system date instead of the injected clock; one
  completion query per habit instead of one batch query; skip the "no habits" guard (check what the
  empty `IN` list does on MySQL before deciding the guard is cosmetic).

## Docs

New endpoint 26 in `docs/api-reference.md` (overview table, response record, behavior list, known
limitations), a curl for the current week and one for an explicit week in `curls.md`, one line in
`README.md` if it lists endpoints.

## Known limitations (to document, not fix here)

- **Current schedule, not historical**, as in `calendar`, `streak-history` and `leaderboard`: past
  days are classified against today's `scheduledDays`.
- **No archive date.** An archived habit is simply absent, including from past weeks in which it
  was active. `calendar` still shows it.
- **Point-in-time.** A completion a second later changes today's status.

## Implementation verification (2026-11-26)

- Decisions 1, 4 and 5 were confirmed and implemented as proposed. Implemented `IsoWeek` (parse,
  `containing`, Monday invariant in the constructor), `WeekOverviewResponse`, the batch method
  `HabitCompletionRepository.findByHabitIdInAndCompletedOnBetween`,
  `HabitQueryService.getWeekOverview` and literal endpoint 26.
- **Empty `IN` list.** Measured on MySQL 8.0.36: a literal `IN ()` is a syntax error, but the
  derived query with an empty id list returns an empty result. The "no habits" guard therefore
  saves two queries; correctness does not depend on it.
- **Cold review, material finding before commit (closed).** The first suite only used years whose
  1 January falls on a Wednesday or Thursday, where 1 and 4 January give the same Monday. The
  mutation `LocalDate.of(year, 1, 4)` → `LocalDate.of(year, 1, 1)` survived with zero failures.
  Cases for 2027 (Friday), 2022 (Saturday) and 2023 (Sunday) were added to `parse`, `containing`
  and the HTTP test; the mutation is now killed (8 assertions in `IsoWeekTest`, 11 in total).
- Non-material review items, all closed: the constructor accepted a non-Monday date; a test that
  checked MySQL rather than the application (removed); expected dates chosen with a ternary in a
  parameterized test (now `@CsvSource`); one HTTP test covering seven concerns (split).
- Independent `./mvnw -q clean verify` after the fixes: **515 Surefire + 38 Failsafe = 553 tests**,
  zero failures, errors or skips (counted from the fresh XML reports).
- Mutations: the 11 listed above were reported killed by the implementer. Independently rerun in a
  separate copy, each with a green no-change control: 1 → 4 January (killed after the fix), UTC
  date instead of the business clock (killed, 3 failures), Monday check removed from the
  constructor (killed, 3 failures).
