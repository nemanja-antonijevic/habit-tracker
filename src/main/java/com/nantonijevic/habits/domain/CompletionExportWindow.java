package com.nantonijevic.habits.domain;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

public record CompletionExportWindow(LocalDate from, LocalDate to) {
    public CompletionExportWindow {
        if (from == null || to == null) {
            throw new InvalidCompletionExportWindowException("from and to are required");
        }
        if (from.isAfter(to)) {
            throw new InvalidCompletionExportWindowException("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > 366) {
            throw new InvalidCompletionExportWindowException("Export window must not exceed 366 days inclusive");
        }
    }

    public static CompletionExportWindow parse(String from, String to) {
        return new CompletionExportWindow(parseDate(from, "from"), parseDate(to, "to"));
    }

    private static LocalDate parseDate(String value, String parameter) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new InvalidCompletionExportWindowException(parameter + " must use YYYY-MM-DD");
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            throw new InvalidCompletionExportWindowException(parameter + " must be a real calendar date");
        }
    }
}
