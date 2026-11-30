package com.nantonijevic.habits.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CompletionExportWindowTest {
    @ParameterizedTest
    @CsvSource({"2026-01-01,2026-01-02", "2026-04-02,2026-04-02",
        "2024-01-01,2024-12-31", "2025-01-01,2026-01-01", "2024-02-29,2024-02-29"})
    void acceptsValidWindowsIncludingOneDayAnd366Days(String from, String to) {
        CompletionExportWindow window = CompletionExportWindow.parse(from, to);
        assertThat(window.from()).isEqualTo(LocalDate.parse(from));
        assertThat(window.to()).isEqualTo(LocalDate.parse(to));
    }

    static Stream<Arguments> invalidWindows() {
        Stream<Arguments> invalidDates = Stream.<String>of(null, "", "2026-2-1", "2026-02-30",
            "2026-13-01", "+10000-01-01", "2026-01-01 ", " 2026-01-01", "2025-02-29")
            .flatMap(invalidDate -> Stream.of(
                Arguments.of(invalidDate, "2026-12-31"), Arguments.of("2026-01-01", invalidDate)
            ));
        return Stream.concat(invalidDates, Stream.of(
            Arguments.of(null, null), Arguments.of("2026-01-02", "2026-01-01"),
            Arguments.of("2024-01-01", "2025-01-01")
        ));
    }

    @ParameterizedTest
    @MethodSource("invalidWindows")
    void rejectsMissingInvalidReversedAnd367DayWindows(String from, String to) {
        assertThatIllegalArgumentException().isThrownBy(() -> CompletionExportWindow.parse(from, to));
    }

    @Test
    void directConstructionAlsoRejectsAnOversizedWindow() {
        assertThatIllegalArgumentException().isThrownBy(() ->
            new CompletionExportWindow(LocalDate.of(2024, 1, 1), LocalDate.of(2025, 1, 1)));
    }
}
