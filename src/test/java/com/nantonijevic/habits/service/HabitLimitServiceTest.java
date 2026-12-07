package com.nantonijevic.habits.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nantonijevic.habits.config.HabitLimitProperties;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitLimitReachedException;
import com.nantonijevic.habits.domain.HabitNotFoundException;
import com.nantonijevic.habits.event.DashboardChangedEvent;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import com.nantonijevic.habits.repository.HabitWriteRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HabitLimitServiceTest {
    private static final Long OWNER_ID = 101L;
    private static final Long HABIT_ID = 42L;
    private static final int LIMIT = 5;
    private static final Clock BUSINESS_CLOCK = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneId.of("Europe/Belgrade"));

    @Mock
    private HabitWriteRepository habitWriteRepository;

    @Mock
    private HabitMapper habitMapper;

    @Mock
    private HabitCompletionRepository completionRepository;

    @Mock
    private HabitSkipRepository skipRepository;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private HabitCompletionMetrics habitCompletionMetrics;

    private HabitCommandService habitCommandService;

    @BeforeEach
    void setUp() {
        habitCommandService = new HabitCommandService(habitWriteRepository, habitMapper, completionRepository, skipRepository,
            applicationEventPublisher, transactionTemplate, BUSINESS_CLOCK, habitCompletionMetrics, new HabitLimitProperties(LIMIT));
        lenient().when(habitWriteRepository.save(any(Habit.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 4})
    void createBelowLimitLocksThenCountsAndSaves(long activeCount) {
        when(habitMapper.countActive(OWNER_ID)).thenReturn(activeCount);
        Habit saved = habitCommandService.create(OWNER_ID, "Read", null);
        assertThat(saved.getName()).isEqualTo("Read");
        InOrder calls = inOrder(habitMapper, habitWriteRepository, applicationEventPublisher);
        calls.verify(habitMapper).lockOwner(OWNER_ID);
        calls.verify(habitMapper).countActive(OWNER_ID);
        calls.verify(habitWriteRepository).save(saved);
        calls.verify(applicationEventPublisher).publishEvent(any(DashboardChangedEvent.class));
        verifyNoMoreInteractions(habitMapper);
    }

    @ParameterizedTest
    @ValueSource(longs = {5, 8})
    void createAtOrAboveLimitRejectsBeforeAnySaveOrEvent(long activeCount) {
        when(habitMapper.countActive(OWNER_ID)).thenReturn(activeCount);
        assertThatThrownBy(() -> habitCommandService.create(OWNER_ID, "Private habit name", null))
            .isInstanceOf(HabitLimitReachedException.class)
            .hasMessage("Active habit limit reached (5). Archive or delete a habit first.");
        verifyNoInteractions(habitWriteRepository, applicationEventPublisher);
        InOrder calls = inOrder(habitMapper);
        calls.verify(habitMapper).lockOwner(OWNER_ID);
        calls.verify(habitMapper).countActive(OWNER_ID);
        verifyNoMoreInteractions(habitMapper);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 4})
    void archivedUnarchiveBelowLimitLocksBeforeReadAndCount(long activeCount) {
        Habit habit = new Habit(OWNER_ID, "Read", BUSINESS_CLOCK.instant());
        habit.archive();
        when(habitMapper.findById(OWNER_ID, HABIT_ID)).thenReturn(habit);
        when(habitMapper.countActive(OWNER_ID)).thenReturn(activeCount);
        assertThat(habitCommandService.unarchive(OWNER_ID, HABIT_ID)).isSameAs(habit);
        assertThat(habit.isArchived()).isFalse();
        InOrder calls = inOrder(habitMapper, habitWriteRepository, applicationEventPublisher);
        calls.verify(habitMapper).lockOwner(OWNER_ID);
        calls.verify(habitMapper).findById(OWNER_ID, HABIT_ID);
        calls.verify(habitMapper).countActive(OWNER_ID);
        calls.verify(habitWriteRepository).save(habit);
        calls.verify(applicationEventPublisher).publishEvent(any(DashboardChangedEvent.class));
        verifyNoMoreInteractions(habitMapper);
    }

    @ParameterizedTest
    @ValueSource(longs = {5, 8})
    void archivedUnarchiveAtOrAboveLimitLeavesHabitArchivedWithoutSaveOrEvent(long activeCount) {
        Habit habit = new Habit(OWNER_ID, "Read", BUSINESS_CLOCK.instant());
        habit.archive();
        when(habitMapper.findById(OWNER_ID, HABIT_ID)).thenReturn(habit);
        when(habitMapper.countActive(OWNER_ID)).thenReturn(activeCount);
        assertThatThrownBy(() -> habitCommandService.unarchive(OWNER_ID, HABIT_ID))
            .isInstanceOf(HabitLimitReachedException.class).hasMessageContaining("(5)");
        assertThat(habit.isArchived()).isTrue();
        verifyNoInteractions(habitWriteRepository, applicationEventPublisher);
    }

    @ParameterizedTest
    @ValueSource(longs = {4, 5, 8})
    void activeUnarchiveIsIdempotentAndDoesNotCountAtAnyBoundary(long activeCount) {
        Habit habit = new Habit(OWNER_ID, "Read", BUSINESS_CLOCK.instant());
        when(habitMapper.findById(OWNER_ID, HABIT_ID)).thenReturn(habit);
        lenient().when(habitMapper.countActive(OWNER_ID)).thenReturn(activeCount);
        assertThat(habitCommandService.unarchive(OWNER_ID, HABIT_ID)).isSameAs(habit);
        assertThat(habit.isArchived()).isFalse();
        InOrder calls = inOrder(habitMapper, habitWriteRepository, applicationEventPublisher);
        calls.verify(habitMapper).lockOwner(OWNER_ID);
        calls.verify(habitMapper).findById(OWNER_ID, HABIT_ID);
        calls.verify(habitWriteRepository).save(habit);
        calls.verify(applicationEventPublisher).publishEvent(any(DashboardChangedEvent.class));
        verify(habitMapper, never()).countActive(any());
        verifyNoMoreInteractions(habitMapper);
    }

    @Test
    void missingOrForeignHabitStillReportsNotFoundWithoutCount() {
        assertThatThrownBy(() -> habitCommandService.unarchive(OWNER_ID, HABIT_ID)).isInstanceOf(HabitNotFoundException.class);
        InOrder calls = inOrder(habitMapper);
        calls.verify(habitMapper).lockOwner(OWNER_ID);
        calls.verify(habitMapper).findById(OWNER_ID, HABIT_ID);
        verify(habitMapper, never()).countActive(any());
        verifyNoInteractions(habitWriteRepository, applicationEventPublisher);
    }

    @Test
    void rejectedOperationLogsOneInfoLineWithClientAndConfiguredLimitWithoutName() {
        Logger logger = (Logger)LoggerFactory.getLogger(HabitCommandService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        when(habitMapper.countActive(OWNER_ID)).thenReturn(5L);
        try {
            assertThatThrownBy(() -> habitCommandService.create(OWNER_ID, "Secret name", null)).isInstanceOf(HabitLimitReachedException.class);
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getLevel()).isEqualTo(Level.INFO);
            assertThat(appender.list.getFirst().getFormattedMessage()).contains("101", "5").doesNotContain("Secret name");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
