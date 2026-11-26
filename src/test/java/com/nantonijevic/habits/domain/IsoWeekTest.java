package com.nantonijevic.habits.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class IsoWeekTest {
    @ParameterizedTest
    @CsvSource({
        "2026-W48,2026-11-23,2026-11-29",
        "2026-W49,2026-11-30,2026-12-06",
        "2026-W01,2025-12-29,2026-01-04",
        "2026-W53,2026-12-28,2027-01-03",
        "2025-W52,2025-12-22,2025-12-28",
        "2027-W01,2027-01-04,2027-01-10",
        "2022-W01,2022-01-03,2022-01-09",
        "2023-W01,2023-01-02,2023-01-08"
    })
    void parsesIsoWeekBasedYearAndMondayToSunday(String input, String monday, String sunday) {
        IsoWeek week = IsoWeek.parse(input);
        assertThat(week.monday()).isEqualTo(LocalDate.parse(monday));
        assertThat(week.sunday()).isEqualTo(LocalDate.parse(sunday));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-W53", "2026-W1", "2026-W00", "2026-W54", "2026-48",
        "2026-w48", "2026-W48-1", "+10000-W01", " 2026-W48", "2026-W48 ", "", "2026-W99"})
    void rejectsInvalidWeek(String input) {
        assertThatIllegalArgumentException().isThrownBy(() -> IsoWeek.parse(input));
    }

    @ParameterizedTest
    @CsvSource({
        "2025-12-31,2026-W01,2025-12-29,2026-01-04",
        "2026-11-30,2026-W49,2026-11-30,2026-12-06",
        "2027-01-01,2026-W53,2026-12-28,2027-01-03",
        "2027-01-04,2027-W01,2027-01-04,2027-01-10",
        "2022-01-01,2021-W52,2021-12-27,2022-01-02",
        "2022-01-03,2022-W01,2022-01-03,2022-01-09",
        "2023-01-01,2022-W52,2022-12-26,2023-01-01",
        "2023-01-02,2023-W01,2023-01-02,2023-01-08"
    })
    void containingDateUsesMondayAndWeekBasedYear(
        String date,
        String expectedWeek,
        String expectedMonday,
        String expectedSunday
    ) {
        IsoWeek week = IsoWeek.containing(LocalDate.parse(date));
        assertThat(week.monday()).isEqualTo(LocalDate.parse(expectedMonday));
        assertThat(week.sunday()).isEqualTo(LocalDate.parse(expectedSunday));
        assertThat(week).isEqualTo(IsoWeek.parse(expectedWeek));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-25", "2026-11-29"})
    void constructorRejectsNonMonday(String date) {
        assertThatIllegalArgumentException().isThrownBy(() -> new IsoWeek(LocalDate.parse(date)));
    }

    @Test
    void constructorAcceptsMonday() {
        LocalDate monday = LocalDate.of(2027, 1, 4);
        assertThat(new IsoWeek(monday).monday()).isEqualTo(monday);
    }

    @Test
    void constructorRejectsNull() {
        assertThatNullPointerException().isThrownBy(() -> new IsoWeek(null));
    }
}
