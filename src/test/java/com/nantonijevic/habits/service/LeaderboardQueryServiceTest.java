package com.nantonijevic.habits.service;

import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.dto.LeaderboardEntryResponse;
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
class LeaderboardQueryServiceTest {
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

    private Habit createHabitWithStreak(long habitId, String name, int streakLength, LocalDate lastCompletedDate) {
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
    void currentStreakReadsOneBatchAndDropsDeadStoredStreaks() {
        Habit deadHabit = createHabitWithStreak(1L, "Dead", 30, TODAY.minusDays(2));
        Habit liveHabit = createHabitWithStreak(2L, "Live", 5, TODAY.minusDays(1));
        Habit bridgedHabit = createHabitWithStreak(3L, "Bridged", 6, TODAY.minusDays(2));
        Habit neverCompletedHabit = createHabitWithStreak(4L, "Never", 0, TODAY);
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(
            deadHabit, liveHabit, bridgedHabit, neverCompletedHabit
        ));
        when(skipRepository.findByHabitIdInAndSkippedOnBetween(
            List.of(1L, 2L, 3L), TODAY.minusDays(2), TODAY
        )).thenReturn(List.of(new HabitSkip(3L, TODAY.minusDays(1))));

        var leaderboard = habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.CURRENT_STREAK, 10);

        assertThat(leaderboard).containsExactly(
            new LeaderboardEntryResponse(1, 3L, "Bridged", 6),
            new LeaderboardEntryResponse(2, 2L, "Live", 5)
        );
        verify(skipRepository).findByHabitIdInAndSkippedOnBetween(
            List.of(1L, 2L, 3L), TODAY.minusDays(2), TODAY
        );
        verifyNoMoreInteractions(skipRepository);
        verify(habitMapper).findActive(OWNER_ID);
        verifyNoMoreInteractions(habitMapper);
        verifyNoInteractions(completionRepository, completionStatRepository, habitSearchRepository);
    }

    @Test
    void noLastCompletionDoesNotReadSkips() {
        Habit neverCompletedHabit = createHabitWithStreak(1L, "Never", 0, TODAY);
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(neverCompletedHabit));
        assertThat(habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.CURRENT_STREAK, 10)).isEmpty();
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    @Test
    void emptyClientDoesNotReadSkips() {
        assertThat(habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.CURRENT_STREAK, 10)).isEmpty();
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    private void givenStoredMetrics() {
        Habit habitWithMoreCompletions = createHabitWithStreak(1L, "More completions", 3, TODAY.minusDays(8));
        habitWithMoreCompletions.complete(TODAY.minusDays(1), BUSINESS_ZONE);
        habitWithMoreCompletions.complete(TODAY, BUSINESS_ZONE);
        Habit habitWithLongerStreak = createHabitWithStreak(2L, "Longer streak", 4, TODAY.minusDays(8));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habitWithMoreCompletions, habitWithLongerStreak));
    }

    @Test
    void longestStreakUsesStoredColumnWithoutSkips() {
        givenStoredMetrics();
        var leaderboard = habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.LONGEST_STREAK, 10);
        assertThat(leaderboard).containsExactly(
            new LeaderboardEntryResponse(1, 2L, "Longer streak", 4),
            new LeaderboardEntryResponse(2, 1L, "More completions", 3)
        );
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    @Test
    void completionCountUsesStoredColumnWithoutSkips() {
        givenStoredMetrics();
        var leaderboard = habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.COMPLETION_COUNT, 10);
        assertThat(leaderboard).containsExactly(
            new LeaderboardEntryResponse(1, 1L, "More completions", 5),
            new LeaderboardEntryResponse(2, 2L, "Longer streak", 4)
        );
        verifyNoInteractions(skipRepository, completionStatRepository, completionRepository);
    }

    @ParameterizedTest
    @CsvSource({"2026-11-22T22:59:59Z,1", "2026-11-22T23:00:01Z,0"})
    void currentStreakUsesBusinessMidnightInsteadOfUtcDate(String clockInstantText, int expectedEntries) {
        Clock boundaryClock = Clock.fixed(Instant.parse(clockInstantText), BUSINESS_ZONE);
        habitQueryService = new HabitQueryService(
            habitSearchRepository, habitMapper, completionRepository,
            completionStatRepository, boundaryClock, skipRepository
        );
        Habit habit = createHabitWithStreak(42L, "Midnight", 2, LocalDate.of(2026, 11, 21));
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));

        assertThat(habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.CURRENT_STREAK, 10))
            .hasSize(expectedEntries);
        verify(skipRepository).findByHabitIdInAndSkippedOnBetween(
            List.of(42L), LocalDate.of(2026, 11, 21), LocalDate.now(boundaryClock)
        );
    }
}
