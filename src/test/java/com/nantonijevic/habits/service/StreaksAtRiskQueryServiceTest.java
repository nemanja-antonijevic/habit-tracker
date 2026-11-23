package com.nantonijevic.habits.service;

import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.dto.StreakAtRiskResponse;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StreaksAtRiskQueryServiceTest {
    private static final Long OWNER_ID = 101L;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final Clock BUSINESS_CLOCK = Clock.fixed(Instant.parse("2026-11-23T12:00:00Z"), BUSINESS_ZONE);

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

    // Real completion arithmetic builds the state; only the database-assigned ID is stubbed.
    private Habit createHabitWithStreak(
        long habitId,
        String name,
        int streakLength,
        LocalDate lastCompletedDate
    ) {
        Habit habit = spy(new Habit(OWNER_ID, name, Instant.parse("2026-01-01T00:00:00Z")));
        for (int daysBeforeLastCompletion = streakLength - 1;
             daysBeforeLastCompletion >= 0;
             daysBeforeLastCompletion--) {
            habit.complete(lastCompletedDate.minusDays(daysBeforeLastCompletion), BUSINESS_ZONE);
        }
        doReturn(habitId).when(habit).getId();
        return habit;
    }

    @Test
    void ranksByStreakThenNameThenIdWithOneBatchSkipRead() {
        LocalDate lastCompletedDate = TODAY.minusDays(1);
        Habit shortStreakHabit = createHabitWithStreak(8L, "A", 1, lastCompletedDate);
        Habit longStreakHabit = createHabitWithStreak(9L, "Z", 3, lastCompletedDate);
        Habit sameNameHabitWithLaterId = createHabitWithStreak(7L, "Same", 2, lastCompletedDate);
        Habit sameNameHabitWithEarlierId = createHabitWithStreak(3L, "Same", 2, lastCompletedDate);
        Habit alphabeticallyFirstHabit = createHabitWithStreak(4L, "Alpha", 2, lastCompletedDate);
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(
            shortStreakHabit, sameNameHabitWithLaterId, longStreakHabit,
            alphabeticallyFirstHabit, sameNameHabitWithEarlierId
        ));

        var result = habitQueryService.getStreaksAtRisk(OWNER_ID);

        assertThat(result).extracting(StreakAtRiskResponse::id).containsExactly(9L, 4L, 3L, 7L, 8L);
        assertThat(result).extracting(StreakAtRiskResponse::currentStreak).containsExactly(3, 2, 2, 2, 1);
        verify(skipRepository).findByHabitIdInAndSkippedOnBetween(List.of(8L, 7L, 9L, 4L, 3L), lastCompletedDate, TODAY);
        verifyNoMoreInteractions(skipRepository);
        verify(habitMapper).findActive(OWNER_ID);
        verifyNoMoreInteractions(habitMapper);
        verifyNoInteractions(completionStatRepository, completionRepository, habitSearchRepository);
    }

    @Test
    void emptyClientDoesNotQuerySkips() {
        assertThat(habitQueryService.getStreaksAtRisk(OWNER_ID)).isEmpty();
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    @Test
    void noPreviouslyCompletedDueHabitsDoesNotQuerySkips() {
        Habit completedToday = new Habit(OWNER_ID, "Done", BUSINESS_CLOCK.instant());
        completedToday.complete(TODAY, BUSINESS_ZONE);
        Habit neverCompletedHabit = new Habit(OWNER_ID, "Never", BUSINESS_CLOCK.instant());
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(completedToday, neverCompletedHabit));
        assertThat(habitQueryService.getStreaksAtRisk(OWNER_ID)).isEmpty();
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    @Test
    void usesEarliestCompletionAndGroupsEachHabitsSkipsSeparately() {
        Habit skipBridgedHabit = createHabitWithStreak(1L, "Bridged", 2, TODAY.minusDays(2));
        Habit brokenStreakHabit = createHabitWithStreak(2L, "Broken", 2, TODAY.minusDays(2));
        Habit skippedTodayHabit = createHabitWithStreak(3L, "Skipped", 2, TODAY.minusDays(1));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(
            skipBridgedHabit, brokenStreakHabit, skippedTodayHabit
        ));
        when(skipRepository.findByHabitIdInAndSkippedOnBetween(
            List.of(1L, 2L, 3L), TODAY.minusDays(2), TODAY
        )).thenReturn(List.of(new HabitSkip(1L, TODAY.minusDays(1)), new HabitSkip(3L, TODAY)));

        assertThat(habitQueryService.getStreaksAtRisk(OWNER_ID)).extracting(StreakAtRiskResponse::id).containsExactly(1L);
        verifyNoMoreInteractions(skipRepository);
        verifyNoInteractions(completionStatRepository, completionRepository);
    }

    @ParameterizedTest
    @CsvSource({"2026-11-22T22:59:59Z,false", "2026-11-22T23:00:01Z,true"})
    void usesBusinessMidnightRatherThanUtcOrSystemDate(String clockInstantText, boolean expectedRisk) {
        Clock boundaryClock = Clock.fixed(Instant.parse(clockInstantText), BUSINESS_ZONE);
        habitQueryService = new HabitQueryService(
            habitSearchRepository, habitMapper, completionRepository,
            completionStatRepository, boundaryClock, skipRepository
        );
        Habit habit = new Habit(OWNER_ID, "Midnight", boundaryClock.instant().minusSeconds(3600));
        habit.complete(LocalDate.of(2026, 11, 22), BUSINESS_ZONE);
        if (expectedRisk) {
            habit = spy(habit);
            doReturn(42L).when(habit).getId();
        }
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));

        assertThat(habitQueryService.getStreaksAtRisk(OWNER_ID)).hasSize(expectedRisk ? 1 : 0);
        if (expectedRisk) {
            verify(skipRepository).findByHabitIdInAndSkippedOnBetween(List.of(42L), LocalDate.of(2026, 11, 22), TODAY);
        } else {
            verifyNoInteractions(skipRepository);
        }
    }
}
