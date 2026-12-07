package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.client.ApiClient;
import com.nantonijevic.habits.client.ApiClientRepository;
import com.nantonijevic.habits.client.ApiKeyHasher;
import com.nantonijevic.habits.client.ClientTier;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.support.HabitTestFixtureRepository;
import com.nantonijevic.habits.support.InternalApiClientFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Transactional
@Import(InternalApiClientFixture.class)
@TestPropertySource(properties = {"habits.max-active-per-client=2", "spring.kafka.listener.auto-startup=false", "spring.cache.type=none"})
class HabitLimitIntegrationTest extends AbstractIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InternalApiClientFixture apiClientFixture;

    @Autowired
    private ApiClientRepository apiClientRepository;

    @Autowired
    private ApiKeyHasher apiKeyHasher;

    @Autowired
    private HabitTestFixtureRepository fixtureRepository;

    private Long ownerId;
    private String apiKey;

    @BeforeEach
    void provisionClient() {
        var client = apiClientFixture.provisionInternalClientWithIdentity();
        ownerId = client.clientId();
        apiKey = client.apiKey();
    }

    private Habit saveHabit(String name, boolean archived) {
        Habit habit = new Habit(ownerId, name, Instant.parse("2026-01-01T00:00:00Z"));
        if (archived) {
            habit.archive();
        }
        return fixtureRepository.save(habit);
    }

    private void provisionTier(ClientTier tier) {
        apiKey = "habit-limit-" + UUID.randomUUID();
        ownerId = apiClientRepository.saveAndFlush(new ApiClient(
            apiKeyHasher.hash(apiKey), tier, "Limit test", Instant.parse("2026-01-01T00:00:00Z")
        )).getId();
        saveHabit("Active one", false);
        saveHabit("Active two", false);
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void createAtLimitReturnsConfiguredJson422ForEveryTier(ClientTier tier) throws Exception {
        provisionTier(tier);
        mockMvc.perform(post("/habits").header("X-Api-Key", apiKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"New\"}"))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("Active habit limit reached (2). Archive or delete a habit first."));
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void archivedUnarchiveAtLimitReturnsConfiguredJson422ForEveryTier(ClientTier tier) throws Exception {
        provisionTier(tier);
        Habit archivedHabit = saveHabit("Archived", true);
        mockMvc.perform(post("/habits/{id}/unarchive", archivedHabit.getId()).header("X-Api-Key", apiKey))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").value("Active habit limit reached (2). Archive or delete a habit first."));
        assertThat(fixtureRepository.findById(ownerId, archivedHabit.getId()).orElseThrow().isArchived()).isTrue();
    }

    @Test
    void createAtLimitMinusOneKeepsLocationAndBody() throws Exception {
        saveHabit("Existing", false);
        var result = mockMvc.perform(post("/habits").header("X-Api-Key", apiKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Read\"}"))
            .andExpect(status().isCreated()).andExpect(header().exists("Location"))
            .andExpect(jsonPath("$.name").value("Read")).andExpect(jsonPath("$.archived").value(false))
            .andReturn();
        String location = result.getResponse().getHeader("Location");
        assertThat(location).matches("/habits/[0-9]+");
        Long habitId = Long.valueOf(location.substring(location.lastIndexOf('/') + 1));
        assertThat(fixtureRepository.findById(ownerId, habitId).orElseThrow().getName()).isEqualTo("Read");
    }

    @Test
    void activeUnarchiveAtLimitStillSavesAndReturns200() throws Exception {
        Habit habit = saveHabit("Read", false);
        saveHabit("Second", false);
        long version = habit.getVersion();
        mockMvc.perform(post("/habits/{id}/unarchive", habit.getId()).header("X-Api-Key", apiKey))
            .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(false));
        assertThat(fixtureRepository.findById(ownerId, habit.getId()).orElseThrow().getVersion()).isEqualTo(version + 1);
    }

    @ParameterizedTest
    @CsvSource({"missing", "unknown", "revoked"})
    void authenticationStillPrecedesBodyValidationAndCap(String keyCase) throws Exception {
        saveHabit("One", false);
        saveHabit("Two", false);
        var request = post("/habits").contentType(MediaType.APPLICATION_JSON).content("{}");
        if (keyCase.equals("unknown")) {
            request.header("X-Api-Key", "unknown-limit-key");
        }
        if (keyCase.equals("revoked")) {
            request.header("X-Api-Key", apiClientFixture.provisionRevokedInternalClient());
        }
        mockMvc.perform(request).andExpect(status().isUnauthorized());
    }
}
