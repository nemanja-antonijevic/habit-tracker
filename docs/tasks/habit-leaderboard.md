# Task: leaderboard of a client's habits

## Goal

A caller should be able to ask "which of my habits is best by this measure?" and get a ranked,
bounded list. Today the numbers exist per habit (`HabitResponse`, `stats`) or as one dashboard
aggregate (`longestActiveStreak`), but nothing ranks habits against each other.

## Current behavior (read from the code on 2026-11-24)

- `Habit` carries `currentStreak`, `longestStreak` and `completionCount` as columns on the habit
  row, updated synchronously by `Habit.complete` and recomputed by the undo path. One
  `habitMapper.findActive(ownerId)` call yields all three for every active habit.
- **The stored `currentStreak` is not reset when a streak breaks.** It stays at the old value until
  the next completion. Ranking by the raw column would put a dead streak of 30 above a live
  streak of 5. Liveness is decided by `Habit.isStreakAliveGiven(lastDate, today, skippedDates)`
  (skip-aware); `Habit.effectiveCurrentStreak` decides it without skips.
- Skips for many habits load in one query: `skipRepository.findByHabitIdInAndSkippedOnBetween`
  (as `getStreaksAtRisk` and `getDashboardStats` already do).
- `GET /{id}/completion-rate` needs a `from`/`to` window, is computed per habit from the Kafka
  projection, has no batch repository method, and counts scheduled days without removing skips.
  Ranking by it would be N queries plus a third streak-like definition.
- Bad request parameters are rejected in the controller with `ResponseStatusException(400)` and a
  message (see `calendar`, `month`). There is no bean validation on query parameters.

## Decisions (accepted on 2026-11-24; decisions 2, 3, 4 and 6 confirmed by the owner before implementation)

1. **Endpoint.** `GET /habits/leaderboard?metric=<metric>&limit=<n>`. Literal path, wins over `/{id}`.
2. **Metrics: `currentStreak`, `longestStreak`, `completionCount`. Not `completionRate`.** The rate
   needs a window parameter, per-habit queries and a new skip rule; it is a separate task.
3. **What `currentStreak` means here.** The *live* streak: the stored `currentStreak` if
   `isStreakAliveGiven(lastCompletedDate, today, skipsBetween)` is true, otherwise 0. Skips come
   from one batch query for all habits with a last completion. Not the raw column (dead streaks),
   not `effectiveCurrentStreak` (ignores skips), not the Kafka projection (eventually consistent).
   `longestStreak` and `completionCount` are the stored columns; no skips are read for them.
4. **Who is listed.** Active habits only (as `due-today`, `stats` and `streaks-at-risk`), and only
   entries whose value is greater than zero. A leaderboard of zeros is noise.
5. **Order and rank.** Value descending, then `name` ascending, then `id` ascending (total order,
   same as `streaks-at-risk`). `rank` is standard competition ranking over the whole ordered list
   *before* `limit` is applied: equal values share a rank and the next rank skips (1, 1, 3).
6. **`limit`.** Default 10, allowed 1..50; anything else, or a non-integer, is `400`. `limit` cuts
   the ordered list after ranking, so a tie across the cut keeps its true rank and the tied
   habits that fall outside are simply not shown.
7. **`metric` is required.** Missing, unknown or differently cased value (`CurrentStreak`,
   `current_streak`) is `400`. It is parsed explicitly from a `String` (the `calendar` lesson:
   framework binders accept more than the contract says).
8. **Response.** JSON array of `{ "rank", "id", "name", "value" }` in a new record; `value` is the
   metric chosen by the caller. Same fields for every client tier (no `HabitResponseTransformer`).
9. **Empty result.** `200` with `[]`, never `404`.
10. **Errors.** `401` for a missing, unknown or revoked `X-Api-Key`; `400` per decisions 6 and 7.
11. **Ownership and side effects.** Only the caller's habits; read-only, not cached, publishes no
    `DashboardChangedEvent`.
12. **One place owns each rule.** The live-streak rule is one method (`Habit.liveCurrentStreak`-style:
    takes `today`, zone and skipped dates, returns the int). The ranking (order, rank, limit) is one
    service method that takes already-computed values. The controller only parses and forwards.

## Tests

- **Live-streak rule (no Spring):** completed today; completed on the previous scheduled day;
  alive through a skipped scheduled day; broken by one unskipped missed scheduled day (stored 30,
  live 0); non-scheduled day between last completion and today does not break it; never completed.
- **Ranking (no Spring):** descending order; tie by name, then id; shared rank and skipped rank
  (1, 1, 3); `limit` cutting inside a tie keeps the true rank; zero values excluded; archived
  excluded; empty client.
- **Service:** one skip query regardless of habit count and none for `longestStreak` and
  `completionCount`; another client's habits never returned.
- **Controller:** exact response fields, `[]`, `401`, routing is not captured by `/{id}`; `400` for
  missing/unknown/miscased `metric`, `limit` 0, 51, -1, `abc`, empty; default limit is 10.
- **Clock boundary:** `Clock.fixed` across midnight in the business zone with a zone that differs
  from UTC (as in `streaks-at-risk`), so a UTC-day implementation fails.
- **MySQL integration:** skip bounds inclusive on both ends (lesson of `BetweenBoundsMySqlIT`).
- **Mutations the suite must kill:** rank by the raw stored `currentStreak`; use
  `effectiveCurrentStreak`; sort ascending; drop the id tiebreak; dense rank instead of competition
  rank; apply `limit` before sorting (cutting an already sorted list before assigning ranks is an equivalent mutant: a rank depends only on the entries before it); include zero values; include archived habits; exclusive upper
  bound on skips; system date instead of the injected clock; default limit changed.

## Docs

New endpoint 25 in `docs/api-reference.md` (overview table, response record, behavior list, known
limitations), a curl per metric in `curls.md`, one line in `README.md` if it lists endpoints.

## Known limitations (to document, not fix here)

- **Three streak sources now coexist.** `HabitResponse.currentStreak` ignores skips; `stats` reads the
  Kafka projection; this endpoint and `streaks-at-risk` read the row and honor skips.
- **`longestStreak` here is the row column**, while `GET /{id}/stats` reports `MAX(projection
  currentStreak)`. They can differ while the projection lags.
- **Current schedule, not historical**, as in `streak-history`, `calendar` and `streaks-at-risk`.
- **Point-in-time.** A completion a second later changes the answer.

## Implementation verification (2026-11-24)

- Decisions 2, 3, 4 and 6 were confirmed before implementation. Implemented `Habit.liveCurrentStreak`,
  `LeaderboardMetric`, `LeaderboardRanking`, `LeaderboardEntryResponse`,
  `HabitQueryService.getLeaderboard` and literal endpoint 25.
- Independent `./mvnw -q clean verify` reproduced the reported total: **439 Surefire + 37 Failsafe =
  476 tests**, zero failures, errors or skips (counted from the fresh XML reports).
- Mutations were applied one at a time to a separate copy, with a no-change control that stayed green.
  All 19 listed below were detected: raw stored current streak, `effectiveCurrentStreak`, skips ignored,
  ascending sort, dropped id tiebreak, dense rank, limit before sort, limit ignored, zero values
  included, archived included, exclusive upper skip bound, lower bound `max` instead of `min`,
  UTC day instead of the business day, default limit 20, limit bound 51 and 0, `trim()` on `metric`,
  swapped `longestStreak` and `completionCount`, skips read for every metric.
- The first UTC-day mutation did not compile (a quoting error in the harness), so its "killed" result was
  discarded and the mutation was rerun with a compiling replacement; it was then killed by the
  business-midnight service test.
