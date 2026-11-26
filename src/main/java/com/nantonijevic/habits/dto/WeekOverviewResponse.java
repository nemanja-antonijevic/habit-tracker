package com.nantonijevic.habits.dto;

import java.time.LocalDate;
import java.util.Map;

public record WeekOverviewResponse(
    Long id,
    String name,
    Map<LocalDate, CalendarDayResponse> days
) {
}
