package com.essenza.aws.shared.scheduling;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import javax.sql.DataSource;

/**
 * Tareas programadas con bloqueo distribuido: con varias réplicas del servicio, cada tarea anotada con
 * {@code @SchedulerLock} corre en una sola a la vez. El bloqueo vive en la tabla {@code shedlock}
 * (MySQL) y usa la hora de la base, así no depende de que los relojes de las réplicas coincidan.
 * Si una réplica muere con el bloqueo tomado, se libera solo al vencer {@code lockAtMostFor}.
 */
@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class SchedulerLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
    }
}
