package com.nantonijevic.habits.service;

import com.nantonijevic.habits.dto.LeaderboardEntryResponse;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class LeaderboardRanking {
    private LeaderboardRanking() {
    }

    record HabitValue(Long id, String name, int value) {
    }

    static List<LeaderboardEntryResponse> rank(List<HabitValue> habitValues, int limit) {
        List<HabitValue> orderedValues = habitValues.stream()
            .filter(habitValue -> habitValue.value() > 0)
            .sorted(Comparator.comparingInt(HabitValue::value).reversed()
                .thenComparing(HabitValue::name)
                .thenComparing(HabitValue::id))
            .toList();
        List<LeaderboardEntryResponse> rankedEntries = new ArrayList<>();
        int previousValue = 0;
        int rank = 0;

        for (int index = 0; index < orderedValues.size(); index++) {
            HabitValue habitValue = orderedValues.get(index);
            if (index == 0 || habitValue.value() != previousValue) {
                rank = index + 1;
            }
            rankedEntries.add(new LeaderboardEntryResponse(
                rank, habitValue.id(), habitValue.name(), habitValue.value()
            ));
            previousValue = habitValue.value();
        }

        return List.copyOf(rankedEntries.subList(0, Math.min(limit, rankedEntries.size())));
    }
}
