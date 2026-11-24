package com.nantonijevic.habits.domain;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class HabitLiveCurrentStreakTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");

    private Habit createHabitWithStreak(int streakLength, LocalDate lastCompletedDate) {
        Habit habit = new Habit(101L, "Read", Instant.parse("2026-01-01T00:00:00Z"));
        for (int daysBeforeLastCompletion = streakLength - 1;
             daysBeforeLastCompletion >= 0;
             daysBeforeLastCompletion--) {
            habit.complete(lastCompletedDate.minusDays(daysBeforeLastCompletion), BUSINESS_ZONE);
        }
        return habit;
    }

    @Test
    void completionTodayKeepsTheStoredStreak() {
        Habit habit = createHabitWithStreak(4, TODAY);
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of())).isEqualTo(4);
    }

    @Test
    void previousScheduledCompletionKeepsTheStoredStreak() {
        Habit habit = createHabitWithStreak(3, TODAY.minusDays(1));
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of())).isEqualTo(3);
    }

    @Test
    void skipBridgeKeepsTheStoredStreak() {
        Habit habit = createHabitWithStreak(5, TODAY.minusDays(2));
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of(TODAY.minusDays(1))))
            .isEqualTo(5);
    }

    @Test
    void missedScheduledDayMakesStoredThirtyLiveZero() {
        Habit habit = createHabitWithStreak(30, TODAY.minusDays(2));
        assertThat(habit.getCurrentStreak()).isEqualTo(30);
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of())).isZero();
    }

    @Test
    void unscheduledGapDoesNotBreakTheStreak() {
        Habit habit = createHabitWithStreak(2, TODAY.minusDays(3));
        habit.setScheduledDays(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY));
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of())).isEqualTo(2);
    }

    @Test
    void neverCompletedReturnsZero() {
        Habit habit = createHabitWithStreak(0, TODAY);
        assertThat(habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, Set.of())).isZero();
    }

    @Test
    void nullTodayFailsEvenForNeverCompletedHabit() {
        Habit habit = createHabitWithStreak(0, TODAY);
        assertThatNullPointerException().isThrownBy(() ->
            habit.liveCurrentStreak(null, BUSINESS_ZONE, Set.of()));
    }

    @Test
    void nullZoneFailsEvenForNeverCompletedHabit() {
        Habit habit = createHabitWithStreak(0, TODAY);
        assertThatNullPointerException().isThrownBy(() ->
            habit.liveCurrentStreak(TODAY, null, Set.of()));
    }

    @Test
    void nullSkipsFailEvenForNeverCompletedHabit() {
        Habit habit = createHabitWithStreak(0, TODAY);
        assertThatNullPointerException().isThrownBy(() ->
            habit.liveCurrentStreak(TODAY, BUSINESS_ZONE, null));
    }
}
