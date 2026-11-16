package com.nantonijevic.habits.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Stream;

import static com.nantonijevic.habits.domain.HabitCalendarStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class HabitCalendarClassifierTest {

    private static final LocalDate CREATED = LocalDate.of(2026, 11, 5);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 16);

    record Case(String name, LocalDate date, boolean scheduled,
                boolean completed, boolean skipped, HabitCalendarStatus expected) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Case> cases() {
        LocalDate yesterday = TODAY.minusDays(1);
        LocalDate before = CREATED.minusDays(1);
        return Stream.of(
            new Case("completed", yesterday, true, true, false, COMPLETED),
            new Case("skipped", yesterday, true, false, true, SKIPPED),
            new Case("before creation", before, true, false, false, BEFORE_CREATION),
            new Case("not scheduled", yesterday, false, false, false, NOT_SCHEDULED),
            new Case("today pending", TODAY, true, false, false, PENDING),
            new Case("future pending", TODAY.plusDays(1), true, false, false, PENDING),
            new Case("yesterday missed", yesterday, true, false, false, MISSED),
            new Case("creation date itself", CREATED, true, false, false, MISSED),
            new Case("completion beats schedule", yesterday, false, true, false, COMPLETED),
            new Case("completion beats skip", yesterday, true, true, true, COMPLETED),
            new Case("completion before creation", before, false, true, false, COMPLETED),
            new Case("skip beats schedule", yesterday, false, false, true, SKIPPED),
            new Case("skip before creation", before, false, false, true, SKIPPED),
            new Case("before creation beats schedule", before, false, false, false, BEFORE_CREATION),
            new Case("future unscheduled", TODAY.plusDays(1), false, false, false, NOT_SCHEDULED)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void classifiesAccordingToPrecedence(Case example) {
        Set<DayOfWeek> schedule = example.scheduled()
            ? EnumSet.allOf(DayOfWeek.class)
            : EnumSet.complementOf(EnumSet.of(example.date().getDayOfWeek()));

        assertThat(HabitCalendarClassifier.classify(
            example.date(), CREATED, TODAY, schedule,
            example.completed() ? Set.of(example.date()) : Set.of(),
            example.skipped() ? Set.of(example.date()) : Set.of()
        )).isEqualTo(example.expected());
    }
}
