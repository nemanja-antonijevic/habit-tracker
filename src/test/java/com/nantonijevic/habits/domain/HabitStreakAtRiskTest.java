package com.nantonijevic.habits.domain;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class HabitStreakAtRiskTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final ZoneId ZONE = ZoneId.of("Europe/Belgrade");

    private Habit completedOn(LocalDate date) {
        Habit habit = new Habit(101L, "Read", Instant.parse("2026-01-01T00:00:00Z"));
        habit.complete(date, ZONE);
        return habit;
    }

    @Test
    void previousScheduledCompletionIsAtRisk() {
        assertThat(completedOn(TODAY.minusDays(1)).isStreakAtRisk(TODAY, ZONE, Set.of())).isTrue();
    }

    @Test
    void archivedHabitIsNotAtRisk() {
        Habit habit = completedOn(TODAY.minusDays(1));
        habit.archive();
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void unscheduledTodayIsNotAtRisk() {
        Habit habit = completedOn(TODAY.minusDays(1));
        habit.setScheduledDays(EnumSet.of(DayOfWeek.SUNDAY));
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void completedTodayIsNotAtRisk() {
        assertThat(completedOn(TODAY).isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void skippedTodayIsNotAtRisk() {
        assertThat(completedOn(TODAY.minusDays(1)).isStreakAtRisk(TODAY, ZONE, Set.of(TODAY))).isFalse();
    }

    @Test
    void neverCompletedIsNotAtRisk() {
        Habit habit = new Habit(101L, "Read", TODAY.atStartOfDay(ZONE).toInstant());
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void storedZeroIsNotAtRiskEvenIfScheduleChangeMakesHistoryAlive() {
        LocalDate last = TODAY.minusDays(3);
        Habit habit = completedOn(last);
        habit.complete(TODAY, ZONE);
        habit.decrementCompletionCount(TODAY, List.of(last), ZONE);
        habit.setScheduledDays(EnumSet.of(last.getDayOfWeek(), TODAY.getDayOfWeek()));
        assertThat(habit.getCurrentStreak()).isZero();
        assertThat(habit.isStreakAliveGiven(last, TODAY, Set.of())).isTrue();
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void skipBridgeIsAliveEvenWhenEffectiveCurrentStreakIsZero() {
        Habit habit = completedOn(TODAY.minusDays(2));
        assertThat(habit.effectiveCurrentStreak(TODAY, ZONE)).isZero();
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of(TODAY.minusDays(1)))).isTrue();
    }

    @Test
    void missedScheduledDayBreaksTheStreak() {
        assertThat(completedOn(TODAY.minusDays(2)).isStreakAtRisk(TODAY, ZONE, Set.of())).isFalse();
    }

    @Test
    void unscheduledDaysDoNotBreakTheStreak() {
        Habit habit = completedOn(TODAY.minusDays(3));
        habit.setScheduledDays(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY));
        assertThat(habit.isStreakAtRisk(TODAY, ZONE, Set.of())).isTrue();
    }
}
