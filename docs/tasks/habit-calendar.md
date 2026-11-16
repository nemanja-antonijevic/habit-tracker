# Task: monthly calendar of a habit

## Goal

A caller should be able to see, for one habit and one calendar month, what happened on every day of
that month: kept, skipped, missed, still to come, or not part of the schedule. Today the same
information is only available as aggregates (`completion-rate`, `weekday-breakdown`,
`monthly-breakdown`) or as streak runs (`streak-history`); none of them answers "what happened on
the 14th".

## Current behavior

- `GET /habits/{id}/history` lists completions only, newest first, paginated. It says nothing about
  skipped, missed or unscheduled days.
- Skips live in `habit_skips` (`skipped_on`, `month_start`, `UNIQUE (habit_id, month_start)`), so a
  habit has at most one skip per calendar month. A day is either completed or skipped, never both:
  `POST /skip` rejects an already completed day and `POST /complete` rejects an already skipped day.
- `getStreakHistory` already reads the authoritative `habit_completions` table and `habit_skips`
  directly (`findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc`,
  `findByHabitIdAndSkippedOnBetween`). `getWeekdayBreakdown` reads the Kafka projection
  `habit_completion_stats` instead.
- `Habit.isScheduledFor(LocalDate)` answers whether a date is in the current `scheduledDays`.
- Creation date and "today" come from the application `Clock` and its business time zone
  (`habitCreationDate`, `LocalDate.now(clock)`).

## Decisions (accepted; decisions 3, 5 and 8 confirmed on 2026-11-16)

1. **Endpoint.** `GET /habits/{id}/calendar?month=YYYY-MM`. `month` is required.
2. **Response shape.** A map keyed by `LocalDate` (ISO `YYYY-MM-DD`) in ascending order, each value
   an object `{ "status": "<STATUS>" }`. The value is an object, not a bare string, for the same
   reason `MonthlyBreakdownResponse` is a record: the shape can grow without breaking callers.
3. **Every day of the month appears.** The map always has `YearMonth.lengthOfMonth()` entries,
   including days before the habit existed and days in the future, so the shape depends only on the
   month, never on the data. (Same rule as `monthly-breakdown`: every month appears.)
4. **Statuses**, evaluated in this order, first match wins:
   1. `COMPLETED` — a row in `habit_completions` for that date.
   2. `SKIPPED` — a row in `habit_skips` for that date.
   3. `BEFORE_CREATION` — the date is before the habit's creation date.
   4. `NOT_SCHEDULED` — the weekday is not in the habit's current `scheduledDays`.
   5. `PENDING` — scheduled, and the date is today or later.
   6. `MISSED` — scheduled, strictly before today, no completion and no skip.
5. **Completion beats schedule.** A completion on a weekday that is no longer scheduled is
   `COMPLETED`, not `NOT_SCHEDULED`: the endpoint reports what happened, not what was due (as
   `monthly-breakdown`, unlike `completion-rate`). Same for a completion before the creation date,
   if one ever exists.
6. **Completion beats skip.** `COMPLETED` is checked before `SKIPPED`. The write path makes the two
   mutually exclusive, so this only decides what a corrupt row pair would show; the authoritative
   completion wins.
7. **Today.** A scheduled today without completion or skip is `PENDING`, not `MISSED`: the day is
   not over and the caller can still complete it.
8. **Months outside the habit's life are valid.** A month entirely before the creation date returns
   all `BEFORE_CREATION` and neither completions nor skips are read. A future month returns `PENDING`
   / `NOT_SCHEDULED` only. Neither is an error.
9. **Source of truth.** Completions from `habit_completions` and skips from `habit_skips`, both
   read for the month with an inclusive `BETWEEN first day AND last day`. Not the Kafka projection,
   so a completion made a moment ago is visible at once.
10. **Statuses of errors.** `400` for a missing or malformed `month` (anything not `YYYY-MM`, e.g.
    `2026-13`, `2026-1`, `2026-11-05`), or a non-numeric `id`; `401` for a missing, unknown or
    revoked `X-Api-Key`; `404` for a missing habit or one owned by another client.
11. **Archived habits stay readable.** Ownership, not archive state, controls access.
12. **Read-only.** Not cached, publishes no `DashboardChangedEvent`.
13. **One place owns the classification.** The rule in decision 4 lives in a single method that
    takes `(date, createdDate, today, scheduledDays, completedDates, skippedDates)` and returns a
    status. The service only loads data, builds the sets and maps the month through that method. No
    status logic in the controller or the DTO.

## Tests

- **Classification unit test** (no Spring), one case per status plus the order of precedence:
  completion on an unscheduled day, completion on the same date as a skip, today scheduled and
  undone, yesterday scheduled and undone, creation date itself, the day before creation.
- **Service:** month length for a 30-day month, a 31-day month, February in a leap year and in a
  non-leap year; a month before creation reads neither repository; a future month.
- **Controller:** forwarding, response shape and ascending key order, `400` for each malformed
  `month` above and for a missing one, `404`, parameterised cross-owner `404`.
- **MySQL integration (`Between` boundaries):** a completion on the first and one on the last day of
  the month are included, one on the last day of the previous month and one on the first day of the
  next month are not. Same for a skip. Lesson of `BetweenBoundsMySqlIT`: inclusivity is proved by
  the database, not by the endpoint test.
- **Mutations the suite must kill:** swap the order of decisions 4.1 and 4.2; use `<=` instead of
  `<` for `MISSED` against today (today becomes `MISSED`); drop the `BEFORE_CREATION` check; use
  `isScheduledFor` before the completion check (decision 5); replace `lengthOfMonth()` with a
  constant 30; read the month's skips with an exclusive upper bound.

## Docs

New endpoint 23 in `docs/api-reference.md` (overview table, `CalendarDayResponse` in the data
model, status table, behavior list, known limitations), a curl in `curls.md`, one line in
`README.md` if it lists endpoints.

## Known limitations (documented in the API reference, not fixed here)

- **Current schedule, not historical.** Past days are classified against today's `scheduledDays`,
  so changing the schedule rewrites how last month looks (`MISSED` becomes `NOT_SCHEDULED` and the
  other way round). Same limitation as `completion-rate` and `weekday-breakdown`.
- **Archived habits keep trailing `MISSED` days.** There is no archive date, so every scheduled day
  after archiving, up to today, is `MISSED`. Same as `monthly-breakdown` showing trailing zeros.
- **Skipped day after a schedule change.** A skip recorded on a weekday later removed from the
  schedule is still `SKIPPED`.

## Implementation verification (2026-11-16)

- Implemented `HabitCalendarStatus`, the pure `HabitCalendarClassifier.classify` method,
  `CalendarDayResponse`, `HabitQueryService.getCalendar` and endpoint 23 in `HabitController`.
- The authoritative completion and skip repositories are queried for the inclusive full month.
  Entire months before creation or in the future skip both history reads. A month overlapping the
  habit's lifetime still honors recorded-event precedence, including dates before creation.
- `LocalDate` map keys were verified through the real MVC/Jackson response: ISO dates in ascending
  order, with an object containing `status` as each value.
- Input conversion was checked with unannotated `@RequestParam YearMonth`: `2026-11` worked and
  `2026-13`, `2026-1`, `2026-11-05` failed with `400`. However, `+10000-11` and `-0001-11` were
  accepted. The endpoint therefore validates a String against exactly four ASCII year digits and
  a month from `01` to `12` before parsing to `YearMonth`. Tests also reject surrounding whitespace.
- The write guards were inspected: `HabitCommandService.completeExistingHabit` rejects a skip
  on today, and `HabitSkipService.skip` calls `Habit.validateSkipOn`, which rejects a completed date.
  The classifier separately tests an inconsistent completion/skip pair and gives completion priority.
- An independent `./mvnw clean verify` on 2026-11-16 passed: **361 Surefire tests and 33 Failsafe
  tests (394 total)**, no failures, errors or skips. The current report set confirms these totals.
  The earlier 375 + 33 count was obtained by summing XML reports after a non-clean run (48 Surefire
  reports rather than the current 47); the extra 14 tests cannot be attributed from the retained
  output, so that earlier total is not used as the clean-run result.
  Failsafe included all 19 `BetweenBoundsMySqlIT` cases on MySQL 8.0.36, including the five new
  monthly completion/skip boundary cases. First/last-day inclusion and neighboring-month exclusion
  were checked while respecting the one-skip-per-habit/month constraint.
- Existing parameterized cross-owner coverage was extended with `CALENDAR`; the new MVC tests
  cover statuses, serialization, archived habits, months outside the lifetime, malformed/missing
  month, non-numeric ID, missing habit, and missing/unknown/revoked API keys.
- API reference, curl examples and README were updated, including all three known limitations.

All six planned mutations were applied individually to a separate working copy and detected:

| Mutation | Detecting checks | Result |
|----------|------------------|--------|
| Check skip before completion | Classifier precedence | 1 assertion failure |
| Mark today as missed | Classifier and service clock cases | 3 assertion failures |
| Remove before-creation classification | Classifier and pre-creation service month | 4 assertion failures |
| Check schedule before completion | Classifier precedence and authoritative service history | 6 assertion failures |
| Use a constant 30 days | 31-day month and February cases | 3 assertion failures plus 2 invalid-date exceptions |
| Make the skip upper bound exclusive (`< to`) | Real MySQL repository boundary cases | 3 assertion failures, including the monthly last-day case |

The first five mutations used `HabitCalendarClassifierTest` and `HabitCalendarQueryServiceTest`;
the exclusive-bound mutation used the same tests plus `BetweenBoundsMySqlIT` in `verify`.
The production working tree retained the passing implementation throughout these mutation runs.
