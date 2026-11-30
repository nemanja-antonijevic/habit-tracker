package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.dto.LeaderboardEntryResponse;
import com.nantonijevic.habits.dto.StreakAtRiskResponse;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import com.nantonijevic.habits.service.HabitQueryService;
import com.nantonijevic.habits.service.LeaderboardMetric;
import com.nantonijevic.habits.support.HabitTestFixtureRepository;
import com.nantonijevic.habits.support.InternalApiClientFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@Testcontainers
@TestPropertySource(properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.cache.type=none"
})
@Import(InternalApiClientFixture.class)
@Transactional
class BetweenBoundsMySqlIT extends AbstractIntegrationTest {

    private static final LocalDate D =
        LocalDate.of(2026, 10, 24);

    private static final Instant CREATED_AT =
        Instant.parse("2026-10-19T00:00:00Z");

    @Container
    static final MySQLContainer<?> MYSQL =
        new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("habits")
            .withUsername("habits")
            .withPassword("habits");

    @DynamicPropertySource
    static void configureMySql(
        DynamicPropertyRegistry registry
    ) {
        registry.add(
            "spring.datasource.url",
            MYSQL::getJdbcUrl
        );
        registry.add(
            "spring.datasource.username",
            MYSQL::getUsername
        );
        registry.add(
            "spring.datasource.password",
            MYSQL::getPassword
        );
        registry.add(
            "spring.datasource.driver-class-name",
            MYSQL::getDriverClassName
        );
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InternalApiClientFixture apiClientFixture;

    @Autowired
    private HabitTestFixtureRepository habitFixtureRepository;

    @Autowired
    private HabitSkipRepository skipRepository;

    @Autowired
    private HabitCompletionRepository completionRepository;

    @Autowired
    private HabitMapper riskHabitMapper;

    private Long habitA;
    private Long habitB;
    private Long excludedHabit;

    @BeforeEach
    void verifyBackendAndCreateHabits() {
        assertThat(mysqlVersion())
            .as("every boundary case must execute on MySQL 8.0.36")
            .startsWith("8.0.36");

        Long ownerId = apiClientFixture
            .provisionInternalClientWithIdentity()
            .clientId();
        habitA = saveHabit(ownerId, "A: requested habit");
        habitB = saveHabit(ownerId, "B: second batch habit");
        excludedHabit = saveHabit(ownerId, "C: excluded habit");
    }

    @Test
    void runsOnMySql8036WithMonthlySkipUniqueConstraint() {
        String version = mysqlVersion();
        assertThat(version).startsWith("8.0.36");
        assertThat(jdbcTemplate.queryForObject(
            """
            SELECT COUNT(*)
            FROM information_schema.TABLE_CONSTRAINTS
            WHERE CONSTRAINT_SCHEMA = DATABASE()
              AND TABLE_NAME = 'habit_skips'
              AND CONSTRAINT_NAME = 'uq_habit_skips_habit_month'
              AND CONSTRAINT_TYPE = 'UNIQUE'
            """,
            Integer.class
        )).isEqualTo(1);
    }

    // Each invocation rolls back: one skip per habit/month,
    // including both selected habits and a same-date excluded control.
    @ParameterizedTest(name = "equal bounds D..D, skip offset {0}")
    @ValueSource(ints = {-1, 0, 1})
    void skipEqualBoundsIncludeOnlyD(int offset) {
        LocalDate date = seedSkips(offset);

        List<HabitSkip> single = skipRepository
            .findByHabitIdAndSkippedOnBetween(habitA, D, D);
        List<HabitSkip> batch = skipRepository
            .findByHabitIdInAndSkippedOnBetween(
                List.of(habitA, habitB), D, D
            );

        if (offset == 0) {
            assertThat(single)
                .as("single habit includes the named A0 row")
                .extracting(HabitSkip::habitId, HabitSkip::skippedOn)
                .containsExactly(tuple(habitA, date));
            assertThat(batch)
                .as("batch includes A0/B0 and excludes C0")
                .extracting(HabitSkip::habitId, HabitSkip::skippedOn)
                .containsExactlyInAnyOrder(
                    tuple(habitA, date), tuple(habitB, date)
                );
        } else {
            assertThat(single).as("single excludes D%+d", offset)
                .isEmpty();
            assertThat(batch).as("batch excludes D%+d", offset)
                .isEmpty();
        }
    }

    @ParameterizedTest(name = "inclusive D-1..D+1, skip offset {0}")
    @ValueSource(ints = {-1, 0, 1})
    void skipWideBoundsIncludeBothEndpoints(int offset) {
        LocalDate date = seedSkips(offset);

        assertThat(skipRepository
            .findByHabitIdAndSkippedOnBetween(
                habitA, D.minusDays(1), D.plusDays(1)
            ))
            .as("single includes named A row at offset %d", offset)
            .extracting(HabitSkip::habitId, HabitSkip::skippedOn)
            .containsExactly(tuple(habitA, date));

        assertThat(skipRepository
            .findByHabitIdInAndSkippedOnBetween(
                List.of(habitA, habitB),
                D.minusDays(1), D.plusDays(1)
            ))
            .as("batch includes A/B at offset %d and excludes C", offset)
            .extracting(HabitSkip::habitId, HabitSkip::skippedOn)
            .containsExactlyInAnyOrder(
                tuple(habitA, date), tuple(habitB, date)
            );
    }

    @ParameterizedTest(name = "reversed D+1..D-1, skip offset {0}")
    @ValueSource(ints = {-1, 0, 1})
    void skipReversedBoundsReturnEmptyWithoutException(int offset) {
        seedSkips(offset);

        assertThat(skipRepository
            .findByHabitIdAndSkippedOnBetween(
                habitA, D.plusDays(1), D.minusDays(1)
            )).isEmpty();
        assertThat(skipRepository
            .findByHabitIdInAndSkippedOnBetween(
                List.of(habitA, habitB),
                D.plusDays(1), D.minusDays(1)
            )).isEmpty();
    }

    @Test
    void completionEqualBoundsIncludeOnlyNamedA0Row() {
        seedCompletions();

        assertThat(completionRepository
            .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                habitA, D, D
            ))
            .extracting(
                HabitCompletion::getHabitId,
                HabitCompletion::getCompletedOn
            )
            .containsExactly(tuple(habitA, D));
    }

    @Test
    void completionWideBoundsIncludeBothEndpoints() {
        seedCompletions();

        assertThat(completionRepository
            .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                habitA, D.minusDays(1), D.plusDays(1)
            ))
            .as("A- and A+ must survive; same-date B/C rows must not")
            .extracting(
                HabitCompletion::getHabitId,
                HabitCompletion::getCompletedOn
            )
            .containsExactlyInAnyOrder(
                tuple(habitA, D.minusDays(1)),
                tuple(habitA, D),
                tuple(habitA, D.plusDays(1))
            );
    }

    @Test
    void completionReversedBoundsReturnEmptyWithoutException() {
        seedCompletions();

        assertThat(completionRepository
            .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                habitA, D.plusDays(1), D.minusDays(1)
            )).isEmpty();
    }

    // OrderByCompletedOnAsc supplies the query's ordering guarantee.
    // This test records observed date order; the (habit_id, completed_on)
    // index can yield it even without ORDER BY.
    @Test
    void completionRowsComeBackInDateOrder() {
        seedCompletions();

        assertThat(completionRepository
            .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
                habitA, D.minusDays(1), D.plusDays(1)
            ))
            .extracting(HabitCompletion::getCompletedOn)
            .containsExactly(D.minusDays(1), D, D.plusDays(1));
    }

    @Test
    void calendarCompletionMonthIncludesFirstAndLastDaysOnly() {
        LocalDate first = LocalDate.of(2026, 10, 1);
        LocalDate last = LocalDate.of(2026, 10, 31);
        completionRepository.saveAllAndFlush(List.of(
            new HabitCompletion(habitA, first.minusDays(1)),
            new HabitCompletion(habitA, first),
            new HabitCompletion(habitA, last),
            new HabitCompletion(habitA, last.plusDays(1)),
            new HabitCompletion(excludedHabit, first)
        ));

        assertThat(completionRepository
            .findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(habitA, first, last))
            .extracting(HabitCompletion::getCompletedOn)
            .containsExactly(first, last);
    }

    // Separate invocations respect the one-skip-per-habit/month constraint.
    @ParameterizedTest
    @ValueSource(ints = {0, 30})
    void calendarSkipMonthIncludesFirstAndLastDays(int offset) {
        LocalDate date = LocalDate.of(2026, 10, 1).plusDays(offset);

        assertThat(calendarSkipsAround(date)).extracting(HabitSkip::skippedOn).containsExactly(date);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 31})
    void calendarSkipMonthExcludesNeighbouringDays(int offset) {
        LocalDate date = LocalDate.of(2026, 10, 1).plusDays(offset);

        assertThat(calendarSkipsAround(date)).isEmpty();
    }

    private List<HabitSkip> calendarSkipsAround(LocalDate date) {
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(habitA, date),
            new HabitSkip(excludedHabit, date)
        ));

        return skipRepository.findByHabitIdAndSkippedOnBetween(
            habitA, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)
        );
    }

    @Test
    void streakRiskBatchSkipReadIncludesBothBoundsAndExcludesOtherHabits() {
        LocalDate first = LocalDate.of(2026, 10, 31);
        LocalDate last = LocalDate.of(2026, 11, 1);
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(habitA, first),
            new HabitSkip(habitA, last),
            new HabitSkip(habitB, first.minusDays(1)),
            new HabitSkip(habitB, last.plusDays(1)),
            new HabitSkip(excludedHabit, first)
        ));
        assertThat(skipRepository.findByHabitIdInAndSkippedOnBetween(List.of(habitA, habitB), first, last))
            .extracting(HabitSkip::habitId, HabitSkip::skippedOn)
            .containsExactlyInAnyOrder(tuple(habitA, first), tuple(habitA, last));
    }

    @Test
    void streakRiskServiceUsesYesterdaySkipBridgeAndExcludesSkippedTodayOnMySql() {
        ZoneId businessZone = ZoneId.of("Europe/Belgrade");
        Clock businessClock = Clock.fixed(Instant.parse("2026-11-01T12:00:00Z"), businessZone);
        LocalDate businessToday = LocalDate.of(2026, 11, 1);
        LocalDate lastCompletedDate = businessToday.minusDays(2);
        for (Long habitId : List.of(habitA, habitB, excludedHabit)) {
            // Persist a synchronous two-completion streak on the requested ownerId.
            jdbcTemplate.update(
                "UPDATE habits SET current_streak = 2, last_completed_at = ? WHERE id = ?",
                Timestamp.from(lastCompletedDate.atStartOfDay(businessZone).toInstant()), habitId
            );
        }
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(habitA, businessToday.minusDays(1)),
            new HabitSkip(habitA, businessToday),
            new HabitSkip(habitB, businessToday.minusDays(1))
        ));
        var habitQueryService = new HabitQueryService(
            null, riskHabitMapper, completionRepository, null, businessClock, skipRepository
        );
        Long ownerId = jdbcTemplate.queryForObject("SELECT owner_id FROM habits WHERE id = ?", Long.class, habitA);
        assertThat(habitQueryService.getStreaksAtRisk(ownerId)).extracting(StreakAtRiskResponse::id).containsExactly(habitB);
    }

    @Test
    void leaderboardBatchSkipsSpanEarliestCompletionAndKeepTheRecentStreakAlive() {
        ZoneId businessZone = ZoneId.of("Europe/Belgrade");
        LocalDate businessToday = LocalDate.of(2026, 11, 1);
        Clock businessClock = Clock.fixed(Instant.parse("2026-11-01T12:00:00Z"), businessZone);
        Long ownerId = jdbcTemplate.queryForObject("SELECT owner_id FROM habits WHERE id = ?", Long.class, habitA);
        Habit oldStreakHabit = new Habit(ownerId, "Old streak", Instant.parse("2026-01-01T00:00:00Z"));
        LocalDate oldLastCompletion = LocalDate.of(2026, 9, 29);
        for (int daysBeforeLastCompletion = 29; daysBeforeLastCompletion >= 0; daysBeforeLastCompletion--) {
            oldStreakHabit.complete(oldLastCompletion.minusDays(daysBeforeLastCompletion), businessZone);
        }
        habitFixtureRepository.save(oldStreakHabit);
        Habit recentStreakHabit = new Habit(ownerId, "Recent streak", Instant.parse("2026-01-01T00:00:00Z"));
        recentStreakHabit.complete(businessToday.minusDays(3), businessZone);
        recentStreakHabit.complete(businessToday.minusDays(2), businessZone);
        habitFixtureRepository.save(recentStreakHabit);
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(oldStreakHabit.getId(), oldLastCompletion.plusDays(1)),
            new HabitSkip(oldStreakHabit.getId(), businessToday.minusDays(1)),
            new HabitSkip(recentStreakHabit.getId(), businessToday.minusDays(1))
        ));
        var habitQueryService = new HabitQueryService(
            null, riskHabitMapper, completionRepository, null, businessClock, skipRepository
        );

        assertThat(habitQueryService.getLeaderboard(ownerId, LeaderboardMetric.CURRENT_STREAK, 10))
            .containsExactly(new LeaderboardEntryResponse(1, recentStreakHabit.getId(), "Recent streak", 2));
    }

    @Test
    void weekOverviewBatchCompletionsIncludeMondayAndSundayAndExcludeNeighbouringDaysAndOtherHabits() {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        LocalDate sunday = monday.plusDays(6);
        completionRepository.saveAllAndFlush(List.of(
            new HabitCompletion(habitA, monday.minusDays(1)),
            new HabitCompletion(habitA, monday),
            new HabitCompletion(habitA, sunday),
            new HabitCompletion(habitA, sunday.plusDays(1)),
            new HabitCompletion(habitB, monday),
            new HabitCompletion(excludedHabit, sunday)
        ));

        assertThat(completionRepository.findByHabitIdInAndCompletedOnBetween(List.of(habitA, habitB), monday, sunday))
            .extracting(HabitCompletion::getHabitId, HabitCompletion::getCompletedOn)
            .containsExactlyInAnyOrder(tuple(habitA, monday), tuple(habitA, sunday), tuple(habitB, monday));
    }

    @Test
    void weekOverviewBatchRepositoryHandlesAnEmptyIdList() {
        completionRepository.saveAndFlush(new HabitCompletion(habitA, D));
        assertThat(completionRepository.findByHabitIdInAndCompletedOnBetween(List.of(), D, D)).isEmpty();
    }

    @Test
    void csvExportCompletionWindowIncludesBothBoundsAcrossSeveralMonths() {
        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 3, 31);
        completionRepository.saveAllAndFlush(List.of(
            new HabitCompletion(habitA, from.minusDays(1)),
            new HabitCompletion(habitA, from),
            new HabitCompletion(habitA, to),
            new HabitCompletion(habitA, to.plusDays(1)),
            new HabitCompletion(habitB, from.plusDays(30)),
            new HabitCompletion(excludedHabit, to)
        ));
        assertThat(completionRepository.findByHabitIdInAndCompletedOnBetween(List.of(habitA, habitB), from, to))
            .extracting(HabitCompletion::getHabitId, HabitCompletion::getCompletedOn)
            .containsExactlyInAnyOrder(tuple(habitA, from), tuple(habitA, to), tuple(habitB, from.plusDays(30)));
    }

    private String mysqlVersion() {
        return jdbcTemplate.queryForObject("SELECT VERSION()", String.class);
    }

    private Long saveHabit(Long ownerId, String name) {
        return habitFixtureRepository
            .save(new Habit(ownerId, name, CREATED_AT))
            .getId();
    }

    private LocalDate seedSkips(int offset) {
        LocalDate date = D.plusDays(offset);
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(excludedHabit, date),
            new HabitSkip(habitB, date),
            new HabitSkip(habitA, date)
        ));
        return date;
    }

    private void seedCompletions() {
        for (Long habitId : List.of(excludedHabit, habitB, habitA)) {
            completionRepository.saveAllAndFlush(List.of(
                new HabitCompletion(habitId, D.plusDays(1)),
                new HabitCompletion(habitId, D.minusDays(1)),
                new HabitCompletion(habitId, D)
            ));
        }
    }
}
