package com.nantonijevic.habits.service;

import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.domain.IsoWeek;
import com.nantonijevic.habits.dto.WeekOverviewResponse;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitCompletionStatRepository;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.repository.HabitSearchRepository;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;

import static com.nantonijevic.habits.domain.HabitCalendarStatus.BEFORE_CREATION;
import static com.nantonijevic.habits.domain.HabitCalendarStatus.COMPLETED;
import static com.nantonijevic.habits.domain.HabitCalendarStatus.MISSED;
import static com.nantonijevic.habits.domain.HabitCalendarStatus.NOT_SCHEDULED;
import static com.nantonijevic.habits.domain.HabitCalendarStatus.PENDING;
import static com.nantonijevic.habits.domain.HabitCalendarStatus.SKIPPED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeekOverviewQueryServiceTest {
    private static final Long OWNER_ID = 101L;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 6);
    private static final Clock BUSINESS_CLOCK = Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), BUSINESS_ZONE);

    @Mock
    private HabitSearchRepository habitSearchRepository;

    @Mock
    private HabitMapper habitMapper;

    @Mock
    private HabitCompletionRepository completionRepository;

    @Mock
    private HabitCompletionStatRepository completionStatRepository;

    @Mock
    private HabitSkipRepository skipRepository;

    private HabitQueryService habitQueryService;

    @BeforeEach
    void setUp() {
        habitQueryService = new HabitQueryService(
            habitSearchRepository, habitMapper, completionRepository,
            completionStatRepository, BUSINESS_CLOCK, skipRepository
        );
    }

    private Habit createHabit(long habitId, String name, LocalDate createdDate) {
        Habit habit = spy(new Habit(OWNER_ID, name, createdDate.atStartOfDay(BUSINESS_ZONE).toInstant()));
        doReturn(habitId).when(habit).getId();
        return habit;
    }

    @Test
    void ordersRowsAndLoadsEachHistoryOnceForAllListedHabits() {
        Habit sameNameLaterId = createHabit(8L, "Same", MONDAY.minusMonths(1));
        Habit alphaHabit = createHabit(7L, "Alpha", MONDAY.minusMonths(1));
        Habit sameNameEarlierId = createHabit(2L, "Same", MONDAY.minusMonths(1));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(sameNameLaterId, alphaHabit, sameNameEarlierId));

        var response = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY));

        assertThat(response).extracting(WeekOverviewResponse::id).containsExactly(7L, 2L, 8L);
        response.forEach(habitResponse -> {
            assertThat(habitResponse.days()).hasSize(7);
            assertThat(habitResponse.days().keySet()).containsExactlyElementsOf(MONDAY.datesUntil(SUNDAY.plusDays(1)).toList());
        });
        verify(completionRepository).findByHabitIdInAndCompletedOnBetween(List.of(7L, 2L, 8L), MONDAY, SUNDAY);
        verify(skipRepository).findByHabitIdInAndSkippedOnBetween(List.of(7L, 2L, 8L), MONDAY, SUNDAY);
        verifyNoMoreInteractions(completionRepository, skipRepository);
        verify(habitMapper).findActive(OWNER_ID);
        verifyNoMoreInteractions(habitMapper);
        verifyNoInteractions(completionStatRepository, habitSearchRepository);
    }

    @Test
    void midweekCreationUsesBeforeCreationAndExcludesHabitCreatedAfterSunday() {
        Habit midweekHabit = createHabit(1L, "Midweek", MONDAY.plusDays(2));
        Habit tooLateHabit = new Habit(OWNER_ID, "Too late", SUNDAY.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant());
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(midweekHabit, tooLateHabit));

        var response = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY));

        assertThat(response).hasSize(1);
        assertThat(response.getFirst().days().get(MONDAY).status()).isEqualTo(BEFORE_CREATION);
        assertThat(response.getFirst().days().get(MONDAY.plusDays(1)).status()).isEqualTo(BEFORE_CREATION);
        assertThat(response.getFirst().days().get(MONDAY.plusDays(2)).status()).isEqualTo(PENDING);
        verify(completionRepository).findByHabitIdInAndCompletedOnBetween(List.of(1L), MONDAY, SUNDAY);
    }

    @Test
    void crossMonthWeekKeepsBothSkipsAndCompletionPrecedenceFromClassifier() {
        Habit habit = createHabit(1L, "Read", MONDAY.minusMonths(1));
        habit.setScheduledDays(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.SUNDAY));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));
        when(completionRepository.findByHabitIdInAndCompletedOnBetween(List.of(1L), MONDAY, SUNDAY))
            .thenReturn(List.of(new HabitCompletion(1L, MONDAY.plusDays(1))));
        when(skipRepository.findByHabitIdInAndSkippedOnBetween(List.of(1L), MONDAY, SUNDAY))
            .thenReturn(List.of(new HabitSkip(1L, MONDAY), new HabitSkip(1L, MONDAY.plusDays(2))));

        var response = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY));
        assertThat(response).hasSize(1);
        var days = response.getFirst().days();

        assertThat(days.get(MONDAY).status()).isEqualTo(SKIPPED);
        assertThat(days.get(MONDAY.plusDays(1)).status()).isEqualTo(COMPLETED);
        assertThat(days.get(MONDAY.plusDays(2)).status()).isEqualTo(SKIPPED);
        assertThat(days.get(MONDAY.plusDays(3)).status()).isEqualTo(NOT_SCHEDULED);
        assertThat(days.get(SUNDAY).status()).isEqualTo(PENDING);
    }

    @Test
    void emptyClientDoesNotReadEitherHistory() {
        assertThat(habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY))).isEmpty();
        verifyNoInteractions(completionRepository, skipRepository, completionStatRepository);
    }

    @Test
    void allHabitsCreatedAfterSundayDoNotReadHistory() {
        Habit habit = new Habit(OWNER_ID, "Future", SUNDAY.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant());
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));
        assertThat(habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY))).isEmpty();
        verifyNoInteractions(completionRepository, skipRepository);
    }

    @Test
    void futureWeekDoesNotReadHistory() {
        Habit habit = createHabit(1L, "Future week", MONDAY.minusMonths(1));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));
        var response = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY.plusWeeks(1)));
        assertThat(response).hasSize(1);
        assertThat(response.getFirst().days().values()).allMatch(day -> day.status() == PENDING);
        verifyNoInteractions(completionRepository, skipRepository);
    }

    @Test
    void habitCreatedOnSundayIsStillListed() {
        Habit habit = createHabit(1L, "Sunday creation", SUNDAY);
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));
        var response = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(MONDAY));
        assertThat(response).hasSize(1);
        assertThat(response.getFirst().days().get(SUNDAY.minusDays(1)).status()).isEqualTo(BEFORE_CREATION);
        assertThat(response.getFirst().days().get(SUNDAY).status()).isEqualTo(PENDING);
    }

    @ParameterizedTest
    @CsvSource({"2026-11-29T23:30:00Z,2026-11-30", "2027-01-03T23:30:00Z,2027-01-04"})
    void mondayAfterBusinessMidnightDefaultsToNewIsoWeekAndTodayIsPending(String clockInstantText, String expectedMondayText) {
        LocalDate expectedMonday = LocalDate.parse(expectedMondayText);
        Clock boundaryClock = Clock.fixed(Instant.parse(clockInstantText), BUSINESS_ZONE);
        habitQueryService = new HabitQueryService(
            habitSearchRepository, habitMapper, completionRepository,
            completionStatRepository, boundaryClock, skipRepository
        );
        Habit habit = createHabit(1L, "Boundary", expectedMonday.minusDays(7));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));

        var response = habitQueryService.getWeekOverview(OWNER_ID, null);

        assertThat(response).hasSize(1);
        assertThat(response.getFirst().days().keySet()).containsExactlyElementsOf(
            expectedMonday.datesUntil(expectedMonday.plusDays(7)).toList()
        );
        assertThat(response.getFirst().days().get(expectedMonday).status()).isEqualTo(PENDING);
        var previousWeek = habitQueryService.getWeekOverview(OWNER_ID, new IsoWeek(expectedMonday.minusWeeks(1)));
        assertThat(previousWeek).hasSize(1);
        assertThat(previousWeek.getFirst().days().get(expectedMonday.minusDays(1)).status()).isEqualTo(MISSED);
    }
}
