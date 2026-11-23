package com.nantonijevic.habits.dto;

public record StreakAtRiskResponse(
    Long id,
    String name,
    int currentStreak
) {
}
