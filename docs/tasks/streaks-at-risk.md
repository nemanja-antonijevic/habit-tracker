# Task: habits whose streak is lost if not completed today

## Goal

A caller should be able to ask one question across all of their habits: "which streaks will break
if I do nothing more today?" Today the pieces exist separately (`due-today` lists what is left,
`stats` counts live streaks), but nothing joins them: `due-today` does not say which of the due
habits carry a streak worth saving.

## Current behavior

- `GET /habits/due-today` (endpoint 12, `HabitQueryService.dueToday`) lists active habits that
  are scheduled today, not completed today and not skipped today. It is paginated in memory over the
  full filtered list and returns `HabitResponse`.
- `Habit.currentStreak` and `Habit.lastCompletedAt` live on the habit row and are updated
  synchronously by `Habit.complete`, which is skip-aware: it continues the streak through
  `isStreakAliveGiven(lastDate, today, skippedDates)`.
- `Habit.isStreakAliveGiven(lastCompletedOn, today, skippedDates)` answers whether the streak is
  still unbroken at `today`, treating a skipped scheduled day as bridged.
- `Habit.effectiveCurrentStreak` (used by `HabitResponse`) does **not** read skips. From reading the
  code, a streak bridged by a skip shows `currentStreak: 0` in `HabitResponse` but is alive for
  `stats` and for `Habit.complete`. The domain difference is now reproduced by a unit test
  (`effectiveCurrentStreak == 0`, skip-aware risk rule is true); relative legacy HTTP responses
  remain unmeasured. See Known limitations.
- `getDashboardStats` and `getStats` take the streak from the Kafka projection
  (`habit_completion_stats`), which is eventually consistent.
- Skips live in `habit_skips`; `findByHabitIdInAndSkippedOn` and `findByHabitIdInAndSkippedOnBetween`
  already load skips for many habits in one query.

## Decisions (accepted on 2026-11-23; decisions 3, 4 and 7 confirmed before implementation)

1. **Endpoint.** `GET /habits/streaks-at-risk`, no parameters. A literal path beats `/{id}` in
   Spring's matching, as `due-today` and `stats` already do.
2. **A habit is at risk iff all of these hold**, evaluated for `today = LocalDate.now(clock)` in the
   business zone:
   1. it is active (not archived);
   2. it is scheduled today (`isScheduledFor(today)`);
   3. it was not completed today (`wasCompletedOn(today, zone)` is false);
   4. it has no skip on today;
   5. its streak is alive at today and greater than zero (decision 3 defines how).
   Conditions 1-4 are exactly the `due-today` filter, so the result is always a subset of
   `due-today`.
3. **Source of the streak.** `Habit.currentStreak` + `Habit.lastCompletedAt` from the habit row, with
   `isStreakAliveGiven(lastCompletedDate, today, skippedDates)`. Not the Kafka projection (a
   completion made a moment ago must be visible at once, as in `calendar`, decision 9) and not
   `effectiveCurrentStreak` (it ignores skips). A habit with `lastCompletedAt == null` has no
   streak and is never at risk.
4. **Which skips are loaded.** Only skips between `lastCompletedDate` and `today`, for the due
   habits, in one query for all of them (`findByHabitIdInAndSkippedOnBetween`). No query per habit.
   The query needs the earliest `lastCompletedDate` across the due habits as its lower bound, and
   returns nothing for an empty id list (the dashboard code already guards this).
5. **Response.** A JSON array, ordered by `currentStreak` descending, then `name` ascending, then `id`
   ascending, so the order is total and the most valuable streak is first. Each element is
   `{ "id", "name", "currentStreak" }` in a new record. Not `HabitResponse`: its `currentStreak`
   comes from the skip-unaware method and would contradict the field this endpoint exists to report.
6. **No pagination.** The list is bounded by one client's habits and is a subset of what they own.
   (`due-today` pages; this endpoint does not, because the caller wants the whole ranking.) If the
   owner prefers `Page` for symmetry with `due-today`, say so before implementation.
7. **Tier handling.** `HabitResponseTransformer` filters `HabitResponse` by client tier. This
   endpoint does not use it and returns the same three fields to every tier.
8. **Empty result.** `200` with `[]`, never `404`.
9. **Errors.** `401` for a missing, unknown or revoked `X-Api-Key`. There is no input to reject.
10. **Ownership.** Only the calling client's habits (`habitMapper.findActive(ownerId)`).
11. **Read-only.** Not cached, publishes no `DashboardChangedEvent`.
12. **One place owns the rule.** The condition in decision 2.5 lives in one method
    (`isStreakAtRisk`-style, in the service or on `Habit`) that takes the habit, `today`, the zone and
    the skipped dates and returns a boolean. The controller does no filtering.

## Tests

- **Rule unit test** (no Spring), one case per condition: archived; not scheduled today; completed
  today; skipped today; no completion ever; streak 0; streak alive through the previous scheduled
  day; streak alive through a skipped scheduled day (the case where `effectiveCurrentStreak` and
  `isStreakAliveGiven` disagree); streak broken by one unskipped missed scheduled day; a non-scheduled
  day between the last completion and today (must not break the streak).
- **Service:** ordering by streak, then name, then id; an empty client; the skips are loaded by one
  repository call regardless of the number of habits; another client's habits are never returned.
- **Controller:** forwarding, response shape (exactly `id`, `name`, `currentStreak`), `[]`, `401`,
  and that `/habits/streaks-at-risk` is not routed to `/{id}`.
- **Clock boundary:** `Clock.fixed` just before and just after midnight in the business zone, with a
  zone that differs from UTC, so a UTC-day implementation fails.
- **MySQL integration:** the `Between` lower and upper bound on skips is inclusive (lesson of
  `BetweenBoundsMySqlIT`): a skip on `lastCompletedDate`'s next day and one on yesterday are seen.
- **Mutations the suite must kill:** drop the "not completed today" check; drop the "skipped today"
  check; use `effectiveCurrentStreak` instead of `isStreakAliveGiven` with skips; treat a streak of 0
  as at risk; sort ascending; load skips with an exclusive upper bound; use `LocalDate.now()` in
  the system zone instead of the injected clock.

## Docs

New endpoint 24 in `docs/api-reference.md` (overview table, new response record in the data model,
behavior list, known limitations), a curl in `curls.md`, one line in `README.md` if it lists
endpoints.

## Known limitations (documented in the API reference, not fixed here)

- **Two streak definitions already exist.** `HabitResponse.currentStreak` ignores skips; `stats`,
  the dashboard and this endpoint honor them. The new endpoint does not fix the older one.
- **Current schedule, not historical.** A schedule change after the last completion changes whether
  the streak is considered alive, as in `streak-history` and `calendar`.
- **"At risk" is a point-in-time answer.** It describes the instant of the request; completing the
  habit a second later removes it from the list.


## Implementation verification (2026-11-23)

- Decisions 3, 4 and 7 were confirmed before implementation, including the response shape and
  ordering in decision 5. No pagination or tier transformation was added.
- Implemented `Habit.isStreakAtRisk`, `StreakAtRiskResponse`, `HabitQueryService.getStreaksAtRisk`
  and literal endpoint 24. The domain method owns all five conditions; the service reads the
  caller's active rows, prefilters scheduled/not-completed candidates with a last completion,
  reads one batch of skips and ranks the resulting positive live streaks.
- Empty candidate lists do not query skips. The batch lower bound is the earliest last-completion
  date in the business clock zone and the upper bound is today, inclusive. Tests verify one batch
  call for multiple habits, grouping by habit ID and no projection or completion-history reads.
- The stored-zero case is constructed through completion, undo and schedule change using public
  domain methods. No reflection or production-only fixture hook was introduced. Unit tests stub
  only the database-assigned ID when testing ordering without a persistence adapter.
- The originally inferred skip-bridge difference was reproduced in a domain unit test:
  `effectiveCurrentStreak` is zero while `isStreakAtRisk` with yesterday's skip is true.
  This does not claim a measured comparison of the older `HabitResponse` and stats HTTP endpoints.
- MVC tests cover all three tiers, exact response fields, literal route selection, ranking ties,
  owner isolation, archived/completed/skipped/unscheduled/broken/never-completed exclusions,
  empty results and missing/unknown/revoked keys. They also show a synchronous row update changing
  the next response while the Kafka projection contains no entries, and reads leaving the habit
  version unchanged.
- Clock tests use `2026-11-22T22:59:59Z` and `2026-11-22T23:00:01Z`, across midnight in
  `Europe/Belgrade` while both instants are still November 22 in UTC.
- New MySQL cases verify the batch query includes both bounds, excludes dates outside the window
  and other habits, bridges yesterday's skip, and excludes a habit skipped today. Cross-month
  fixtures respect the one-skip-per-habit/month constraint.
- `./mvnw -q clean verify` passed: **385 Surefire tests + 35 Failsafe tests = 420 tests**, with
  zero failures, errors or skips. This total comes from the freshly cleaned report directories.
  `BetweenBoundsMySqlIT` executed all 21 cases on MySQL 8.0.36; all existing Redis/MySQL ITs passed.
- API reference, curl examples and README were updated, including all three known limitations.

Seven mutations were applied individually to a separate working copy and detected:

| Mutation | Assertion failures | Detecting checks |
|----------|--------------------|------------------|
| Drop not-completed-today check | 1 | Completed-today domain case |
| Drop skipped-today check | 2 | Domain case and batch grouping/service case |
| Use skip-unaware effective streak | 2 | Skip bridge domain case and batch grouping/service case |
| Allow a stored streak of zero | 1 | Public-domain undo/schedule-change fixture |
| Sort streak ascending | 1 | Streak/name/id ranking |
| Read batch skips with exclusive upper bound | 4 | Real MySQL bounds and skipped-today service case |
| Use system date instead of injected clock | 1 | Fixed business-midnight case |

The six non-database mutations used `HabitStreakAtRiskTest` and `StreaksAtRiskQueryServiceTest`;
the exclusive-bound mutation additionally ran `BetweenBoundsMySqlIT` via `verify`.
Each mutation caused assertion failures, with no test errors or skipped cases. The production
working tree retained the passing sources during these mutation runs.


## Review follow-up (2026-11-23)

- Independent review reproduced the full clean-run total of 385 + 35 = 420, with no failures or
  skips, and reported no material production finding. Its mutation checks additionally covered
  removal of the ID tiebreak and UTC-day substitution.
- Added a service comment explaining that the prefilter only reduces the batch skip query;
  `Habit.isStreakAtRisk` remains the final authority and rechecks all eligibility conditions.
- Replaced wildcard imports and inline fully qualified names in the new tests, moved the MySQL
  mapper field beside the other dependencies, used descriptive fixture names/method references,
  and added braces around helper loops and conditionals. No DevGuide file was available;
  these changes follow the concrete review suggestions and the repository's existing style.
- After these comment/style changes, the four affected unit/MVC test classes plus all 21
  `BetweenBoundsMySqlIT` cases passed: **53 targeted tests**, no failures, errors or skips.
