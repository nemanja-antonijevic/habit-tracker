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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"spring.kafka.listener.auto-startup=false", "spring.cache.type=none"})
@Import({InternalApiClientFixture.class, StreaksAtRiskIntegrationTest.RiskClockConfig.class})
class StreaksAtRiskIntegrationTest extends AbstractIntegrationTest {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Europe/Belgrade");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);

    @TestConfiguration
    static class RiskClockConfig {
        @Bean
        @Primary
        Clock riskClock() {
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
    private ApiClientRepository clientRepository;

    @Autowired
    private ApiKeyHasher apiKeyHasher;

    @Autowired
    private JdbcTemplate jdbcTemplate;


    private Habit createHabitWithStreak(
        Long ownerId,
        String name,
        int streakLength,
        LocalDate lastCompletedDate
    ) {
        Habit habit = new Habit(ownerId, name, Instant.parse("2026-01-01T00:00:00Z"));
        for (int daysBeforeLastCompletion = streakLength - 1;
             daysBeforeLastCompletion >= 0;
             daysBeforeLastCompletion--) {
            habit.complete(lastCompletedDate.minusDays(daysBeforeLastCompletion), BUSINESS_ZONE);
        }
        return habitFixtureRepository.save(habit);
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void literalRouteReturnsExactFieldsForEveryTierAndOnlyOwnedRiskHabits(ClientTier tier) throws Exception {
        String apiKey = "risk-test-" + UUID.randomUUID();
        Long ownerId = clientRepository.saveAndFlush(new ApiClient(
            apiKeyHasher.hash(apiKey), tier, "Risk test", Instant.parse("2026-11-01T00:00:00Z")
        )).getId();
        Habit skipBridgedHabit = createHabitWithStreak(ownerId, "Bridged", 2, TODAY.minusDays(2));
        skipRepository.saveAndFlush(new HabitSkip(skipBridgedHabit.getId(), TODAY.minusDays(1)));
        Habit longStreakHabit = createHabitWithStreak(ownerId, "High", 3, TODAY.minusDays(1));
        Habit sameNameHabitWithEarlierId = createHabitWithStreak(ownerId, "Same", 2, TODAY.minusDays(1));
        Habit sameNameHabitWithLaterId = createHabitWithStreak(ownerId, "Same", 2, TODAY.minusDays(1));
        createHabitWithStreak(ownerId, "Broken", 10, TODAY.minusDays(2));
        createHabitWithStreak(ownerId, "Done", 5, TODAY);
        Habit skippedTodayHabit = createHabitWithStreak(ownerId, "Skipped", 8, TODAY.minusDays(1));
        skipRepository.saveAndFlush(new HabitSkip(skippedTodayHabit.getId(), TODAY));
        Habit archivedHabit = createHabitWithStreak(ownerId, "Archived", 9, TODAY.minusDays(1));
        archivedHabit.archive();
        habitFixtureRepository.save(archivedHabit);
        Habit unscheduledHabit = createHabitWithStreak(ownerId, "Unscheduled", 7, TODAY.minusDays(1));
        unscheduledHabit.setScheduledDays(EnumSet.of(DayOfWeek.SUNDAY));
        habitFixtureRepository.save(unscheduledHabit);
        habitFixtureRepository.save(new Habit(ownerId, "Never", Instant.parse("2026-11-01T00:00:00Z")));
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        createHabitWithStreak(otherClient.clientId(), "Foreign", 20, TODAY.minusDays(1));
        Long versionBefore = habitFixtureRepository.findById(ownerId, skipBridgedHabit.getId()).orElseThrow().getVersion();

        var response = mockMvc.perform(get("/habits/streaks-at-risk").header("X-Api-Key", apiKey))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(4))
            .andExpect(jsonPath("$[0].id").value(longStreakHabit.getId()))
            .andExpect(jsonPath("$[1].id").value(skipBridgedHabit.getId()))
            .andExpect(jsonPath("$[1].currentStreak").value(2))
            .andExpect(jsonPath("$[2].id").value(sameNameHabitWithEarlierId.getId()))
            .andExpect(jsonPath("$[3].id").value(sameNameHabitWithLaterId.getId()))
            .andReturn();
        var json = objectMapper.readTree(response.getResponse().getContentAsString());
        json.forEach(habitResponseNode -> {
            List<String> responseFieldNames = new ArrayList<>();
            habitResponseNode.fieldNames().forEachRemaining(responseFieldNames::add);
            assertThat(responseFieldNames).containsExactlyInAnyOrder("id", "name", "currentStreak");
        });
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM habit_completion_stats WHERE habit_id = ?",
            Integer.class, skipBridgedHabit.getId())).isZero();
        assertThat(habitFixtureRepository.findById(ownerId, skipBridgedHabit.getId()).orElseThrow().getVersion()).isEqualTo(versionBefore);

        // A synchronous row update changes the answer even with no Kafka projection entries.
        skipBridgedHabit.complete(TODAY, BUSINESS_ZONE, Set.of(TODAY.minusDays(1)));
        habitFixtureRepository.save(skipBridgedHabit);
        mockMvc.perform(get("/habits/streaks-at-risk").header("X-Api-Key", apiKey))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void emptyClientGetsAnEmptyArray() throws Exception {
        mockMvc.perform(get("/habits/streaks-at-risk").header("X-Api-Key", apiClientFixture.provisionInternalClient()))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unknown", "revoked"})
    void unauthorizedRequestsReturn401(String invalidKeyCase) throws Exception {
        var request = get("/habits/streaks-at-risk");
        if (invalidKeyCase.equals("unknown")) {
            request.header("X-Api-Key", "unknown-risk-key");
        }
        if (invalidKeyCase.equals("revoked")) {
            request.header("X-Api-Key", apiClientFixture.provisionRevokedInternalClient());
        }
        mockMvc.perform(request).andExpect(status().isUnauthorized());
    }
}
