package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.client.ApiClient;
import com.nantonijevic.habits.client.ApiClientRepository;
import com.nantonijevic.habits.client.ApiKeyHasher;
import com.nantonijevic.habits.client.ClientTier;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.domain.HabitCompletion;
import com.nantonijevic.habits.repository.HabitCompletionRepository;
import com.nantonijevic.habits.support.HabitTestFixtureRepository;
import com.nantonijevic.habits.support.InternalApiClientFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"spring.kafka.listener.auto-startup=false", "spring.cache.type=none"})
@Import(InternalApiClientFixture.class)
class HabitCsvExportIntegrationTest extends AbstractIntegrationTest {
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 3, 31);
    private static final String HEADER = "habit_id,habit_name,completed_on\r\n";

    @Autowired
    private HabitTestFixtureRepository habitFixtureRepository;

    @Autowired
    private HabitCompletionRepository completionRepository;

    @Autowired
    private ApiClientRepository apiClientRepository;

    @Autowired
    private ApiKeyHasher apiKeyHasher;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InternalApiClientFixture apiClientFixture;

    private String apiKey;
    private Long ownerId;

    @BeforeEach
    void provisionClient() {
        var client = apiClientFixture.provisionInternalClientWithIdentity();
        apiKey = client.apiKey();
        ownerId = client.clientId();
    }

    @Test
    void csvAcceptInvalidWindowReturnsJson400InsteadOf406() throws Exception {
        mockMvc.perform(get("/habits/export")
                .param("from", "2026-02-30").param("to", "2026-03-02")
                .header("X-Api-Key", apiKey).accept("text/csv"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @Test
    void csvAcceptMissingKeyReturnsJson401InsteadOf406() throws Exception {
        mockMvc.perform(get("/habits/export")
                .param("from", "2026-01-01").param("to", "2026-01-02").accept("text/csv"))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").isNotEmpty());
    }

    private Habit saveHabit(Long habitOwnerId, String name) {
        return habitFixtureRepository.save(new Habit(habitOwnerId, name, Instant.parse("2020-01-01T00:00:00Z")));
    }

    @ParameterizedTest
    @EnumSource(ClientTier.class)
    void literalRouteReturnsExactCsvHeadersAndBodyForEveryTier(ClientTier tier) throws Exception {
        apiKey = "csv-test-" + UUID.randomUUID();
        ownerId = apiClientRepository.saveAndFlush(new ApiClient(
            apiKeyHasher.hash(apiKey), tier, "CSV client", Instant.parse("2026-01-01T00:00:00Z")
        )).getId();
        Habit lowerIdHabit = saveHabit(ownerId, "Zulu");
        Habit higherIdHabit = saveHabit(ownerId, "Alpha");
        completionRepository.saveAllAndFlush(List.of(
            new HabitCompletion(higherIdHabit.getId(), FROM.plusDays(1)),
            new HabitCompletion(lowerIdHabit.getId(), FROM.plusDays(1)),
            new HabitCompletion(higherIdHabit.getId(), FROM),
            new HabitCompletion(lowerIdHabit.getId(), TO)
        ));
        String expected = HEADER + higherIdHabit.getId() + ",Alpha,2026-01-01\r\n"
            + lowerIdHabit.getId() + ",Zulu,2026-01-02\r\n"
            + higherIdHabit.getId() + ",Alpha,2026-01-02\r\n"
            + lowerIdHabit.getId() + ",Zulu,2026-03-31\r\n";

        mockMvc.perform(get("/habits/export").param("from", FROM.toString()).param("to", TO.toString())
                .header("X-Api-Key", apiKey).accept("text/csv"))
            .andExpect(status().isOk())
            .andExpect(content().contentType("text/csv;charset=UTF-8"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"habit-completions-2026-01-01_2026-03-31.csv\""))
            .andExpect(content().bytes(expected.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void excludesArchivedAndForeignHabitsAndDatesOutsideWindow() throws Exception {
        Habit activeHabit = saveHabit(ownerId, "Active");
        Habit archivedHabit = saveHabit(ownerId, "Archived");
        archivedHabit.archive();
        habitFixtureRepository.save(archivedHabit);
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        Habit foreignHabit = saveHabit(otherClient.clientId(), "Foreign");
        completionRepository.saveAllAndFlush(List.of(
            new HabitCompletion(activeHabit.getId(), FROM.minusDays(1)),
            new HabitCompletion(activeHabit.getId(), FROM),
            new HabitCompletion(activeHabit.getId(), TO),
            new HabitCompletion(activeHabit.getId(), TO.plusDays(1)),
            new HabitCompletion(archivedHabit.getId(), FROM),
            new HabitCompletion(foreignHabit.getId(), FROM)
        ));
        String expected = HEADER + activeHabit.getId() + ",Active,2026-01-01\r\n"
            + activeHabit.getId() + ",Active,2026-03-31\r\n";
        Long originalVersion = habitFixtureRepository.findById(ownerId, activeHabit.getId()).orElseThrow().getVersion();
        mockMvc.perform(get("/habits/export").param("from", FROM.toString()).param("to", TO.toString())
                .header("X-Api-Key", apiKey))
            .andExpect(status().isOk()).andExpect(content().bytes(expected.getBytes(StandardCharsets.UTF_8)));
        assertThat(habitFixtureRepository.findById(ownerId, activeHabit.getId()).orElseThrow().getVersion())
            .isEqualTo(originalVersion);
    }

    @Test
    void emptyClientReceivesHeaderOnly() throws Exception {
        mockMvc.perform(get("/habits/export").param("from", FROM.toString()).param("to", TO.toString())
                .header("X-Api-Key", apiKey).accept("text/csv"))
            .andExpect(status().isOk()).andExpect(content().bytes(HEADER.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void unicodeAndFormulaNameAreUtf8WithoutBomAndNameAloneIsProtected() throws Exception {
        Habit habit = saveHabit(ownerId, "=Šetnja(1,2)");
        completionRepository.saveAndFlush(new HabitCompletion(habit.getId(), FROM));
        String expected = HEADER + habit.getId() + ",\"'=Šetnja(1,2)\",2026-01-01\r\n";
        mockMvc.perform(get("/habits/export").param("from", FROM.toString()).param("to", TO.toString())
                .header("X-Api-Key", apiKey))
            .andExpect(status().isOk()).andExpect(content().bytes(expected.getBytes(StandardCharsets.UTF_8)));
    }

    static Stream<Arguments> invalidWindows() {
        Stream<Arguments> invalidDates = Stream.<String>of(null, "", "2026-2-1", "2026-02-30",
            "2026-13-01", "+10000-01-01", "2026-01-01 ")
            .flatMap(invalidDate -> Stream.of(
                Arguments.of(invalidDate, "2026-12-31"), Arguments.of("2026-01-01", invalidDate)
            ));
        return Stream.concat(invalidDates, Stream.of(
            Arguments.of(null, null), Arguments.of("2026-01-02", "2026-01-01"),
            Arguments.of("2024-01-01", "2025-01-01")
        ));
    }

    @ParameterizedTest
    @MethodSource("invalidWindows")
    void everyInvalidWindowReturnsJsonWithCsvAccept(String from, String to) throws Exception {
        var request = get("/habits/export").header("X-Api-Key", apiKey).accept("text/csv");
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        mockMvc.perform(request).andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").isNotEmpty())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    @Test
    void jsonAcceptInvalidWindowReturnsJson400FromExportRoute() throws Exception {
        mockMvc.perform(get("/habits/export").param("from", "2026-02-30").param("to", "2026-03-02")
                .header("X-Api-Key", apiKey).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({"missing,text/csv", "unknown,text/csv", "revoked,text/csv",
        "missing,application/json", "unknown,application/json", "revoked,application/json"})
    void invalidKeysReturnJson401(String invalidKeyCase, String accept) throws Exception {
        var request = get("/habits/export").param("from", FROM.toString()).param("to", TO.toString()).accept(accept);
        if (invalidKeyCase.equals("unknown")) {
            request.header("X-Api-Key", "unknown-export-key");
        }
        if (invalidKeyCase.equals("revoked")) {
            request.header("X-Api-Key", apiClientFixture.provisionRevokedInternalClient());
        }
        mockMvc.perform(request).andExpect(status().isUnauthorized())
            .andExpect(content().contentType(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({"2026-01-02,2026-01-02", "2024-01-01,2024-12-31", "2025-01-01,2026-01-01"})
    void oneDayAnd366DayWindowsAreAccepted(String from, String to) throws Exception {
        mockMvc.perform(get("/habits/export").param("from", from).param("to", to).header("X-Api-Key", apiKey))
            .andExpect(status().isOk()).andExpect(content().bytes(HEADER.getBytes(StandardCharsets.UTF_8)));
    }

}
