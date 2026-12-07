package com.nantonijevic.habits.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HabitLimitProperties.class)
public class HabitLimitConfiguration {
}
