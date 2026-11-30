package com.nantonijevic.habits.service;

import com.nantonijevic.habits.config.RedisCacheConfig;
import com.nantonijevic.habits.domain.CompletionExportWindow;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCalendarClassifier;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.domain.HabitCompletionStat;
import com.nantonijevic.habits.domain.HabitNotFoundException;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.domain.IsoWeek;
import com.nantonijevic.habits.dto.CalendarDayResponse;
import com.nantonijevic.habits.dto.HabitCompletionRateResponse;
import com.nantonijevic.habits.dto.HabitDashboardResponse;
import com.nantonijevic.habits.dto.HabitStatsView;
import com.nantonijevic.habits.dto.LeaderboardEntryResponse;
import com.nantonijevic.habits.dto.MonthlyBreakdownResponse;
import com.nantonijevic.habits.dto.StreakAtRiskResponse;
import com.nantonijevic.habits.dto.StreakSeriesResponse;
import com.nantonijevic.habits.dto.WeekOverviewResponse;
import com.nantonijevic.habits.dto.WeekdayBreakdownResponse;
import com.nantonijevic.habits.exception.InvalidDateRangeException;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitCompletionStatRepository;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.repository.HabitSearchRepository;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import com.nantonijevic.habits.service.CompletionCsvWriter.CompletionRow;
import com.nantonijevic.habits.service.LeaderboardRanking.HabitValue;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class HabitQueryService {

    private final HabitSearchRepository habitSearchRepository;
    private final HabitMapper habitMapper;
    private final HabitCompletionRepository completionRepository;
    private final HabitCompletionStatRepository completionStatRepository;
    private final Clock clock;
    private final HabitSkipRepository skipRepository;

    public HabitQueryService(
        HabitSearchRepository habitSearchRepository,
        HabitMapper habitMapper,
        HabitCompletionRepository completionRepository,
        HabitCompletionStatRepository completionStatRepository,
        Clock clock,
        HabitSkipRepository skipRepository
    ) {
        this.habitSearchRepository = habitSearchRepository;
        this.habitMapper = habitMapper;
        this.completionRepository = completionRepository;
        this.completionStatRepository = completionStatRepository;
        this.clock = clock;
        this.skipRepository = skipRepository;
    }

    public Habit getById(Long ownerId, Long habitId) {
        return Optional.ofNullable(
            habitMapper.findById(ownerId, habitId)
        ).orElseThrow(
            () -> new HabitNotFoundException(habitId)
        );
    }

    @Transactional(readOnly = true)
    public Page<Habit> list(
        Long ownerId,
        boolean includeArchived,
        String name,
        Pageable pageable
    ) {
        Pageable effectivePageable =
            pageable.getSort().isUnsorted()
                ? PageRequest.of(
                pageable.getPageNumber(),
                pageable.getPageSize(),
                Sort.by(
                    Sort.Order.desc("createdAt"),
                    Sort.Order.desc("id")
                )
            )
                : pageable;

        String normalizedName =
            name == null || name.isBlank()
                ? null
                : name.trim();

        return habitSearchRepository.search(
            ownerId,
            normalizedName,
            includeArchived,
            effectivePageable
        );
    }

    @Transactional(readOnly = true)
    public Page<HabitCompletion> getHistory(
        Long ownerId,
        Long habitId,
        LocalDate from,
        LocalDate to,
        Pageable pageable
    ) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidDateRangeException();
        }

        if (!habitMapper.existsById(ownerId, habitId)) {
            throw new HabitNotFoundException(habitId);
        }

        return completionRepository
            .findByHabitIdAndCompletedOnBetweenOptional(
                habitId,
                from,
                to,
                pageable
            );
    }

    @Transactional(readOnly = true)
    public Page<Habit> dueToday(
        Long ownerId,
        LocalDate today,
        Pageable pageable
    ) {
        List<Habit> activeHabits =
            habitMapper.findActive(ownerId);

        Set<Long> skippedHabitIds =
            skippedHabitIds(
                activeHabits,
                today
            );

        List<Habit> filtered =
            activeHabits.stream()
                .filter(
                    habit ->
                        isDueToday(habit, today)
                            && !skippedHabitIds.contains(
                            habit.getId()
                        )
                )
                .toList();

        int start = (int) pageable.getOffset();
        int end = Math.min(
            start + pageable.getPageSize(),
            filtered.size()
        );

        List<Habit> pageContent =
            start >= filtered.size()
                ? List.of()
                : filtered.subList(start, end);

        return new PageImpl<>(
            pageContent,
            pageable,
            filtered.size()
        );
    }

    @Transactional(readOnly = true)
    public List<LeaderboardEntryResponse> getLeaderboard(
        Long ownerId,
        LeaderboardMetric metric,
        int limit
    ) {
        List<Habit> activeHabits = habitMapper.findActive(ownerId);
        LocalDate today = LocalDate.now(clock);
        Map<Long, Set<LocalDate>> skippedDatesByHabit = metric == LeaderboardMetric.CURRENT_STREAK
            ? leaderboardSkips(activeHabits, today)
            : Map.of();
        List<HabitValue> habitValues = activeHabits.stream()
            .map(habit -> {
                int value = switch (metric) {
                    case CURRENT_STREAK -> habit.liveCurrentStreak(
                        today, clock.getZone(), skippedDatesByHabit.getOrDefault(habit.getId(), Set.of())
                    );
                    case LONGEST_STREAK -> habit.getLongestStreak();
                    case COMPLETION_COUNT -> habit.getCompletionCount();
                };
                return new HabitValue(habit.getId(), habit.getName(), value);
            })
            .toList();

        return LeaderboardRanking.rank(habitValues, limit);
    }

    private Map<Long, Set<LocalDate>> leaderboardSkips(List<Habit> activeHabits, LocalDate today) {
        List<Habit> completedHabits = activeHabits.stream()
            .filter(habit -> habit.getLastCompletedAt() != null)
            .toList();
        if (completedHabits.isEmpty()) {
            return Map.of();
        }

        LocalDate earliestLastCompletedDate = completedHabits.stream()
            .map(habit -> LocalDate.ofInstant(habit.getLastCompletedAt(), clock.getZone()))
            .min(LocalDate::compareTo)
            .orElseThrow();
        List<Long> habitIds = completedHabits.stream().map(Habit::getId).toList();
        return skipRepository
            .findByHabitIdInAndSkippedOnBetween(habitIds, earliestLastCompletedDate, today)
            .stream()
            .collect(Collectors.groupingBy(
                HabitSkip::habitId,
                Collectors.mapping(HabitSkip::skippedOn, Collectors.toUnmodifiableSet())
            ));
    }

    @Transactional(readOnly = true)
    public List<StreakAtRiskResponse> getStreaksAtRisk(Long ownerId) {
        LocalDate today = LocalDate.now(clock);
        // Prefilter only to reduce the batch skip query. Habit.isStreakAtRisk
        // remains the final authority and rechecks every eligibility condition.
        List<Habit> candidates = habitMapper.findActive(ownerId)
            .stream()
            .filter(habit -> isDueToday(habit, today))
            .filter(habit -> habit.getLastCompletedAt() != null)
            .toList();

        if (candidates.isEmpty()) {
            return List.of();
        }

        LocalDate earliestCompletion = candidates.stream()
            .map(habit -> LocalDate.ofInstant(habit.getLastCompletedAt(), clock.getZone()))
            .min(LocalDate::compareTo)
            .orElseThrow();
        List<Long> habitIds = candidates.stream().map(Habit::getId).toList();
        Map<Long, Set<LocalDate>> skipsByHabit = skipRepository
            .findByHabitIdInAndSkippedOnBetween(habitIds, earliestCompletion, today)
            .stream()
            .collect(Collectors.groupingBy(
                HabitSkip::habitId,
                Collectors.mapping(HabitSkip::skippedOn, Collectors.toUnmodifiableSet())
            ));

        return candidates.stream()
            .filter(habit -> habit.isStreakAtRisk(
                today, clock.getZone(), skipsByHabit.getOrDefault(habit.getId(), Set.of())
            ))
            .map(habit -> new StreakAtRiskResponse(
                habit.getId(), habit.getName(), habit.getCurrentStreak()
            ))
            .sorted(Comparator.comparingInt(StreakAtRiskResponse::currentStreak).reversed()
                .thenComparing(StreakAtRiskResponse::name)
                .thenComparing(StreakAtRiskResponse::id))
            .toList();
    }

    @Transactional(readOnly = true)
    public long countDueToday(
        Long ownerId,
        LocalDate today
    ) {
        List<Habit> activeHabits =
            habitMapper.findActive(ownerId);

        Set<Long> skippedHabitIds =
            skippedHabitIds(
                activeHabits,
                today
            );

        return activeHabits.stream()
            .filter(
                habit ->
                    isDueToday(habit, today)
                        && !skippedHabitIds.contains(
                        habit.getId()
                    )
            )
            .count();
    }

    @Transactional(readOnly = true)
    public Map<DayOfWeek, WeekdayBreakdownResponse>
    getWeekdayBreakdown(
        Long ownerId,
        Long habitId,
        LocalDate from,
        LocalDate to
    ) {
        return completionWindowBreakdown(
            ownerId,
            habitId,
            from,
            to
        );
    }

    @Transactional(readOnly = true)
    public Map<YearMonth, MonthlyBreakdownResponse>
    getMonthlyBreakdown(
        Long ownerId,
        Long habitId
    ) {
        Habit habit =
            findOwnedHabit(
                ownerId,
                habitId
            );

        LocalDate createdDate =
            habitCreationDate(habit);
        LocalDate today =
            LocalDate.now(clock);

        if (createdDate.isAfter(today)) {
            return Map.of();
        }

        Map<YearMonth, MonthlyBreakdownResponse>
            breakdown =
            new LinkedHashMap<>();

        YearMonth firstMonth =
            YearMonth.from(createdDate);
        YearMonth currentMonth =
            YearMonth.from(today);
        YearMonth month = firstMonth;

        while (!month.isAfter(currentMonth)) {
            breakdown.put(
                month,
                new MonthlyBreakdownResponse(0)
            );

            month = month.plusMonths(1);
        }

        List<LocalDate> completedDates =
            completionStatRepository
                .findCompletedDatesInPeriod(
                    habitId,
                    createdDate,
                    today
                );

        for (LocalDate completedDate
            : completedDates) {

            YearMonth completedMonth =
                YearMonth.from(completedDate);

            MonthlyBreakdownResponse monthBreakdown =
                breakdown.get(completedMonth);

            breakdown.put(
                completedMonth,
                new MonthlyBreakdownResponse(
                    monthBreakdown.completed() + 1
                )
            );
        }

        return Collections.unmodifiableMap(
            breakdown
        );
    }

    @Transactional(readOnly = true)
    public byte[] exportCompletions(Long ownerId, CompletionExportWindow window) {
        List<Habit> activeHabits = habitMapper.findActive(ownerId);
        if (activeHabits.isEmpty()) {
            return CompletionCsvWriter.write(List.of());
        }

        Map<Long, String> namesByHabitId = activeHabits.stream()
            .collect(Collectors.toMap(Habit::getId, Habit::getName));
        List<Long> habitIds = activeHabits.stream().map(Habit::getId).toList();
        List<CompletionRow> rows = completionRepository
            .findByHabitIdInAndCompletedOnBetween(habitIds, window.from(), window.to())
            .stream()
            .sorted(Comparator.comparing(HabitCompletion::getCompletedOn)
                .thenComparing(HabitCompletion::getHabitId))
            .map(completion -> new CompletionRow(
                completion.getHabitId(), namesByHabitId.get(completion.getHabitId()), completion.getCompletedOn()
            ))
            .toList();
        return CompletionCsvWriter.write(rows);
    }

    @Transactional(readOnly = true)
    public List<WeekOverviewResponse> getWeekOverview(Long ownerId, IsoWeek week) {
        LocalDate today = LocalDate.now(clock);
        IsoWeek requestedWeek = week == null ? IsoWeek.containing(today) : week;
        LocalDate monday = requestedWeek.monday();
        LocalDate sunday = requestedWeek.sunday();
        List<Habit> listedHabits = habitMapper.findActive(ownerId).stream()
            .filter(habit -> !habitCreationDate(habit).isAfter(sunday))
            .sorted(Comparator.comparing(Habit::getName).thenComparing(Habit::getId))
            .toList();
        if (listedHabits.isEmpty()) {
            return List.of();
        }

        List<Long> habitIds = listedHabits.stream().map(Habit::getId).toList();
        boolean readHistory = !monday.isAfter(today);
        Map<Long, Set<LocalDate>> completedDatesByHabit = readHistory
            ? completionRepository
                .findByHabitIdInAndCompletedOnBetween(habitIds, monday, sunday)
                .stream()
                .collect(Collectors.groupingBy(
                    HabitCompletion::getHabitId,
                    Collectors.mapping(HabitCompletion::getCompletedOn, Collectors.toUnmodifiableSet())
                ))
            : Map.of();
        Map<Long, Set<LocalDate>> skippedDatesByHabit = readHistory
            ? skipRepository
                .findByHabitIdInAndSkippedOnBetween(habitIds, monday, sunday)
                .stream()
                .collect(Collectors.groupingBy(
                    HabitSkip::habitId,
                    Collectors.mapping(HabitSkip::skippedOn, Collectors.toUnmodifiableSet())
                ))
            : Map.of();

        return listedHabits.stream()
            .map(habit -> weekOverviewForHabit(
                habit, requestedWeek, today,
                completedDatesByHabit.getOrDefault(habit.getId(), Set.of()),
                skippedDatesByHabit.getOrDefault(habit.getId(), Set.of())
            ))
            .toList();
    }

    private WeekOverviewResponse weekOverviewForHabit(
        Habit habit,
        IsoWeek week,
        LocalDate today,
        Set<LocalDate> completedDates,
        Set<LocalDate> skippedDates
    ) {
        LocalDate createdDate = habitCreationDate(habit);
        Set<DayOfWeek> scheduledDays = habit.getScheduledDays();
        Map<LocalDate, CalendarDayResponse> days = new LinkedHashMap<>();
        for (int dayOffset = 0; dayOffset < 7; dayOffset++) {
            LocalDate date = week.monday().plusDays(dayOffset);
            days.put(date, new CalendarDayResponse(HabitCalendarClassifier.classify(
                date, createdDate, today, scheduledDays, completedDates, skippedDates
            )));
        }
        return new WeekOverviewResponse(habit.getId(), habit.getName(), Collections.unmodifiableMap(days));
    }

    @Transactional(readOnly = true)
    public Map<LocalDate, CalendarDayResponse> getCalendar(
        Long ownerId,
        Long habitId,
        YearMonth month
    ) {
        Habit habit = findOwnedHabit(ownerId, habitId);
        LocalDate createdDate = habitCreationDate(habit);
        LocalDate today = LocalDate.now(clock);
        LocalDate firstDay = month.atDay(1);
        LocalDate lastDay = month.atEndOfMonth();

        // Entire months outside the habit's lifetime contain no recorded events.
        boolean readHistory = !lastDay.isBefore(createdDate)
            && !firstDay.isAfter(today);

        Set<LocalDate> completedDates = readHistory
            ? completionRepository
                .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                    habitId, firstDay, lastDay
                )
                .stream()
                .map(HabitCompletion::getCompletedOn)
                .collect(Collectors.toUnmodifiableSet())
            : Set.of();

        Set<LocalDate> skippedDates = readHistory
            ? skipRepository
                .findByHabitIdAndSkippedOnBetween(
                    habitId, firstDay, lastDay
                )
                .stream()
                .map(HabitSkip::skippedOn)
                .collect(Collectors.toUnmodifiableSet())
            : Set.of();

        Set<DayOfWeek> scheduledDays = habit.getScheduledDays();
        Map<LocalDate, CalendarDayResponse> calendar = new LinkedHashMap<>();

        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            LocalDate date = month.atDay(day);
            calendar.put(date, new CalendarDayResponse(
                HabitCalendarClassifier.classify(
                    date, createdDate, today, scheduledDays,
                    completedDates, skippedDates
                )
            ));
        }

        return Collections.unmodifiableMap(calendar);
    }

    @Transactional(readOnly = true)
    public List<StreakSeriesResponse> getStreakHistory(
        Long ownerId,
        Long habitId,
        LocalDate from,
        LocalDate to
    ) {
        if (from.isAfter(to)) {
            throw new InvalidDateRangeException();
        }

        Habit habit =
            findOwnedHabit(
                ownerId,
                habitId
            );

        LocalDate createdDate =
            habitCreationDate(habit);
        LocalDate today =
            LocalDate.now(clock);

        LocalDate effectiveFrom =
            from.isAfter(createdDate)
                ? from
                : createdDate;

        LocalDate effectiveTo =
            to.isBefore(today)
                ? to
                : today;

        if (effectiveFrom.isAfter(effectiveTo)) {
            return List.of();
        }

        List<LocalDate> completionDates =
            completionRepository
                .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                    habitId,
                    createdDate,
                    today
                )
                .stream()
                .map(HabitCompletion::getCompletedOn)
                .toList();

        if (completionDates.isEmpty()) {
            return List.of();
        }

        Set<LocalDate> skippedDates =
            skipRepository
                .findByHabitIdAndSkippedOnBetween(
                    habitId,
                    createdDate,
                    today
                )
                .stream()
                .map(HabitSkip::skippedOn)
                .collect(
                    Collectors.toUnmodifiableSet()
                );

        return habit
            .calculateStreakSeries(
                completionDates,
                today,
                skippedDates
            )
            .stream()
            .filter(
                series ->
                    !series.start()
                        .isAfter(effectiveTo)
                        && !series.end()
                        .isBefore(effectiveFrom)
            )
            .map(StreakSeriesResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public HabitStatsView getStatsProjection(
        Long ownerId,
        Long habitId,
        LocalDate today
    ) {
        Habit habit = Optional.ofNullable(
            habitMapper.findById(ownerId, habitId)
        ).orElseThrow(
            () -> new HabitNotFoundException(habitId)
        );

        HabitCompletionStat latestStat =
            completionStatRepository
                .findFirstByHabitIdOrderByCompletedOnDesc(
                    habitId
                )
                .orElse(null);

        Set<LocalDate> skippedDates =
            latestStat == null
                ? Set.of()
                : skipRepository
                .findByHabitIdAndSkippedOnBetween(
                    habitId,
                    latestStat.getCompletedOn(),
                    today
                )
                .stream()
                .map(HabitSkip::skippedOn)
                .collect(
                    Collectors.toUnmodifiableSet()
                );

        int currentStreak = currentStreak(
            habit,
            latestStat,
            today,
            skippedDates
        );

        HabitStatsView aggregate =
            completionStatRepository.findStatsByHabitId(
                habitId
            );

        return new HabitStatsView(
            aggregate.completionCount(),
            aggregate.longestStreak(),
            aggregate.lastCompletedOn(),
            currentStreak
        );
    }

    @Transactional(readOnly = true)
    public HabitCompletionRateResponse getCompletionRate(
        Long ownerId,
        Long habitId,
        LocalDate from,
        LocalDate to
    ) {
        Map<DayOfWeek, WeekdayBreakdownResponse>
            breakdown =
            completionWindowBreakdown(
                ownerId,
                habitId,
                from,
                to
            );

        long scheduled =
            breakdown.values()
                .stream()
                .mapToLong(
                    WeekdayBreakdownResponse::scheduled
                )
                .sum();

        long completed =
            breakdown.values()
                .stream()
                .mapToLong(
                    WeekdayBreakdownResponse::completed
                )
                .sum();

        BigDecimal rate =
            scheduled == 0
                ? null
                : BigDecimal.valueOf(completed)
                .divide(
                    BigDecimal.valueOf(scheduled),
                    4,
                    RoundingMode.HALF_UP
                );

        return new HabitCompletionRateResponse(
            scheduled,
            completed,
            rate
        );
    }

    @Transactional(readOnly = true)
    @Cacheable(
        cacheNames =
            RedisCacheConfig.DASHBOARD_STATS_CACHE,
        keyGenerator =
            "dashboardCacheKeyGenerator",
        condition =
            "@environment.getProperty("
                + "'spring.cache.type', 'redis'"
                + ") == 'redis'"
    )
    public HabitDashboardResponse getDashboardStats(
        Long ownerId,
        LocalDate today
    ) {
        List<Habit> activeHabits =
            habitMapper.findActive(ownerId);

        List<Long> activeHabitIds =
            activeHabits.stream()
                .map(Habit::getId)
                .toList();

        Map<Long, HabitCompletionStat>
            latestStatsByHabitId =
            activeHabitIds.isEmpty()
                ? Map.of()
                : completionStatRepository
                .findLatestByHabitIds(
                    activeHabitIds
                )
                .stream()
                .collect(
                    Collectors.toMap(
                        HabitCompletionStat::getHabitId,
                        Function.identity()
                    )
                );

        LocalDate earliestRelevantDate =
            latestStatsByHabitId.values()
                .stream()
                .map(HabitCompletionStat::getCompletedOn)
                .min(LocalDate::compareTo)
                .orElse(today);

        Map<Long, Set<LocalDate>> skippedDatesByHabitId =
            activeHabitIds.isEmpty()
                ? Map.of()
                : skipRepository
                .findByHabitIdInAndSkippedOnBetween(
                    activeHabitIds,
                    earliestRelevantDate,
                    today
                )
                .stream()
                .collect(
                    Collectors.groupingBy(
                        HabitSkip::habitId,
                        Collectors.mapping(
                            HabitSkip::skippedOn,
                            Collectors.toUnmodifiableSet()
                        )
                    )
                );

        long dueToday = 0;
        long completedToday = 0;
        long activeStreaks = 0;
        int longestActiveStreak = 0;

        for (Habit habit : activeHabits) {
            Set<LocalDate> habitSkippedDates =
                skippedDatesByHabitId.getOrDefault(
                    habit.getId(),
                    Set.of()
                );

            boolean skippedToday =
                habitSkippedDates.contains(today);

            if (habit.isScheduledFor(today)
                && !skippedToday) {
                dueToday++;

                if (habit.wasCompletedOn(
                    today,
                    clock.getZone()
                )) {
                    completedToday++;
                }
            }

            int currentStreak = currentStreak(
                habit,
                latestStatsByHabitId.get(
                    habit.getId()
                ),
                today,
                habitSkippedDates
            );

            if (currentStreak > 0) {
                activeStreaks++;

                longestActiveStreak = Math.max(
                    longestActiveStreak,
                    currentStreak
                );
            }
        }

        return new HabitDashboardResponse(
            dueToday,
            completedToday,
            activeStreaks,
            longestActiveStreak,
            activeHabits.size()
        );
    }

    private Set<Long> skippedHabitIds(
        List<Habit> habits,
        LocalDate today
    ) {
        if (habits.isEmpty()) {
            return Set.of();
        }

        List<Long> habitIds =
            habits.stream()
                .map(Habit::getId)
                .toList();

        return skipRepository
            .findByHabitIdInAndSkippedOn(
                habitIds,
                today
            )
            .stream()
            .map(HabitSkip::habitId)
            .collect(
                Collectors.toUnmodifiableSet()
            );
    }

    private boolean isDueToday(
        Habit habit,
        LocalDate today
    ) {
        return habit.isScheduledFor(today)
            && !habit.wasCompletedOn(
            today,
            clock.getZone()
        );
    }

    private int currentStreak(
        Habit habit,
        HabitCompletionStat latestStat,
        LocalDate today,
        Set<LocalDate> skippedDates
    ) {
        if (latestStat == null) {
            return 0;
        }

        boolean streakIsAlive =
            habit.isStreakAliveGiven(
                latestStat.getCompletedOn(),
                today,
                skippedDates
            );

        return streakIsAlive
            ? latestStat.getCurrentStreak()
            : 0;
    }

    private Habit findOwnedHabit(
        Long ownerId,
        Long habitId
    ) {
        return Optional.ofNullable(
            habitMapper.findById(
                ownerId,
                habitId
            )
        ).orElseThrow(
            () ->
                new HabitNotFoundException(
                    habitId
                )
        );
    }

    private LocalDate habitCreationDate(
        Habit habit
    ) {
        return LocalDate.ofInstant(
            habit.getCreatedAt(),
            clock.getZone()
        );
    }

    private Map<DayOfWeek, WeekdayBreakdownResponse>
    completionWindowBreakdown(
        Long ownerId,
        Long habitId,
        LocalDate from,
        LocalDate to
    ) {
        if (from.isAfter(to)) {
            throw new InvalidDateRangeException();
        }

        Habit habit =
            findOwnedHabit(
                ownerId,
                habitId
            );

        LocalDate createdDate =
            habitCreationDate(habit);

        LocalDate effectiveFrom =
            from.isAfter(createdDate)
                ? from
                : createdDate;

        Map<DayOfWeek, WeekdayBreakdownResponse>
            breakdown =
            new EnumMap<>(
                DayOfWeek.class
            );

        for (DayOfWeek scheduledDay
            : habit.getScheduledDays()) {

            breakdown.put(
                scheduledDay,
                new WeekdayBreakdownResponse(
                    0,
                    0
                )
            );
        }

        if (effectiveFrom.isAfter(to)) {
            return Collections.unmodifiableMap(
                breakdown
            );
        }

        LocalDate date = effectiveFrom;

        while (!date.isAfter(to)) {
            DayOfWeek day =
                date.getDayOfWeek();

            WeekdayBreakdownResponse current =
                breakdown.get(day);

            if (current != null) {
                breakdown.put(
                    day,
                    new WeekdayBreakdownResponse(
                        current.scheduled() + 1,
                        current.completed()
                    )
                );
            }

            if (date.equals(to)) {
                break;
            }

            date = date.plusDays(1);
        }

        List<LocalDate> completedDates =
            completionStatRepository
                .findCompletedDatesInPeriod(
                    habitId,
                    effectiveFrom,
                    to
                );

        for (LocalDate completedDate
            : completedDates) {

            DayOfWeek day =
                completedDate.getDayOfWeek();

            WeekdayBreakdownResponse current =
                breakdown.get(day);

            if (current != null) {
                breakdown.put(
                    day,
                    new WeekdayBreakdownResponse(
                        current.scheduled(),
                        current.completed() + 1
                    )
                );
            }
        }

        return Collections.unmodifiableMap(
            breakdown
        );
    }
}
