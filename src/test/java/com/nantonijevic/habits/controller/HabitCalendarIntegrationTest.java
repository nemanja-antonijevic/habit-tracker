package com.nantonijevic.habits.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.domain.HabitSkip;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.repository.HabitSkipRepository;
import com.nantonijevic.habits.support.HabitTestFixtureRepository;
import com.nantonijevic.habits.support.InternalApiClientFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.cache.type=none"
})
@Import({InternalApiClientFixture.class, HabitCalendarIntegrationTest.CalendarClockConfig.class})
class HabitCalendarIntegrationTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class CalendarClockConfig {
        @Bean
        @Primary
        Clock calendarTestClock() {
            return Clock.fixed(Instant.parse("2026-11-16T12:00:00Z"), ZoneId.of("Europe/Belgrade"));
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired HabitTestFixtureRepository habits;
    @Autowired HabitCompletionRepository completions;
    @Autowired HabitSkipRepository skips;
    @Autowired InternalApiClientFixture clients;

    private String apiKey;
    private Long ownerId;

    @BeforeEach
    void setUp() {
        var client = clients.provisionInternalClientWithIdentity();
        apiKey = client.apiKey();
        ownerId = client.clientId();
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Api-Key", apiKey));
    }

    private Habit saveHabit() {
        return habits.save(new Habit(ownerId, "Read", Instant.parse("2026-11-05T00:00:00Z")));
    }

    @Test
    void calendarSerializesAllDaysAndStatusesInAscendingOrderForArchivedHabit() throws Exception {
        Habit habit = new Habit(ownerId, "Archived", Instant.parse("2026-11-05T00:00:00Z"));
        habit.setScheduledDays(EnumSet.of(DayOfWeek.MONDAY));
        habit.archive();
        Long id = habits.save(habit).getId();
        completions.saveAndFlush(new HabitCompletion(id, LocalDate.of(2026, 11, 7)));
        skips.saveAndFlush(new HabitSkip(id, LocalDate.of(2026, 11, 8)));

        var result = perform(get("/habits/{id}/calendar", id).param("month", "2026-11"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(30))
            .andExpect(jsonPath("$['2026-11-04'].status").value("BEFORE_CREATION"))
            .andExpect(jsonPath("$['2026-11-05'].status").value("NOT_SCHEDULED"))
            .andExpect(jsonPath("$['2026-11-07'].status").value("COMPLETED"))
            .andExpect(jsonPath("$['2026-11-08'].status").value("SKIPPED"))
            .andExpect(jsonPath("$['2026-11-09'].status").value("MISSED"))
            .andExpect(jsonPath("$['2026-11-16'].status").value("PENDING"))
            .andExpect(jsonPath("$['2026-11-23'].status").value("PENDING"))
            .andReturn();

        var json = objectMapper.readTree(result.getResponse().getContentAsString());
        List<String> dates = new java.util.ArrayList<>();
        json.fieldNames().forEachRemaining(dates::add);
        assertThat(dates).containsExactlyElementsOf(
            LocalDate.of(2026, 11, 1).datesUntil(LocalDate.of(2026, 12, 1))
                .map(LocalDate::toString).toList()
        );
        json.forEach(day -> assertThat(day.size()).isEqualTo(1));
    }

    @Test
    void monthsBeforeCreationAndInFutureReturn200() throws Exception {
        Long id = saveHabit().getId();
        perform(get("/habits/{id}/calendar", id).param("month", "2026-10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(31))
            .andExpect(jsonPath("$.*.status", org.hamcrest.Matchers.everyItem(
                org.hamcrest.Matchers.is("BEFORE_CREATION"))));
        perform(get("/habits/{id}/calendar", id).param("month", "2026-12"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.*.status", org.hamcrest.Matchers.everyItem(
                org.hamcrest.Matchers.is("PENDING"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13", "2026-1", "2026-11-05", "2026-00", "", "abc",
        "+10000-11", "-0001-11", " 2026-11", "2026-11 ", "2026-001", "2026-+1"})
    void malformedMonthReturns400(String month) throws Exception {
        perform(get("/habits/{id}/calendar", 42L).param("month", month))
            .andExpect(status().isBadRequest());
    }

    @Test
    void missingMonthReturns400() throws Exception {
        perform(get("/habits/{id}/calendar", 42L)).andExpect(status().isBadRequest());
    }

    @Test
    void nonNumericIdReturns400() throws Exception {
        perform(get("/habits/abc/calendar").param("month", "2026-11"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void missingHabitReturns404() throws Exception {
        perform(get("/habits/{id}/calendar", Long.MAX_VALUE).param("month", "2026-11"))
            .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unknown", "revoked"})
    void invalidApiKeyReturns401(String kind) throws Exception {
        var request = get("/habits/{id}/calendar", saveHabit().getId()).param("month", "2026-11");
        if (kind.equals("unknown")) request.header("X-Api-Key", "unknown-calendar-key");
        if (kind.equals("revoked")) request.header("X-Api-Key", clients.provisionRevokedInternalClient());
        mvc.perform(request).andExpect(status().isUnauthorized());
    }
}
