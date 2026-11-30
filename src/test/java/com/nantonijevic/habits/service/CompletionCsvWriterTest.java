package com.nantonijevic.habits.service;

import com.nantonijevic.habits.service.CompletionCsvWriter.CompletionRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CompletionCsvWriterTest {
    private static final String HEADER = "habit_id,habit_name,completed_on\r\n";
    private static final LocalDate COMPLETED_ON = LocalDate.of(2026, 11, 1);

    @Test
    void plainRowHasExactColumnsUtf8BytesAndFinalCrLf() {
        byte[] csv = CompletionCsvWriter.write(List.of(new CompletionRow(42L, "Read", COMPLETED_ON)));
        assertThat(csv).isEqualTo((HEADER + "42,Read,2026-11-01\r\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void emptyInputReturnsHeaderWithFinalCrLf() {
        assertThat(CompletionCsvWriter.write(List.of())).isEqualTo(HEADER.getBytes(StandardCharsets.UTF_8));
    }

    static Stream<Arguments> escapedNames() {
        return Stream.of(
            Arguments.of("Read, daily", "\"Read, daily\""),
            Arguments.of("Say \"hi\"", "\"Say \"\"hi\"\"\""),
            Arguments.of("One\rTwo", "\"One\rTwo\""),
            Arguments.of("One\nTwo", "\"One\nTwo\""),
            Arguments.of("One\r\nTwo", "\"One\r\nTwo\""),
            Arguments.of("Šetnja", "Šetnja"),
            Arguments.of("x=y", "x=y"),
            Arguments.of("'=SUM(A1)", "'=SUM(A1)")
        );
    }

    @ParameterizedTest
    @MethodSource("escapedNames")
    void escapesOnlyTheRequiredCharactersAndPreservesUtf8(String name, String expectedCell) {
        byte[] csv = CompletionCsvWriter.write(List.of(new CompletionRow(42L, name, COMPLETED_ON)));
        assertThat(csv).isEqualTo((HEADER + "42," + expectedCell + ",2026-11-01\r\n").getBytes(StandardCharsets.UTF_8));
    }

    static Stream<Arguments> formulaNames() {
        return Stream.of(
            Arguments.of("=1+1", "'=1+1"),
            Arguments.of("+1+1", "'+1+1"),
            Arguments.of("-1+1", "'-1+1"),
            Arguments.of("@SUM(A1)", "'@SUM(A1)"),
            Arguments.of("\t=1+1", "'\t=1+1"),
            Arguments.of("\r=1+1", "\"'\r=1+1\"")
        );
    }

    @ParameterizedTest
    @MethodSource("formulaNames")
    void prefixesOnlyTheUserControlledNameBeforeEscaping(String name, String expectedCell) {
        byte[] csv = CompletionCsvWriter.write(List.of(new CompletionRow(42L, name, COMPLETED_ON)));
        assertThat(csv).isEqualTo((HEADER + "42," + expectedCell + ",2026-11-01\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
