package com.nantonijevic.habits.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class HabitLimitPropertiesTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withUserConfiguration(HabitLimitConfiguration.class);

    @Test
    void defaultIsOneHundred() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(HabitLimitProperties.class).maxActivePerClient()).isEqualTo(100);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5, 150})
    void customPositiveValueIsHonored(int configuredLimit) {
        contextRunner.withPropertyValues("habits.max-active-per-client=" + configuredLimit).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(HabitLimitProperties.class).maxActivePerClient()).isEqualTo(configuredLimit);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveValueFailsStartup(int configuredLimit) {
        contextRunner.withPropertyValues("habits.max-active-per-client=" + configuredLimit).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasMessageContaining("habits");
        });
    }
}
