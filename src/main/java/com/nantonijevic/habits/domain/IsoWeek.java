package com.nantonijevic.habits.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoField;
import java.time.temporal.IsoFields;
import java.util.Objects;

public record IsoWeek(LocalDate monday) {
    public IsoWeek {
        Objects.requireNonNull(monday, "monday must not be null");
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("monday must be a Monday");
        }
    }

    public static IsoWeek parse(String input) {
        Objects.requireNonNull(input, "week must not be null");
        if (!input.matches("[0-9]{4}-W[0-9]{2}")) {
            throw new IllegalArgumentException("week must use YYYY-Www");
        }

        int weekBasedYear = Integer.parseInt(input.substring(0, 4));
        int weekNumber = Integer.parseInt(input.substring(6));
        int weeksInYear = LocalDate.of(weekBasedYear, 12, 28).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        if (weekNumber < 1 || weekNumber > weeksInYear) {
            throw new IllegalArgumentException("week does not exist in the requested ISO year");
        }

        LocalDate monday = LocalDate.of(weekBasedYear, 1, 4)
            .with(ChronoField.DAY_OF_WEEK, 1)
            .plusWeeks(weekNumber - 1L);
        return new IsoWeek(monday);
    }

    public static IsoWeek containing(LocalDate date) {
        Objects.requireNonNull(date, "date must not be null");
        return new IsoWeek(date.with(ChronoField.DAY_OF_WEEK, 1));
    }

    public LocalDate sunday() {
        return monday.plusDays(6);
    }
}
