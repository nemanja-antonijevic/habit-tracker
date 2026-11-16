package com.nantonijevic.habits.dto;

import com.nantonijevic.habits.domain.HabitCalendarStatus;

public record CalendarDayResponse(
    HabitCalendarStatus status
) {
}
