package com.nantonijevic.habits.domain;

public class HabitLimitReachedException extends RuntimeException {
    public HabitLimitReachedException(int limit) {
        super("Active habit limit reached (" + limit + "). Archive or delete a habit first.");
    }
}
