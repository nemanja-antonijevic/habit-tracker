package com.nantonijevic.habits.service;

import com.nantonijevic.habits.dto.LeaderboardEntryResponse;
import com.nantonijevic.habits.service.LeaderboardRanking.HabitValue;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LeaderboardRankingTest {

    @Test
    void sortsByValueThenNameThenIdAndUsesCompetitionRanks() {
        List<HabitValue> values = List.of(
            new HabitValue(8L, "Same", 5),
            new HabitValue(7L, "Z", 10),
            new HabitValue(2L, "Same", 5),
            new HabitValue(4L, "Alpha", 5),
            new HabitValue(9L, "Low", 1)
        );

        var ranked = LeaderboardRanking.rank(values, 50);

        assertThat(ranked).extracting(LeaderboardEntryResponse::id).containsExactly(7L, 4L, 2L, 8L, 9L);
        assertThat(ranked).extracting(LeaderboardEntryResponse::value).containsExactly(10, 5, 5, 5, 1);
        assertThat(ranked).extracting(LeaderboardEntryResponse::rank).containsExactly(1, 2, 2, 2, 5);
    }

    @Test
    void sharedFirstRankSkipsSecondRank() {
        var ranked = LeaderboardRanking.rank(List.of(
            new HabitValue(1L, "First", 10), new HabitValue(2L, "Second", 10),
            new HabitValue(3L, "Third", 3)
        ), 10);
        assertThat(ranked).extracting(LeaderboardEntryResponse::rank).containsExactly(1, 1, 3);
    }

    @Test
    void limitCutsInsideTieWithoutChangingItsRankAndSelectsTheBestValues() {
        var ranked = LeaderboardRanking.rank(List.of(
            new HabitValue(9L, "Low", 1), new HabitValue(3L, "Zulu", 5),
            new HabitValue(2L, "Alpha", 5), new HabitValue(1L, "Top", 10)
        ), 2);
        assertThat(ranked).containsExactly(
            new LeaderboardEntryResponse(1, 1L, "Top", 10),
            new LeaderboardEntryResponse(2, 2L, "Alpha", 5)
        );
    }

    @Test
    void excludesZeroAndNegativeValues() {
        var ranked = LeaderboardRanking.rank(List.of(
            new HabitValue(1L, "Zero", 0), new HabitValue(2L, "Negative", -1),
            new HabitValue(3L, "Positive", 4)
        ), 10);
        assertThat(ranked).containsExactly(new LeaderboardEntryResponse(1, 3L, "Positive", 4));
    }

    @Test
    void emptyInputReturnsEmptyList() {
        assertThat(LeaderboardRanking.rank(List.of(), 10)).isEmpty();
    }
}
