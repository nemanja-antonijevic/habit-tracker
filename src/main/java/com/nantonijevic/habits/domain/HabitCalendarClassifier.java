package com.nantonijevic.habits.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

public final class HabitCalendarClassifier {

    private HabitCalendarClassifier() {
    }

    public static HabitCalendarStatus classify(
        LocalDate date,
        LocalDate createdDate,
        LocalDate today,
        Set<DayOfWeek> scheduledDays,
        Set<LocalDate> completedDates,
        Set<LocalDate> skippedDates
    ) {
        if (completedDates.contains(date)) {
            return HabitCalendarStatus.COMPLETED;
        }
        if (skippedDates.contains(date)) {
            return HabitCalendarStatus.SKIPPED;
        }
        if (date.isBefore(createdDate)) {
            return HabitCalendarStatus.BEFORE_CREATION;
        }
        if (!scheduledDays.contains(date.getDayOfWeek())) {
            return HabitCalendarStatus.NOT_SCHEDULED;
        }
        if (!date.isBefore(today)) {
            return HabitCalendarStatus.PENDING;
        }
        return HabitCalendarStatus.MISSED;
    }
}
