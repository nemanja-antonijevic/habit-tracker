package com.nantonijevic.habits.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

final class CompletionCsvWriter {
    private CompletionCsvWriter() {
    }

    record CompletionRow(Long habitId, String habitName, LocalDate completedOn) {
    }

    static byte[] write(List<CompletionRow> rows) {
        StringBuilder csv = new StringBuilder("habit_id,habit_name,completed_on\r\n");
        for (CompletionRow row : rows) {
            csv.append(row.habitId()).append(',')
                .append(escapeName(row.habitName())).append(',')
                .append(row.completedOn()).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String escapeName(String habitName) {
        String name = habitName;
        if (!name.isEmpty() && "=+-@\t\r".indexOf(name.charAt(0)) >= 0) {
            name = "'" + name;
        }
        if (name.indexOf(',') >= 0 || name.indexOf('"') >= 0
            || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0) {
            return "\"" + name.replace("\"", "\"\"") + "\"";
        }
        return name;
    }
}
