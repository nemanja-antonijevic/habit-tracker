package com.nantonijevic.habits.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "habits")
public record HabitLimitProperties(@DefaultValue("100") @Min(1) int maxActivePerClient) {
}
