package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.client.ClientContext;
import com.nantonijevic.habits.client.ClientTier;
import com.nantonijevic.habits.client.HabitResponseTransformer;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCalendarStatus;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.domain.IsoWeek;
import com.nantonijevic.habits.dto.CalendarDayResponse;
import com.nantonijevic.habits.dto.LeaderboardEntryResponse;
import com.nantonijevic.habits.dto.MonthlyBreakdownResponse;
import com.nantonijevic.habits.dto.StreakAtRiskResponse;
import com.nantonijevic.habits.dto.StreakSeriesResponse;
import com.nantonijevic.habits.dto.WeekOverviewResponse;
import com.nantonijevic.habits.dto.WeekdayBreakdownResponse;
import com.nantonijevic.habits.service.HabitCommandService;
import com.nantonijevic.habits.service.HabitQueryService;
import com.nantonijevic.habits.service.HabitSkipService;
import com.nantonijevic.habits.service.LeaderboardMetric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HabitControllerTest {

    private static final Long OWNER_ID = 101L;

    private static final ClientContext CLIENT_CONTEXT =
        new ClientContext(OWNER_ID, ClientTier.INTERNAL);

    @Mock
    private HabitCommandService habitCommandService;

    @Mock
    private HabitQueryService habitQueryService;

    @Mock
    private HabitResponseTransformer habitResponseTransformer;

    @Mock
    private HabitSkipService habitSkipService;

    @Test
    void weekOverviewForwardsParsedWeekOwnerAndUntransformedResponse() {
        IsoWeek week = new IsoWeek(LocalDate.of(2026, 11, 30));
        var response = List.of(new WeekOverviewResponse(42L, "Read", Map.of(
            week.monday(), new CalendarDayResponse(HabitCalendarStatus.PENDING)
        )));
        when(habitQueryService.getWeekOverview(OWNER_ID, week)).thenReturn(response);
        HabitController controller = new HabitController(
            habitCommandService, habitQueryService, Clock.systemUTC(),
            habitResponseTransformer, habitSkipService
        );
        assertThat(controller.getWeekOverview("2026-W49", CLIENT_CONTEXT)).isSameAs(response);
        verify(habitQueryService).getWeekOverview(OWNER_ID, week);
        verifyNoInteractions(habitResponseTransformer);
    }

    @Test
    void weekOverviewLeavesDefaultWeekSelectionToTheBusinessClockService() {
        when(habitQueryService.getWeekOverview(OWNER_ID, null)).thenReturn(List.of());
        HabitController controller = new HabitController(
            habitCommandService, habitQueryService, Clock.systemUTC(),
            habitResponseTransformer, habitSkipService
        );
        assertThat(controller.getWeekOverview(null, CLIENT_CONTEXT)).isEqualTo(List.of());
        verify(habitQueryService).getWeekOverview(OWNER_ID, null);
        verifyNoInteractions(habitResponseTransformer);
    }

    @Test
    void leaderboardForwardsParsedMetricLimitAndOwnerWithoutTierTransformation() {
        var response = List.of(new LeaderboardEntryResponse(1, 42L, "Read", 3));
        when(habitQueryService.getLeaderboard(OWNER_ID, LeaderboardMetric.COMPLETION_COUNT, 5))
            .thenReturn(response);
        HabitController controller = new HabitController(
            habitCommandService, habitQueryService, Clock.systemUTC(),
            habitResponseTransformer, habitSkipService
        );

        assertThat(controller.getLeaderboard("completionCount", "5", CLIENT_CONTEXT)).isSameAs(response);
        verify(habitQueryService).getLeaderboard(OWNER_ID, LeaderboardMetric.COMPLETION_COUNT, 5);
        verifyNoInteractions(habitResponseTransformer);
    }

    @Test
    void streaksAtRiskForwardsOwnerWithoutTierTransformation() {
        var response = List.of(new StreakAtRiskResponse(42L, "Read", 3));
        when(habitQueryService.getStreaksAtRisk(OWNER_ID)).thenReturn(response);
        HabitController controller = new HabitController(
            habitCommandService, habitQueryService, Clock.systemUTC(),
            habitResponseTransformer, habitSkipService
        );
        assertThat(controller.getStreaksAtRisk(CLIENT_CONTEXT)).isSameAs(response);
        verify(habitQueryService).getStreaksAtRisk(OWNER_ID);
        verifyNoInteractions(habitResponseTransformer);
    }

    @Test
    void calendarForwardsOwnerHabitAndMonth() {
        YearMonth month = YearMonth.of(2026, 11);
        Map<LocalDate, CalendarDayResponse> response = Map.of(
            month.atDay(1), new CalendarDayResponse(HabitCalendarStatus.MISSED)
        );
        when(habitQueryService.getCalendar(OWNER_ID, 42L, month)).thenReturn(response);
        HabitController controller = new HabitController(
            habitCommandService, habitQueryService, Clock.systemUTC(),
            habitResponseTransformer, habitSkipService
        );

        assertThat(controller.getCalendar(42L, month.toString(), CLIENT_CONTEXT)).isSameAs(response);
        verify(habitQueryService).getCalendar(OWNER_ID, 42L, month);
    }

    @Test
    void completeUsesInjectedClockForBusinessDate() {
        Clock clock =
            Clock.fixed(
                Instant.parse(
                    "2040-01-15T12:00:00Z"
                ),
                ZoneId.of(
                    "Europe/Belgrade"
                )
            );

        LocalDate expectedBusinessDate =
            LocalDate.now(clock);

        Habit habit =
            new Habit(OWNER_ID, "Read", clock.instant());

        when(
            habitCommandService.complete(
                eq(OWNER_ID),
                eq(42L),
                any(LocalDate.class)
            )
        )
            .thenReturn(habit);

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                clock,
                habitResponseTransformer,
                habitSkipService
            );

        controller.complete(
            42L,
            CLIENT_CONTEXT
        );

        verify(habitCommandService)
            .complete(
                OWNER_ID,
                42L,
                expectedBusinessDate
            );
    }

    @Test
    void getCurrentMonthSkipUsesInjectedClockForBusinessDate() {
        Clock clock =
            Clock.fixed(
                Instant.parse(
                    "2040-01-15T12:00:00Z"
                ),
                ZoneId.of(
                    "Europe/Belgrade"
                )
            );

        LocalDate expectedBusinessDate =
            LocalDate.now(clock);

        when(
            habitSkipService.getCurrentMonthSkip(
                OWNER_ID,
                42L,
                expectedBusinessDate
            )
        ).thenReturn(
            new HabitSkip(
                42L,
                expectedBusinessDate
            )
        );

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                clock,
                habitResponseTransformer,
                habitSkipService
            );

        controller.getCurrentMonthSkip(
            42L,
            CLIENT_CONTEXT
        );

        verify(habitSkipService)
            .getCurrentMonthSkip(
                OWNER_ID,
                42L,
                expectedBusinessDate
            );
    }

    @Test
    void removeCurrentMonthSkipUsesInjectedClockForBusinessDate() {
        Clock clock =
            Clock.fixed(
                Instant.parse(
                    "2040-01-15T12:00:00Z"
                ),
                ZoneId.of(
                    "Europe/Belgrade"
                )
            );

        LocalDate expectedBusinessDate =
            LocalDate.now(clock);

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                clock,
                habitResponseTransformer,
                habitSkipService
            );

        controller.removeCurrentMonthSkip(
            42L,
            CLIENT_CONTEXT
        );

        verify(habitSkipService)
            .removeCurrentMonthSkip(
                OWNER_ID,
                42L,
                expectedBusinessDate
            );
    }

    @Test
    void skipUsesInjectedClockForBusinessDate() {
        Clock clock =
            Clock.fixed(
                Instant.parse(
                    "2040-01-15T12:00:00Z"
                ),
                ZoneId.of(
                    "Europe/Belgrade"
                )
            );

        LocalDate expectedBusinessDate =
            LocalDate.now(clock);

        when(
            habitSkipService.skip(
                OWNER_ID,
                42L,
                expectedBusinessDate
            )
        )
            .thenReturn(
                new HabitSkip(
                    42L,
                    expectedBusinessDate
                )
            );

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                clock,
                habitResponseTransformer,
                habitSkipService
            );

        controller.skip(
            42L,
            CLIENT_CONTEXT
        );

        verify(habitSkipService).skip(
            OWNER_ID,
            42L,
            expectedBusinessDate
        );
    }

    @Test
    void weekdayBreakdownPassesOwnerAndRangeToQueryService() {
        LocalDate from =
            LocalDate.of(2026, 7, 1);
        LocalDate to =
            LocalDate.of(2026, 7, 31);

        Map<DayOfWeek, WeekdayBreakdownResponse>
            expected =
            Map.of(
                DayOfWeek.MONDAY,
                new WeekdayBreakdownResponse(
                    4,
                    3
                )
            );

        when(
            habitQueryService
                .getWeekdayBreakdown(
                    OWNER_ID,
                    42L,
                    from,
                    to
                )
        ).thenReturn(expected);

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                Clock.systemUTC(),
                habitResponseTransformer,
                habitSkipService
            );

        var response =
            controller.getWeekdayBreakdown(
                42L,
                from,
                to,
                CLIENT_CONTEXT
            );

        assertThat(response)
            .isSameAs(expected);

        verify(habitQueryService)
            .getWeekdayBreakdown(
                OWNER_ID,
                42L,
                from,
                to
            );
    }

    @Test
    void monthlyBreakdownPassesOwnerAndHabitToQueryService() {
        Map<YearMonth, MonthlyBreakdownResponse>
            expected =
            Map.of(
                YearMonth.of(2026, 1),
                new MonthlyBreakdownResponse(3)
            );

        when(
            habitQueryService
                .getMonthlyBreakdown(
                    OWNER_ID,
                    42L
                )
        ).thenReturn(expected);

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                Clock.systemUTC(),
                habitResponseTransformer,
                habitSkipService
            );

        var response =
            controller.getMonthlyBreakdown(
                42L,
                CLIENT_CONTEXT
            );

        assertThat(response)
            .isSameAs(expected);

        verify(habitQueryService)
            .getMonthlyBreakdown(
                OWNER_ID,
                42L
            );
    }

    @Test
    void streakHistoryPassesOwnerHabitAndRangeToQueryService() {
        LocalDate from =
            LocalDate.of(2026, 7, 1);
        LocalDate to =
            LocalDate.of(2026, 7, 31);

        List<StreakSeriesResponse> expected =
            List.of(
                new StreakSeriesResponse(
                    LocalDate.of(2026, 7, 3),
                    LocalDate.of(2026, 7, 6),
                    2,
                    false
                )
            );

        when(
            habitQueryService
                .getStreakHistory(
                    OWNER_ID,
                    42L,
                    from,
                    to
                )
        ).thenReturn(expected);

        HabitController controller =
            new HabitController(
                habitCommandService,
                habitQueryService,
                Clock.systemUTC(),
                habitResponseTransformer,
                habitSkipService
            );

        var response =
            controller.getStreakHistory(
                42L,
                from,
                to,
                CLIENT_CONTEXT
            );

        assertThat(response)
            .isSameAs(expected);

        verify(habitQueryService)
            .getStreakHistory(
                OWNER_ID,
                42L,
                from,
                to
            );
    }
}
