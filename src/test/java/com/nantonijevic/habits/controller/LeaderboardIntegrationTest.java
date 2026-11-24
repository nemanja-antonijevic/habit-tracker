package com.nantonijevic.habits.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.client.ApiClient;
import com.nantonijevic.habits.client.ApiClientRepository;
import com.nantonijevic.habits.client.ApiKeyHasher;
import com.nantonijevic.habits.client.ClientTier;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitSkip;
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
@Import({InternalApiClientFixture.class, LeaderboardIntegrationTest.LeaderboardClockConfig.class})
class LeaderboardIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);

    @TestConfiguration
    static class LeaderboardClockConfig {
        @Bean
        @Primary
        Clock leaderboardClock() {
            return Clock.fixed(Instant.parse("2026-11-23T12:00:00Z"), BUSINESS_ZONE);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HabitTestFixtureRepository habitFixtureRepository;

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

    private Habit createHabitWithStreak(Long habitOwnerId, String name, int streakLength, LocalDate lastCompletedDate) {
        Habit habit = new Habit(habitOwnerId, name, Instant.parse("2026-01-01T00:00:00Z"));
        for (int daysBeforeLastCompletion = streakLength - 1;
             daysBeforeLastCompletion >= 0;
             daysBeforeLastCompletion--) {
            habit.complete(lastCompletedDate.minusDays(daysBeforeLastCompletion), BUSINESS_ZONE);
        }
        return habitFixtureRepository.save(habit);
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void literalRouteUsesExactFieldsForEveryTierWithOwnershipAndArchiveIsolation(ClientTier tier) throws Exception {
        apiKey = "leaderboard-test-" + UUID.randomUUID();
        ownerId = apiClientRepository.saveAndFlush(new ApiClient(
            apiKeyHasher.hash(apiKey), tier, "Leaderboard client", Instant.parse("2026-11-01T00:00:00Z")
        )).getId();
        Habit bridgedHabit = createHabitWithStreak(ownerId, "Bridged", 4, TODAY.minusDays(2));
        skipRepository.saveAndFlush(new HabitSkip(bridgedHabit.getId(), TODAY.minusDays(1)));
        Habit liveHabit = createHabitWithStreak(ownerId, "Live", 3, TODAY.minusDays(1));
        Habit completedTodayHabit = createHabitWithStreak(ownerId, "Done", 2, TODAY);
        createHabitWithStreak(ownerId, "Dead", 30, TODAY.minusDays(2));
        createHabitWithStreak(ownerId, "Never", 0, TODAY);
        Habit archivedHabit = createHabitWithStreak(ownerId, "Archived", 40, TODAY.minusDays(1));
        archivedHabit.archive();
        habitFixtureRepository.save(archivedHabit);
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        createHabitWithStreak(otherClient.clientId(), "Foreign", 50, TODAY.minusDays(1));
        Long originalVersion = habitFixtureRepository.findById(ownerId, liveHabit.getId()).orElseThrow().getVersion();

        var result = perform(get("/habits/leaderboard").param("metric", "currentStreak"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[0].id").value(bridgedHabit.getId()))
            .andExpect(jsonPath("$[0].value").value(4))
            .andExpect(jsonPath("$[1].id").value(liveHabit.getId()))
            .andExpect(jsonPath("$[2].id").value(completedTodayHabit.getId()))
            .andReturn();
        var response = objectMapper.readTree(result.getResponse().getContentAsString());
        response.forEach(entryNode -> {
            List<String> fieldNames = new ArrayList<>();
            entryNode.fieldNames().forEachRemaining(fieldNames::add);
            assertThat(fieldNames).containsExactlyInAnyOrder("rank", "id", "name", "value");
        });
        assertThat(habitFixtureRepository.findById(ownerId, liveHabit.getId()).orElseThrow().getVersion())
            .isEqualTo(originalVersion);
    }

    @ParameterizedTest
    @CsvSource({"currentStreak,2", "longestStreak,3", "completionCount,5"})
    void eachMetricReturnsItsOwnStoredOrLiveValue(String metric, int expectedValue) throws Exception {
        Habit habit = createHabitWithStreak(ownerId, "Read", 3, TODAY.minusDays(8));
        habit.complete(TODAY.minusDays(1), BUSINESS_ZONE);
        habit.complete(TODAY, BUSINESS_ZONE);
        habitFixtureRepository.save(habit);
        perform(get("/habits/leaderboard").param("metric", metric))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].value").value(expectedValue))
            .andExpect(jsonPath("$[0].rank").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"currentStreak", "longestStreak", "completionCount"})
    void archivedAndForeignHabitsAreExcludedForEveryMetric(String metric) throws Exception {
        Habit ownedHabit = createHabitWithStreak(ownerId, "Owned", 1, TODAY.minusDays(1));
        Habit archivedHabit = createHabitWithStreak(ownerId, "Archived", 10, TODAY.minusDays(1));
        archivedHabit.archive();
        habitFixtureRepository.save(archivedHabit);
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        createHabitWithStreak(otherClient.clientId(), "Foreign", 20, TODAY.minusDays(1));
        perform(get("/habits/leaderboard").param("metric", metric))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].id").value(ownedHabit.getId()));
    }

    @Test
    void defaultLimitIsTenAndExplicitMaximumIsFifty() throws Exception {
        for (int habitNumber = 1; habitNumber <= 12; habitNumber++) {
            createHabitWithStreak(ownerId, "Habit " + habitNumber, 1, TODAY);
        }
        perform(get("/habits/leaderboard").param("metric", "completionCount"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(10));
        perform(get("/habits/leaderboard").param("metric", "completionCount").param("limit", "50"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(12));
    }

    @Test
    void emptyClientReturnsAnEmptyArray() throws Exception {
        perform(get("/habits/leaderboard").param("metric", "currentStreak"))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void missingMetricReturns400() throws Exception {
        perform(get("/habits/leaderboard")).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "CurrentStreak", "current_streak", "", " currentStreak", "currentStreak "})
    void invalidMetricReturns400(String metric) throws Exception {
        perform(get("/habits/leaderboard").param("metric", metric)).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "51", "-1", "+5", "abc", "", "2147483648", "100", "1.5", " 1", "1 "})
    void invalidLimitReturns400(String limit) throws Exception {
        perform(get("/habits/leaderboard").param("metric", "currentStreak").param("limit", limit))
            .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "50"})
    void inclusiveLimitBoundsAreAccepted(String limit) throws Exception {
        createHabitWithStreak(ownerId, "Read", 1, TODAY);
        perform(get("/habits/leaderboard").param("metric", "currentStreak").param("limit", limit))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unknown", "revoked"})
    void invalidKeyReturns401(String invalidKeyCase) throws Exception {
        var request = get("/habits/leaderboard").param("metric", "currentStreak");
        if (invalidKeyCase.equals("unknown")) {
            request.header("X-Api-Key", "unknown-leaderboard-key");
        }
        if (invalidKeyCase.equals("revoked")) {
            request.header("X-Api-Key", apiClientFixture.provisionRevokedInternalClient());
        }
        mockMvc.perform(request).andExpect(status().isUnauthorized());
    }
}
