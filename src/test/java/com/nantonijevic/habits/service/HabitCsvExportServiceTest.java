package com.nantonijevic.habits.service;

import com.nantonijevic.habits.domain.CompletionExportWindow;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitCompletionStatRepository;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.repository.HabitSearchRepository;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HabitCsvExportServiceTest {
    private static final Long OWNER_ID = 101L;
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 2, 28);
    private static final CompletionExportWindow WINDOW = new CompletionExportWindow(FROM, TO);
    private static final String HEADER = "habit_id,habit_name,completed_on\r\n";

    @Mock
    private HabitMapper habitMapper;

    @Mock
    private HabitSearchRepository habitSearchRepository;

    @Mock
    private HabitCompletionRepository completionRepository;

    @Mock
    private HabitCompletionStatRepository completionStatRepository;

    @Mock
    private HabitSkipRepository skipRepository;

    private HabitQueryService habitQueryService;

    @BeforeEach
    void setUp() {
        habitQueryService = new HabitQueryService(
            habitSearchRepository, habitMapper, completionRepository,
            completionStatRepository, Clock.systemUTC(), skipRepository
        );
    }

    private Habit habit(long habitId, String name) {
        Habit habit = spy(new Habit(OWNER_ID, name, Instant.parse("2020-01-01T00:00:00Z")));
        doReturn(habitId).when(habit).getId();
        return habit;
    }

    @Test
    void exportsDateThenIdOrderWithOneBatchAndAlreadyLoadedNames() {
        Habit higherIdHabit = habit(8L, "Alpha");
        Habit lowerIdHabit = habit(2L, "Zulu");
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(higherIdHabit, lowerIdHabit));
        when(completionRepository.findByHabitIdInAndCompletedOnBetween(List.of(8L, 2L), FROM, TO))
            .thenReturn(List.of(new HabitCompletion(8L, FROM.plusDays(1)),
                new HabitCompletion(2L, FROM.plusDays(1)), new HabitCompletion(8L, FROM)));

        byte[] csv = habitQueryService.exportCompletions(OWNER_ID, WINDOW);

        assertThat(csv).isEqualTo((HEADER + "8,Alpha,2026-01-01\r\n"
            + "2,Zulu,2026-01-02\r\n8,Alpha,2026-01-02\r\n").getBytes(StandardCharsets.UTF_8));
        verify(habitMapper).findActive(OWNER_ID);
        verifyNoMoreInteractions(habitMapper);
        verify(completionRepository).findByHabitIdInAndCompletedOnBetween(List.of(8L, 2L), FROM, TO);
        verifyNoMoreInteractions(completionRepository);
        verifyNoInteractions(completionStatRepository, skipRepository, habitSearchRepository);
    }

    @Test
    void emptyClientGetsHeaderWithoutCompletionQuery() {
        assertThat(habitQueryService.exportCompletions(OWNER_ID, WINDOW))
            .isEqualTo(HEADER.getBytes(StandardCharsets.UTF_8));
        verify(habitMapper).findActive(OWNER_ID);
        verifyNoInteractions(completionRepository, completionStatRepository, skipRepository);
    }

    @Test
    void habitsWithoutCompletionsStillGetHeaderAndOneBatchRead() {
        Habit habit = habit(42L, "Read");
        when(habitMapper.findActive(OWNER_ID)).thenReturn(List.of(habit));
        assertThat(habitQueryService.exportCompletions(OWNER_ID, WINDOW))
            .isEqualTo(HEADER.getBytes(StandardCharsets.UTF_8));
        verify(completionRepository).findByHabitIdInAndCompletedOnBetween(List.of(42L), FROM, TO);
    }
}
