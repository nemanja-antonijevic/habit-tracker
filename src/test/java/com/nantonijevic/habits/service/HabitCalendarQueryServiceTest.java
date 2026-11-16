package com.nantonijevic.habits.service;

import com.nantonijevic.habits.domain.*;
import com.nantonijevic.habits.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.*;
import java.util.EnumSet;
import java.util.List;

import static com.nantonijevic.habits.domain.HabitCalendarStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HabitCalendarQueryServiceTest {
    private static final Long OWNER = 101L;
    private static final Long ID = 42L;
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-11-16T12:00:00Z"), ZoneId.of("Europe/Belgrade")
    );

    @Mock HabitSearchRepository search;
    @Mock HabitMapper mapper;
    @Mock HabitCompletionRepository completions;
    @Mock HabitCompletionStatRepository stats;
    @Mock HabitSkipRepository skips;

    private HabitQueryService service;

    @BeforeEach
    void setUp() {
        service = new HabitQueryService(search, mapper, completions, stats, CLOCK, skips);
    }

    private Habit givenHabit(Instant created) {
        Habit habit = new Habit(OWNER, "Read", created);
        when(mapper.findById(OWNER, ID)).thenReturn(habit);
        return habit;
    }

    @ParameterizedTest
    @CsvSource({"2026-04,30", "2026-07,31", "2024-02,29", "2025-02,28"})
    void includesEveryDayInAscendingOrder(String value, int expectedLength) {
        givenHabit(Instant.parse("2020-01-01T00:00:00Z"));
        YearMonth month = YearMonth.parse(value);

        var calendar = service.getCalendar(OWNER, ID, month);

        assertThat(calendar).hasSize(expectedLength);
        assertThat(calendar.keySet()).containsExactlyElementsOf(
            month.atDay(1).datesUntil(month.atEndOfMonth().plusDays(1)).toList()
        );
        verify(completions).findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
            ID, month.atDay(1), month.atEndOfMonth()
        );
        verify(skips).findByHabitIdAndSkippedOnBetween(ID, month.atDay(1), month.atEndOfMonth());
        verifyNoInteractions(stats, search);
    }

    @Test
    void monthBeforeCreationDoesNotReadHistory() {
        givenHabit(Instant.parse("2026-11-05T00:00:00Z"));

        var calendar = service.getCalendar(OWNER, ID, YearMonth.of(2026, 10));

        assertThat(calendar).hasSize(31);
        assertThat(calendar.values()).allMatch(day -> day.status() == BEFORE_CREATION);
        verifyNoInteractions(completions, skips, stats);
    }

    @Test
    void futureMonthContainsOnlyPendingAndNotScheduled() {
        Habit habit = givenHabit(Instant.parse("2026-11-05T00:00:00Z"));
        habit.setScheduledDays(EnumSet.of(DayOfWeek.MONDAY));

        var calendar = service.getCalendar(OWNER, ID, YearMonth.of(2026, 12));

        assertThat(calendar).hasSize(31);
        calendar.forEach((date, day) -> assertThat(day.status()).isEqualTo(
            date.getDayOfWeek() == DayOfWeek.MONDAY ? PENDING : NOT_SCHEDULED
        ));
        verifyNoInteractions(completions, skips, stats);
    }

    @Test
    void archivedHabitReadsAuthoritativeEventsAndKeepsTrailingMissedDays() {
        Habit habit = givenHabit(Instant.parse("2026-11-05T00:00:00Z"));
        habit.setScheduledDays(EnumSet.of(DayOfWeek.MONDAY));
        habit.archive();
        LocalDate completed = LocalDate.of(2026, 11, 7);
        LocalDate skipped = LocalDate.of(2026, 11, 8);
        when(completions.findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
            ID, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)
        )).thenReturn(List.of(new HabitCompletion(ID, completed)));
        when(skips.findByHabitIdAndSkippedOnBetween(
            ID, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)
        )).thenReturn(List.of(new HabitSkip(ID, skipped)));

        var calendar = service.getCalendar(OWNER, ID, YearMonth.of(2026, 11));

        assertThat(calendar.get(completed).status()).isEqualTo(COMPLETED);
        assertThat(calendar.get(skipped).status()).isEqualTo(SKIPPED);
        assertThat(calendar.get(LocalDate.of(2026, 11, 4)).status()).isEqualTo(BEFORE_CREATION);
        assertThat(calendar.get(LocalDate.of(2026, 11, 9)).status()).isEqualTo(MISSED);
        assertThat(calendar.get(LocalDate.of(2026, 11, 16)).status()).isEqualTo(PENDING);
        verifyNoInteractions(stats);
    }

    @Test
    void overlappingMonthStillGivesRecordedEventsPrecedenceBeforeCreation() {
        givenHabit(Instant.parse("2026-11-05T00:00:00Z"));
        LocalDate date = LocalDate.of(2026, 11, 1);
        when(completions.findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
            ID, date, LocalDate.of(2026, 11, 30)
        )).thenReturn(List.of(new HabitCompletion(ID, date)));

        assertThat(service.getCalendar(OWNER, ID, YearMonth.of(2026, 11))
            .get(date).status()).isEqualTo(COMPLETED);
    }

    @Test
    void creationDateAndTodayUseBusinessClockZone() {
        Clock clock = Clock.fixed(Instant.parse("2026-10-31T23:30:00Z"), ZoneId.of("Europe/Belgrade"));
        service = new HabitQueryService(search, mapper, completions, stats, clock, skips);
        givenHabit(Instant.parse("2026-09-30T22:30:00Z"));

        var october = service.getCalendar(OWNER, ID, YearMonth.of(2026, 10));
        var november = service.getCalendar(OWNER, ID, YearMonth.of(2026, 11));

        assertThat(october.get(LocalDate.of(2026, 10, 1)).status()).isEqualTo(MISSED);
        assertThat(november.get(LocalDate.of(2026, 11, 1)).status()).isEqualTo(PENDING);
        verify(completions).findByHabitIdAndCompletedOnBetweenOrderByCompletedOnAsc(
            ID, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)
        );
    }

    @Test
    void missingOrForeignHabitFailsBeforeReadingHistory() {
        assertThatThrownBy(() -> service.getCalendar(OWNER, ID, YearMonth.of(2026, 11)))
            .isInstanceOf(HabitNotFoundException.class);
        verifyNoInteractions(completions, skips, stats);
    }
}
