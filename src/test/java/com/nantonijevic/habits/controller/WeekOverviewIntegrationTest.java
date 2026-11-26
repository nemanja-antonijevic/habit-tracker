package com.nantonijevic.habits.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.client.ApiClient;
import com.nantonijevic.habits.client.ApiClientRepository;
import com.nantonijevic.habits.client.ApiKeyHasher;
import com.nantonijevic.habits.client.ClientTier;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"spring.kafka.listener.auto-startup=false", "spring.cache.type=none"})
@Import({InternalApiClientFixture.class, WeekOverviewIntegrationTest.WeekClockConfig.class})
class WeekOverviewIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);

    @TestConfiguration
    static class WeekClockConfig {
        @Bean
        @Primary
        Clock weekClock() {
            return Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), BUSINESS_ZONE);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HabitTestFixtureRepository habitFixtureRepository;

    @Autowired
    private HabitCompletionRepository completionRepository;

    @Autowired
    private HabitSkipRepository skipRepository;

    @Autowired
    private InternalApiClientFixture apiClientFixture;

    @Autowired
    private ApiClientRepository apiClientRepository;

    @Autowired
    private ApiKeyHasher apiKeyHasher;

    private Long ownerId;
    private String apiKey;

    @BeforeEach
    void provisionClient() {
        var client = apiClientFixture.provisionInternalClientWithIdentity();
        ownerId = client.clientId();
        apiKey = client.apiKey();
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header("X-Api-Key", apiKey));
    }

    private Habit saveHabit(Long habitOwnerId, String name, LocalDate createdDate) {
        return habitFixtureRepository.save(new Habit(
            habitOwnerId, name, createdDate.atStartOfDay(BUSINESS_ZONE).toInstant()
        ));
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void literalRouteReturnsExactlySevenDayShapesForEveryTier(ClientTier tier) throws Exception {
        apiKey = "week-test-" + UUID.randomUUID();
        ownerId = apiClientRepository.saveAndFlush(new ApiClient(
            apiKeyHasher.hash(apiKey), tier, "Week client", Instant.parse("2026-11-01T00:00:00Z")
        )).getId();
        Habit habit = saveHabit(ownerId, "Read", MONDAY.minusMonths(1));

        var result = perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(habit.getId()))
            .andReturn();
        var habitNode = objectMapper.readTree(result.getResponse().getContentAsString()).get(0);
        List<String> fieldNames = new ArrayList<>();
        habitNode.fieldNames().forEachRemaining(fieldNames::add);
        assertThat(fieldNames).containsExactlyInAnyOrder("id", "name", "days");
        List<String> dates = new ArrayList<>();
        habitNode.get("days").fieldNames().forEachRemaining(dates::add);
        assertThat(dates).containsExactlyElementsOf(
            MONDAY.datesUntil(MONDAY.plusDays(7)).map(LocalDate::toString).toList()
        );
        habitNode.get("days").forEach(dayNode -> {
            List<String> dayFieldNames = new ArrayList<>();
            dayNode.fieldNames().forEachRemaining(dayFieldNames::add);
            assertThat(dayFieldNames).containsExactly("status");
        });
    }

    @Test
    void foreignHabitsAreNotListed() throws Exception {
        Habit ownedHabit = saveHabit(ownerId, "Owned", MONDAY.minusMonths(1));
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        saveHabit(otherClient.clientId(), "Foreign", MONDAY.minusMonths(1));
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(ownedHabit.getId()));
    }

    @Test
    void archivedHabitsAreNotListed() throws Exception {
        Habit activeHabit = saveHabit(ownerId, "Active", MONDAY.minusMonths(1));
        Habit archivedHabit = saveHabit(ownerId, "Archived", MONDAY.minusMonths(1));
        archivedHabit.archive();
        habitFixtureRepository.save(archivedHabit);
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(activeHabit.getId()));
    }

    @Test
    void habitsCreatedAfterSundayAreNotListed() throws Exception {
        Habit olderHabit = saveHabit(ownerId, "Older", MONDAY.minusMonths(1));
        saveHabit(ownerId, "Later", MONDAY.plusWeeks(1));
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(olderHabit.getId()));
    }

    @Test
    void midweekCreationMarksEarlierDaysBeforeCreation() throws Exception {
        saveHabit(ownerId, "Midweek", MONDAY.plusDays(2));
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].days['2026-11-30'].status").value("BEFORE_CREATION"))
            .andExpect(jsonPath("$[0].days['2026-12-01'].status").value("BEFORE_CREATION"))
            .andExpect(jsonPath("$[0].days['2026-12-02'].status").value("PENDING"));
    }

    @Test
    void crossMonthWeekShowsBothMonthlySkips() throws Exception {
        Habit habit = saveHabit(ownerId, "Read", MONDAY.minusMonths(1));
        skipRepository.saveAllAndFlush(List.of(
            new HabitSkip(habit.getId(), MONDAY), new HabitSkip(habit.getId(), MONDAY.plusDays(1))
        ));
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].days['2026-11-30'].status").value("SKIPPED"))
            .andExpect(jsonPath("$[0].days['2026-12-01'].status").value("SKIPPED"));
    }

    @Test
    void authoritativeCompletionIsVisibleImmediately() throws Exception {
        Habit habit = saveHabit(ownerId, "Read", MONDAY.minusMonths(1));
        completionRepository.saveAndFlush(new HabitCompletion(habit.getId(), MONDAY.plusDays(2)));
        perform(get("/habits/week-overview").param("week", "2026-W49"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].days['2026-12-02'].status").value("COMPLETED"));
    }

    @Test
    void weekReadDoesNotChangeHabitVersion() throws Exception {
        Habit habit = saveHabit(ownerId, "Read", MONDAY.minusMonths(1));
        Long originalVersion = habitFixtureRepository.findById(ownerId, habit.getId()).orElseThrow().getVersion();
        perform(get("/habits/week-overview").param("week", "2026-W49")).andExpect(status().isOk());
        assertThat(habitFixtureRepository.findById(ownerId, habit.getId()).orElseThrow().getVersion())
            .isEqualTo(originalVersion);
    }

    @Test
    void missingWeekDefaultsToCurrentBusinessWeek() throws Exception {
        saveHabit(ownerId, "Read", MONDAY.minusMonths(1));
        perform(get("/habits/week-overview"))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].days['2026-11-30'].status").value("MISSED"))
            .andExpect(jsonPath("$[0].days['2026-12-02'].status").value("PENDING"));
    }

    @Test
    void emptyClientGetsAnEmptyArray() throws Exception {
        perform(get("/habits/week-overview")).andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @ParameterizedTest
    @CsvSource({
        "2026-W01,2025-12-29,2026-01-04",
        "2026-W53,2026-12-28,2027-01-03",
        "2027-W01,2027-01-04,2027-01-10",
        "2022-W01,2022-01-03,2022-01-09",
        "2023-W01,2023-01-02,2023-01-08"
    })
    void validWeeksUseIsoFirstThursdayRule(String week, String expectedMonday, String expectedSunday) throws Exception {
        saveHabit(ownerId, "Old", LocalDate.of(2020, 1, 1));
        var result = perform(get("/habits/week-overview").param("week", week))
            .andExpect(status().isOk()).andReturn();
        var days = objectMapper.readTree(result.getResponse().getContentAsString()).get(0).get("days");
        assertThat(days.size()).isEqualTo(7);
        assertThat(days.has(expectedMonday)).isTrue();
        assertThat(days.has(expectedSunday)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-W53", "2026-W1", "2026-W00", "2026-W54", "2026-48", "2026-w48",
        "2026-W48-1", "+10000-W01", " 2026-W48", "2026-W48 ", ""})
    void invalidWeekReturns400(String week) throws Exception {
        perform(get("/habits/week-overview").param("week", week)).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unknown", "revoked"})
    void invalidKeyReturns401(String invalidKeyCase) throws Exception {
        var request = get("/habits/week-overview");
        if (invalidKeyCase.equals("unknown")) {
            request.header("X-Api-Key", "unknown-week-key");
        }
        if (invalidKeyCase.equals("revoked")) {
            request.header("X-Api-Key", apiClientFixture.provisionRevokedInternalClient());
        }
        mockMvc.perform(request).andExpect(status().isUnauthorized());
    }
}
