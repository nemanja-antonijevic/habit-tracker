package com.nantonijevic.habits.controller;

import com.nantonijevic.habits.AbstractIntegrationTest;
import com.nantonijevic.habits.cache.DashboardCacheGeneration;
import com.nantonijevic.habits.client.ApiClientRepository;
import com.nantonijevic.habits.domain.Habit;
import com.nantonijevic.habits.event.HabitEvent;
import com.nantonijevic.habits.repository.HabitMapper;
import com.nantonijevic.habits.service.HabitCommandService;
import com.nantonijevic.habits.support.HabitTestFixtureRepository;
import com.nantonijevic.habits.support.InternalApiClientFixture;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@TestPropertySource(properties = {"habits.max-active-per-client=3", "spring.kafka.listener.auto-startup=false", "spring.cache.type=none"})
@Import({InternalApiClientFixture.class, HabitLimitConcurrencyMySqlIT.ProbeConfiguration.class})
class HabitLimitConcurrencyMySqlIT extends AbstractIntegrationTest {
    private static final int MAX_ACTIVE_HABITS = 3;

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.36")
        .withDatabaseName("habits").withUsername("habits").withPassword("habits");

    @DynamicPropertySource
    static void configureMySql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
    }

    @TestConfiguration
    static class ProbeConfiguration {
        @Bean
        Interceptor quotaTransactionProbe() {
            return new QuotaTransactionProbe();
        }
    }

    @Intercepts(@Signature(
        type = Executor.class,
        method = "query",
        args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}
    ))
    static class QuotaTransactionProbe implements Interceptor {
        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            MappedStatement statement = (MappedStatement)invocation.getArgs()[0];
            if (statement.getId().equals(HabitMapper.class.getName() + ".countActive")
                || statement.getId().equals(HabitMapper.class.getName() + ".lockOwner")) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                Executor executor = (Executor)invocation.getTarget();
                assertThat(executor.getTransaction().getConnection().getAutoCommit()).isFalse();
            }
            return invocation.proceed();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private HabitTestFixtureRepository fixtureRepository;

    @Autowired
    private InternalApiClientFixture apiClientFixture;

    @Autowired
    private ApiClientRepository apiClientRepository;

    @Autowired
    private HabitCommandService habitCommandService;

    @MockBean
    private KafkaTemplate<String, HabitEvent> kafkaTemplate;

    @MockBean
    private DashboardCacheGeneration dashboardCacheGeneration;

    private Long ownerId;
    private String apiKey;

    @BeforeEach
    void provisionClient() {
        assertThat(jdbcTemplate.queryForObject("SELECT VERSION()", String.class)).startsWith("8.0.36");
        var client = apiClientFixture.provisionInternalClientWithIdentity();
        ownerId = client.clientId();
        apiKey = client.apiKey();
    }

    @AfterEach
    void cleanCommittedFixtures() {
        jdbcTemplate.update("DELETE FROM habit_completion_stats");
        jdbcTemplate.update("DELETE FROM habit_completions");
        jdbcTemplate.update("DELETE FROM habit_skips");
        jdbcTemplate.update("DELETE FROM habits");
        apiClientRepository.deleteAll();
    }

    private List<Habit> seed(Long habitOwnerId, int count, boolean archived) {
        List<Habit> habits = new ArrayList<>();
        for (int habitNumber = 0; habitNumber<count; habitNumber++) {
            Habit habit = new Habit(habitOwnerId, "Fixture " + habitNumber, Instant.parse("2026-01-01T00:00:00Z"));
            if (archived) {
                habit.archive();
            }
            habits.add(fixtureRepository.save(habit));
        }
        return habits;
    }

    private int create(String key) throws Exception {
        return mockMvc.perform(post("/habits").header("X-Api-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Created\"}"))
            .andReturn().getResponse().getStatus();
    }

    private int unarchive(Long habitId) throws Exception {
        return mockMvc.perform(post("/habits/{id}/unarchive", habitId).header("X-Api-Key", apiKey))
            .andReturn().getResponse().getStatus();
    }

    private long activeCount(Long habitOwnerId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM habits WHERE owner_id=? AND archived=FALSE", Long.class, habitOwnerId);
    }

    private Connection holdOwnerLock(Long habitOwnerId) throws Exception {
        Connection connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
        connection.setAutoCommit(false);
        try (PreparedStatement statement = connection.prepareStatement("SELECT id FROM api_clients WHERE id=? FOR UPDATE")) {
            statement.setLong(1, habitOwnerId);
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
            }
        }
        return connection;
    }

    private void awaitLockWaiters(int expectedWaiters) throws Exception {
        try (Connection observer = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword())) {
            await().atMost(10, TimeUnit.SECONDS).until(() -> {
                try (PreparedStatement statement = observer.prepareStatement(
                    "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state='LOCK WAIT'");
                     ResultSet result = statement.executeQuery()) {
                    result.next();
                    return result.getInt(1) >= expectedWaiters;
                }
            });
        }
    }

    private List<Integer> runQueuedTogether(Callable<Integer> firstRequest, Callable<Integer> secondRequest) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (Connection gate = holdOwnerLock(ownerId)) {
            try {
                Future<Integer> firstResult = workers.submit(firstRequest);
                Future<Integer> secondResult = workers.submit(secondRequest);
                awaitLockWaiters(2);
                gate.commit();
                return List.of(firstResult.get(20, TimeUnit.SECONDS), secondResult.get(20, TimeUnit.SECONDS));
            } finally {
                gate.rollback();
                workers.shutdownNow();
                assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void parallelCreatesNeverOvershoot() throws Exception {
        seed(ownerId, MAX_ACTIVE_HABITS - 1, false);
        List<Integer> statuses = runQueuedTogether(() -> create(apiKey), () -> create(apiKey));
        long activeRows = activeCount(ownerId);
        assertThat(statuses).as("active rows after concurrent creates: %s", activeRows)
            .containsExactlyInAnyOrder(201, 422);
        assertThat(activeRows).isEqualTo(MAX_ACTIVE_HABITS);
    }

    @Test
    void parallelUnarchivesReadStateOnlyAfterOwnerLock() throws Exception {
        seed(ownerId, MAX_ACTIVE_HABITS - 1, false);
        Habit archivedHabit = seed(ownerId, 1, true).getFirst();
        List<Integer> statuses = runQueuedTogether(() -> unarchive(archivedHabit.getId()), () -> unarchive(archivedHabit.getId()));
        assertThat(statuses).containsExactly(200, 200);
        assertThat(activeCount(ownerId)).isEqualTo(MAX_ACTIVE_HABITS);
        assertThat(fixtureRepository.findById(ownerId, archivedHabit.getId()).orElseThrow().getVersion()).isEqualTo(2L);
    }

    @Test
    void normalCreateLocksAndCountsInsideTransaction() {
        seed(ownerId, MAX_ACTIVE_HABITS - 1, false);
        assertThat(habitCommandService.create(ownerId, "Transaction", null)).isNotNull();
        assertThat(activeCount(ownerId)).isEqualTo(MAX_ACTIVE_HABITS);
    }

    @Test
    void archiveCreateThenUnarchiveCannotBypassLimitAndActiveUnarchiveStays200() throws Exception {
        List<Habit> habits = seed(ownerId, MAX_ACTIVE_HABITS, false);
        Habit archivedHabit = habits.getFirst();
        mockMvc.perform(post("/habits/{id}/archive", archivedHabit.getId()).header("X-Api-Key", apiKey)).andExpect(status().isOk());
        assertThat(create(apiKey)).isEqualTo(201);
        assertThat(unarchive(archivedHabit.getId())).isEqualTo(422);
        assertThat(fixtureRepository.findById(ownerId, archivedHabit.getId()).orElseThrow().isArchived()).isTrue();
        assertThat(unarchive(habits.get(1).getId())).isEqualTo(200);
        assertThat(activeCount(ownerId)).isEqualTo(MAX_ACTIVE_HABITS);
    }

    @Test
    void deleteFreesOneSlot() throws Exception {
        Habit habit = seed(ownerId, MAX_ACTIVE_HABITS, false).getFirst();
        mockMvc.perform(delete("/habits/{id}", habit.getId()).header("X-Api-Key", apiKey)).andExpect(status().isNoContent());
        assertThat(create(apiKey)).isEqualTo(201);
        assertThat(activeCount(ownerId)).isEqualTo(MAX_ACTIVE_HABITS);
    }

    @Test
    void otherOwnersAndArchivedRowsAreNeverCounted() throws Exception {
        seed(ownerId, MAX_ACTIVE_HABITS, true);
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        seed(otherClient.clientId(), MAX_ACTIVE_HABITS, false);
        assertThat(create(apiKey)).isEqualTo(201);
        assertThat(activeCount(ownerId)).isEqualTo(1);
        assertThat(activeCount(otherClient.clientId())).isEqualTo(MAX_ACTIVE_HABITS);
    }

    @Test
    void lockedOwnerDoesNotBlockDifferentOwnerAtLimit() throws Exception {
        seed(ownerId, MAX_ACTIVE_HABITS, false);
        var otherClient = apiClientFixture.provisionInternalClientWithIdentity();
        seed(otherClient.clientId(), MAX_ACTIVE_HABITS, false);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (Connection gate = holdOwnerLock(ownerId)) {
            try {
                Future<Integer> blockedRequest = workers.submit(() -> create(apiKey));
                awaitLockWaiters(1);
                assertThat(workers.submit(() -> create(otherClient.apiKey())).get(5, TimeUnit.SECONDS)).isEqualTo(422);
                assertThat(blockedRequest.isDone()).isFalse();
                gate.commit();
                assertThat(blockedRequest.get(20, TimeUnit.SECONDS)).isEqualTo(422);
            } finally {
                gate.rollback();
                workers.shutdownNow();
                assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void legacyClientCanReadCompleteArchiveAndIdempotentlyUnarchiveButCannotGrow() throws Exception {
        List<Habit> habits = seed(ownerId, MAX_ACTIVE_HABITS + 2, false);
        assertThat(create(apiKey)).isEqualTo(422);
        mockMvc.perform(get("/habits").header("X-Api-Key", apiKey)).andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(MAX_ACTIVE_HABITS + 2));
        mockMvc.perform(post("/habits/{id}/complete", habits.getFirst().getId()).header("X-Api-Key", apiKey))
            .andExpect(status().isOk());
        assertThat(unarchive(habits.getFirst().getId())).isEqualTo(200);
        mockMvc.perform(post("/habits/{id}/archive", habits.getFirst().getId()).header("X-Api-Key", apiKey))
            .andExpect(status().isOk());
        assertThat(activeCount(ownerId)).isEqualTo(MAX_ACTIVE_HABITS + 1);
        assertThat(create(apiKey)).isEqualTo(422);
    }
}
