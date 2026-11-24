package com.nantonijevic.habits.dto;

public record LeaderboardEntryResponse(
    int rank,
    Long id,
    String name,
    int value
) {
}
